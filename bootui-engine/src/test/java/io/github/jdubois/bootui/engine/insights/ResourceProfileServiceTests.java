package io.github.jdubois.bootui.engine.insights;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileDto;
import io.github.jdubois.bootui.core.dto.RuntimeResourceProfileRouteDto;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RequestIds;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.resources.JfrProfiler;
import io.github.jdubois.bootui.engine.resources.SegmentMeter;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ResourceProfileServiceTests {

    private static final CountDownLatch CHECKOUT_PIN_ENTERED = new CountDownLatch(1);
    private static final CountDownLatch RELEASE_CHECKOUT_PIN = new CountDownLatch(1);
    private static final long PIN_TIMEOUT_MILLIS = 5_000;

    private static volatile long sink;

    private final RuntimeJournal journal = new RuntimeJournal(
            new RuntimeJournalSettings(true, 10_000, 50_000_000, 10_000, 10, 10, JournalSource.all()),
            RunIdentity.start());

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void aSessionReportsItsSamplesByTheRouteTheJournalNamesForEachRequest() throws Exception {
        assumeThat(JfrProfiler.unavailableReason()).as("JFR is available").isNull();
        AtomicBoolean httpExchanges = new AtomicBoolean(true);
        ResourceProfileService service = new ResourceProfileService(
                journal,
                null,
                Duration.ofMinutes(1),
                panel -> !panel.equals(BootUiPanels.HTTP_EXCHANGES) || httpExchanges.get());
        assertThat(service.status().state())
                .as("reading the status starts nothing")
                .isIn("IDLE", "COMPLETED");

        String pinned;
        RuntimeResourceProfileDto done;
        try {
            RuntimeResourceProfileDto running = service.start();
            assertThat(running.state()).isEqualTo("RUNNING");
            assertThat(running.maxDurationSeconds()).isEqualTo(60);
            assertThat(running.endsAt() - running.startedAt()).isEqualTo(60_000);
            String recorded = RequestIds.next();
            String evicted = RequestIds.next();
            Method startVirtual = virtualThreads();
            pinned = startVirtual != null ? RequestIds.next() : null;
            run(recorded);
            run(evicted);
            if (pinned != null) {
                runPinned(startVirtual, pinned);
                journal.offer(RuntimeEvent.of(
                        JournalSource.HTTP,
                        System.currentTimeMillis(),
                        10_000_000L,
                        CorrelationContext.forRequest(pinned),
                        "http-2",
                        null,
                        false,
                        new HttpPayload("POST", "/api/orders/checkout", "/api/orders/checkout", null, 200)));
            }
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    System.currentTimeMillis(),
                    600_000_000L,
                    CorrelationContext.forRequest(recorded),
                    "http-1",
                    null,
                    false,
                    new HttpPayload("GET", "/api/report/7", "/api/report/{id}", null, 200)));
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        } finally {
            done = service.stop();
        }

        assertThat(done.state()).isEqualTo("COMPLETED");
        assertThat(done.requests()).isEqualTo(pinned != null ? 3 : 2);
        assertThat(done.cpuSamples()).isPositive();
        assertThat(done.virtualThreadPinningSupported()).isEqualTo(pinned != null);
        if (pinned != null) {
            assertThat(done.pinnedEvents()).isGreaterThanOrEqualTo(1);
            assertThat(done.pinnedDurationMicros()).isPositive();
            RuntimeResourceProfileRouteDto checkout = done.routes().stream()
                    .filter(route -> route.route().equals("POST /api/orders/checkout"))
                    .findFirst()
                    .orElseThrow();
            assertThat(checkout.virtualThreads()).isTrue();
            assertThat(checkout.pinnedEvents()).isGreaterThanOrEqualTo(1);
            assertThat(checkout.pinnedDurationMicros()).isPositive();
            assertThat(checkout.pinnedFrames()).isNotEmpty().hasSizeLessThanOrEqualTo(5);
        } else {
            assertThat(done.routes())
                    .extracting(RuntimeResourceProfileRouteDto::route)
                    .containsExactlyInAnyOrder("GET /api/report/{id}", ResourceProfileService.NOT_RETAINED);
        }
        RuntimeResourceProfileRouteDto report = done.routes().stream()
                .filter(route -> route.route().equals("GET /api/report/{id}"))
                .findFirst()
                .orElseThrow();
        assertThat(report.requests()).isEqualTo(1);
        assertThat(report.cpuSamples()).isPositive();
        assertThat(report.hotFrames()).isNotEmpty().hasSizeLessThanOrEqualTo(5);
        assertThat(done.limitations()).anyMatch(limitation -> limitation.contains("not as a measured time"));
        assertThat(service.status().routes())
                .as("the results stay until the next session")
                .isEqualTo(done.routes());

        httpExchanges.set(false);
        RuntimeResourceProfileDto hidden = service.status();
        assertThat(hidden.routes())
                .as("disabling HTTP Exchanges after the session withholds its cached per-route rows")
                .isEmpty();
        assertThat(hidden.routesOmitted()).isZero();
        assertThat(hidden.cpuSamples()).isEqualTo(done.cpuSamples());
        assertThat(hidden.limitations()).contains(ResourceProfileService.ROUTES_HIDDEN);
        httpExchanges.set(true);
        assertThat(service.status().routes()).isEqualTo(done.routes());
    }

    @Test
    void withoutTheResourcesSourceOrTheJournalNoSessionStarts() {
        RuntimeJournal withoutResources =
                new RuntimeJournal(RuntimeJournalSettings.of(true, 1_000, null, 100, "http,sql"), RunIdentity.start());
        try {
            RuntimeResourceProfileDto refused =
                    new ResourceProfileService(withoutResources, null, Duration.ofSeconds(5), null).start();
            assertThat(refused.state()).isEqualTo("UNAVAILABLE");
            assertThat(refused.reason()).isEqualTo(ResourceProfileService.RESOURCES_OFF);
        } finally {
            withoutResources.close();
        }
        RuntimeResourceProfileDto disabled =
                new ResourceProfileService(null, null, Duration.ofSeconds(5), null).status();
        assertThat(disabled.state()).isEqualTo("UNAVAILABLE");
        assertThat(disabled.reason()).isEqualTo(RuntimeInsightsService.DISABLED);
    }

    @Test
    void reportsJep491LimitationOnlyOnJdk24AndLaterWhenVirtualThreadPinningIsSupported() {
        assumeThat(JfrProfiler.unavailableReason()).as("JFR is available").isNull();
        assumeThat(virtualThreads()).as("Virtual threads are available").isNotNull();

        ResourceProfileService onJdk21 =
                new ResourceProfileService(journal, null, Duration.ofSeconds(5), null, JfrProfiler.shared(), 21);
        ResourceProfileService onJdk24 =
                new ResourceProfileService(journal, null, Duration.ofSeconds(5), null, JfrProfiler.shared(), 24);
        onJdk21.start();
        RuntimeResourceProfileDto jdk21Done = onJdk21.stop();
        assertThat(jdk21Done.limitations()).doesNotContain(ResourceProfileService.JEP_491_NOTE);

        onJdk24.start();
        RuntimeResourceProfileDto jdk24Done = onJdk24.stop();
        assertThat(jdk24Done.limitations()).contains(ResourceProfileService.JEP_491_NOTE);
    }

    @Test
    void retainsBaselineAcrossRecordingsAndComputesRouteAndHotFrameDeltas() throws Exception {
        assumeThat(JfrProfiler.unavailableReason()).as("JFR is available").isNull();
        AtomicBoolean httpExchanges = new AtomicBoolean(true);
        ResourceProfileService service = new ResourceProfileService(
                journal,
                null,
                Duration.ofMinutes(1),
                panel -> !panel.equals(BootUiPanels.HTTP_EXCHANGES) || httpExchanges.get(),
                JfrProfiler.shared());
        service.setApplicationKey("dev:shop-app");
        ResourceProfileService otherApp =
                new ResourceProfileService(journal, null, Duration.ofMinutes(1), null, JfrProfiler.shared());
        otherApp.setApplicationKey("dev:other-app");
        service.clearBaseline();

        // First recording: baseline workload on /api/quote and /api/legacy.
        String reqQuote1 = RequestIds.next();
        String reqLegacy1 = RequestIds.next();
        service.start();
        runBaselineCpu(reqQuote1, 150_000_000L);
        runBaselineCpu(reqLegacy1, 80_000_000L);
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                System.currentTimeMillis(),
                150_000_000L,
                CorrelationContext.forRequest(reqQuote1),
                "http-b1",
                null,
                false,
                new HttpPayload("GET", "/api/quote", "/api/quote", null, 200)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                System.currentTimeMillis(),
                80_000_000L,
                CorrelationContext.forRequest(reqLegacy1),
                "http-b2",
                null,
                false,
                new HttpPayload("GET", "/api/legacy", "/api/legacy", null, 200)));
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        RuntimeResourceProfileDto first = service.stop();
        assertThat(first.state()).isEqualTo("COMPLETED");

        RuntimeResourceProfileDto pinned = service.pinBaseline();
        assertThat(pinned.baselinePinned()).isTrue();
        assertThat(pinned.comparison())
                .as("a recording is not compared with itself")
                .isNull();
        assertThat(otherApp.status().state())
                .as("another application sharing JfrProfiler.shared() does not adopt shop-app's recording or baseline")
                .isEqualTo("IDLE");
        assertThat(otherApp.status().baselinePinned()).isFalse();
        otherApp.clearBaseline();
        assertThat(service.status().baselinePinned())
                .as("clearing another application's baseline leaves shop-app's pinned baseline intact")
                .isTrue();

        // Second recording: heavier workload + allocation on /api/quote, new /api/new-route, and /api/legacy gone.
        String reqQuote2 = RequestIds.next();
        String reqNew2 = RequestIds.next();
        service.start();
        runCurrentCpuAndAlloc(reqQuote2, 450_000_000L);
        // As long as /api/quote: sparse JFR sampling on a loaded host can miss a short workload, which then never
        // appears as NEW.
        runCurrentCpuAndAlloc(reqNew2, 450_000_000L);
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                System.currentTimeMillis(),
                450_000_000L,
                CorrelationContext.forRequest(reqQuote2),
                "http-c1",
                null,
                false,
                new HttpPayload("GET", "/api/quote", "/api/quote", null, 200)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                System.currentTimeMillis(),
                450_000_000L,
                CorrelationContext.forRequest(reqNew2),
                "http-c2",
                null,
                false,
                new HttpPayload("GET", "/api/new-route", "/api/new-route", null, 200)));
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
        RuntimeResourceProfileDto second = service.stop();

        assertThat(second.comparison()).isNotNull();
        assertThat(second.comparison().baselineSource()).isEqualTo("PINNED");
        assertThat(second.comparison().routes())
                .anySatisfy(r -> {
                    assertThat(r.route()).isEqualTo("GET /api/quote");
                    assertThat(r.currentCpuSamples()).isGreaterThanOrEqualTo(r.baselineCpuSamples());
                    assertThat(r.frameChanges()).isNotEmpty();
                })
                .anySatisfy(r -> {
                    assertThat(r.route()).isEqualTo("GET /api/new-route");
                    assertThat(r.status()).isEqualTo("NEW");
                })
                .anySatisfy(r -> {
                    assertThat(r.route()).isEqualTo("GET /api/legacy");
                    assertThat(r.status()).isEqualTo("GONE");
                });

        assertThat(service.status("new").comparison().routes())
                .extracting(r -> r.route())
                .containsExactly("GET /api/new-route");
        assertThat(service.status("gone").comparison().routes())
                .extracting(r -> r.route())
                .containsExactly("GET /api/legacy");
        assertThat(service.status("/api/quote").routes())
                .extracting(r -> r.route())
                .containsExactly("GET /api/quote");

        httpExchanges.set(false);
        assertThat(service.status().comparison().routes())
                .as("disabling HTTP Exchanges also withholds comparison route rows")
                .isEmpty();
        httpExchanges.set(true);

        RuntimeResourceProfileDto cleared = service.clearBaseline();
        assertThat(cleared.baselinePinned()).isFalse();
        assertThat(cleared.comparison()).isNull();
    }

    private static long currentCpuOrWallNanos() {
        var threads = java.lang.management.ManagementFactory.getThreadMXBean();
        if (threads.isCurrentThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()) {
            long cpu = threads.getCurrentThreadCpuTime();
            if (cpu >= 0L) {
                return cpu;
            }
        }
        return System.nanoTime();
    }

    private static void runBaselineCpu(String requestId, long nanos) throws InterruptedException {
        Thread worker = new Thread(() -> {
            SegmentMeter meter = SegmentMeter.shared();
            meter.begin(requestId);
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(CorrelationContext.forRequest(requestId))) {
                long startCpu = currentCpuOrWallNanos();
                long wallDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                long acc = 17;
                while (currentCpuOrWallNanos() - startCpu < nanos && System.nanoTime() - wallDeadline < 0) {
                    for (int i = 0; i < 1_024; i++) {
                        acc = (acc * 1_664_525L + 1_013_904_223L) ^ i;
                    }
                }
                sink = acc;
            } finally {
                meter.switchTo(null);
                meter.take(requestId);
            }
        });
        worker.start();
        worker.join();
    }

    private static void runCurrentCpuAndAlloc(String requestId, long nanos) throws InterruptedException {
        Thread worker = new Thread(() -> {
            SegmentMeter meter = SegmentMeter.shared();
            meter.begin(requestId);
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(CorrelationContext.forRequest(requestId))) {
                long startCpu = currentCpuOrWallNanos();
                long wallDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                long acc = 31;
                while (currentCpuOrWallNanos() - startCpu < nanos && System.nanoTime() - wallDeadline < 0) {
                    byte[] chunk = new byte[4_096];
                    chunk[0] = (byte) acc;
                    for (int i = 0; i < 512; i++) {
                        acc = Long.rotateLeft(acc * 6_364_136_223_846_793_005L + 1, 11) ^ i ^ chunk[0];
                    }
                }
                sink = acc;
            } finally {
                meter.switchTo(null);
                meter.take(requestId);
            }
        });
        worker.start();
        worker.join();
    }

    static void pinCheckout() {
        CHECKOUT_PIN_ENTERED.countDown();
        try {
            RELEASE_CHECKOUT_PIN.await();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("checkout pin interrupted", ex);
        }
    }

    private static final class CheckoutPinTrigger {
        static {
            pinCheckout();
        }

        static void trigger() {}
    }

    private static void runPinned(Method startVirtual, String requestId) throws Exception {
        FutureTask<Void> task = new FutureTask<>(
                () -> {
                    SegmentMeter meter = SegmentMeter.shared();
                    meter.begin(requestId);
                    try (BootUiCorrelation.Scope ignored =
                            BootUiCorrelation.open(CorrelationContext.forRequest(requestId))) {
                        CheckoutPinTrigger.trigger();
                    } finally {
                        meter.switchTo(null);
                        meter.take(requestId);
                    }
                },
                null);
        Thread worker = (Thread) startVirtual.invoke(null, task);
        boolean entered;
        boolean parked = false;
        try {
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(PIN_TIMEOUT_MILLIS);
            entered = CHECKOUT_PIN_ENTERED.await(PIN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            while (entered && worker.isAlive() && System.nanoTime() - deadline < 0) {
                if (worker.getState() == Thread.State.WAITING) {
                    parked = true;
                    // Keep the carrier pinned past the JFR threshold, without counting setup time.
                    Thread.sleep(8);
                    break;
                }
                Thread.sleep(1);
            }
        } finally {
            RELEASE_CHECKOUT_PIN.countDown();
            worker.join(PIN_TIMEOUT_MILLIS);
        }
        assertThat(worker.isAlive())
                .as("checkout pin worker stopped (state: %s)", worker.getState())
                .isFalse();
        task.get(0, TimeUnit.MILLISECONDS);
        assertThat(entered).as("checkout class initializer entered").isTrue();
        assertThat(parked)
                .as("virtual thread parked in checkout class initializer")
                .isTrue();
    }

    private static Method virtualThreads() {
        try {
            return Thread.class.getMethod("startVirtualThread", Runnable.class);
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }

    private static void run(String requestId) throws InterruptedException {
        Thread worker = new Thread(() -> {
            SegmentMeter meter = SegmentMeter.shared();
            meter.begin(requestId);
            meter.switchTo(null);
            try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(CorrelationContext.forRequest(requestId))) {
                long end = System.nanoTime() + 1_200_000_000L;
                long sum = 0;
                while (System.nanoTime() < end) {
                    sum += new byte[256].length + Long.toString(sum).length();
                }
                sink = sum;
            }
            meter.take(requestId);
        });
        worker.start();
        worker.join();
    }
}
