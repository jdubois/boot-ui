package io.github.jdubois.bootui.engine.javaagent;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.AgentRing;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AgentClaimTests {

    private AgentBridgeAccess access;
    private Bridges.StubAgent agent;

    @BeforeEach
    void install() {
        Bridges.reset();
        access = Bridges.access();
        agent = Bridges.StubAgent.install();
    }

    @AfterEach
    void reset() {
        Bridges.reset();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aClaimIsArmedRefinedAndDisarmedOnceWithItsToken() {
        AgentClaim claim = AgentClaim.claim(access, "petclinic", "petclinic@1", "dev", List.of("com.example", " "));

        assertThat(claim.claimStatus()).isEqualTo(AgentClaim.ARMED);
        assertThat(claim.armed()).isTrue();
        assertThat(claim.generation()).isPositive();
        assertThat(claim.packages()).containsExactly("com.example");
        assertThat(bridgeClaim()).containsEntry("owner", "petclinic@1").containsEntry("armed", true);

        assertThat(claim.refine(List.of("com.example.web", "org.acme"))).containsEntry("status", "armed");
        assertThat((List<Object>) bridgeClaim().get("packages"))
                .containsExactly("com.example", "com.example.web", "org.acme");

        assertThat(claim.disarm()).containsEntry("status", "disarmed");
        assertThat(claim.disarm()).as("disarming twice").containsEntry("status", "stale");
        assertThat(claim.armed()).isFalse();
        assertThat(claim.refine(List.of("late"))).containsEntry("status", "stale");
        assertThat(bridgeClaim()).containsEntry("armed", false);
        assertThat(agent.ops()).containsExactly("claim", "refine", "disarm");
    }

    @Test
    void theSameSlotReplacesItsClaimAsADevToolsRestartDoes() {
        AgentClaim first = AgentClaim.claim(access, "petclinic", "petclinic@1", "dev", List.of("com.example"));
        AgentClaim second = AgentClaim.claim(access, "petclinic", "petclinic@2", "dev", List.of("com.example"));

        assertThat(second.claimStatus()).isEqualTo(AgentClaim.ARMED);
        assertThat(bridgeClaim()).containsEntry("owner", "petclinic@2");
        assertThat(first.disarm()).as("the replaced run's token is stale").containsEntry("status", "stale");
        assertThat(bridgeClaim()).containsEntry("owner", "petclinic@2").containsEntry("armed", true);
    }

    @Test
    void aTestApplicationIsHeldWhileADevApplicationTakesItOver() {
        AgentClaim test = AgentClaim.claim(access, "tests", "tests@1", "test", List.of("com.example"));
        AgentClaim other = AgentClaim.claim(access, "other", "other@1", "test", List.of("org.other"));

        assertThat(other.claimStatus()).isEqualTo(AgentClaim.HELD);
        assertThat(other.armed()).isFalse();
        assertThat(other.disarm()).containsEntry("status", "stale");

        AgentClaim dev = AgentClaim.claim(access, "app", "app@1", "dev", List.of("com.example"));

        assertThat(dev.claimStatus()).isEqualTo(AgentClaim.ARMED);
        assertThat(AgentBridge.status().get("counters"))
                .asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
                .containsEntry("takeovers", 1L)
                .containsEntry("holds", 1L);
        assertThat(test.refine(List.of())).containsEntry("status", "stale");
    }

    @Test
    void releasingWithoutATokenSparesAnotherApplicationsArmedClaim() {
        AgentClaim holder = AgentClaim.claim(access, "app", "app@1", "dev", List.of("com.example"));
        System.gc();

        assertThat(AgentClaim.release(access, "disabled", "dev")).containsEntry("status", "held");
        assertThat(bridgeClaim()).containsEntry("owner", "app@1");
        assertThat(AgentClaim.release(access, "app", "dev")).containsEntry("status", "released");
        assertThat(AgentBridge.status().get("claim")).isNull();
        // The bridge holds the claim's capture weakly: a collected claim is abandoned, and a release then removes it.
        Reference.reachabilityFence(holder);
    }

    @Test
    void aFailingAgentFailsTheClaimWithItsReason() {
        agent.claimAnswer = Map.of("status", "failed", "reason", "boom");

        AgentClaim claim = AgentClaim.claim(access, "app", "app@1", "dev", List.of());

        assertThat(claim.claimStatus()).isEqualTo(AgentClaim.FAILED);
        assertThat(claim.result()).containsEntry("reason", "boom");
        assertThat(claim.armed()).isFalse();
        assertThat(AgentBridge.recording())
                .as("the failed claim is released, not left armed")
                .isFalse();
        assertThat(AgentBridge.status().get("claim")).isNull();
    }

    @Test
    void withoutABridgeAClaimIsUnavailableAndEveryCallIsHarmless() {
        AgentClaim claim = AgentClaim.claim(AgentBridgeAccess.absent(), "app", "app@1", "dev", List.of("x"));

        assertThat(claim.claimStatus()).isEqualTo(AgentClaim.UNAVAILABLE);
        assertThat(claim.refine(List.of("y"))).containsEntry("status", "stale");
        assertThat(claim.disarm()).containsEntry("status", "stale");
        assertThat(AgentClaim.release(null, "app", "dev")).containsEntry("status", "unavailable");
    }

    @Test
    void eachClaimPassesFreshCaptureAndReopenFunctionsThatItKeepsReachable() throws Exception {
        AgentClaim first = AgentClaim.claim(access, "app", "app@1", "dev", List.of());
        AgentClaim second = AgentClaim.claim(access, "app", "app@2", "dev", List.of());

        assertThat(first.capture()).isNotSameAs(second.capture());
        assertThat(first.reopen()).isNotSameAs(second.reopen());
        assertThat(second.capture().get()).as("no handoffs attached yet").isNull();
        assertThat(second.reopen().apply(null)).as("no handoffs attached yet").isNull();

        for (int i = 0; i < 5; i++) {
            System.gc();
            Thread.sleep(10);
        }
        assertThat(bridgeClaim())
                .as("the bridge's weak references stay set while the claim is reachable")
                .containsEntry("owner", "app@2")
                .containsEntry("abandoned", false);
        assertThat(second.armed()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aClaimAsksForItsSensorsAndDelegatesToTheHandoffsAttachedUntilItIsDisarmed() {
        AgentSensorSettings sensors = new AgentSensorSettings(
                List.of("executors"),
                List.of("com.acme.Wrapper"),
                List.of("worker-"),
                java.time.Duration.ofSeconds(9),
                5000);
        AgentClaim claim = AgentClaim.claim(access, "app", "app@1", "dev", List.of("com.example"), sensors);

        Map<String, Object> request = agent.requests.get(0);
        assertThat((List<String>) request.get("sensors")).containsExactly("executors");
        assertThat(request).as("rounded up to a power of two").containsEntry("ringCapacity", 8192);
        assertThat((Map<String, Object>) request.get("executors"))
                .containsEntry("skipTasks", List.of("com.acme.Wrapper"))
                .containsEntry("skipThreads", List.of("worker-"));
        assertThat(claim.sensors().maxHandoff()).isEqualTo(java.time.Duration.ofSeconds(9));

        AgentHandoffs handoffs =
                new AgentHandoffs(() -> io.github.jdubois.bootui.spi.CorrelationContext.forRequest("r1"), null, null);
        claim.attach(handoffs);
        assertThat(claim.handoffs()).isSameAs(handoffs);
        assertThat(claim.capture().get()).isInstanceOf(Object[].class);

        claim.disarm();
        assertThat(claim.handoffs()).as("disarming detaches").isNull();
        assertThat(claim.capture().get()).isNull();
        claim.attach(handoffs);
        assertThat(claim.handoffs()).as("an ended claim attaches nothing").isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theDefaultClaimAsksForTheDefaultSensorsWithTheDefaultSkipListsAndRing() {
        AgentClaim.claim(access, "app", "app@1", "dev", List.of());

        Map<String, Object> request = agent.requests.get(0);
        assertThat((List<String>) request.get("sensors"))
                .containsExactly(
                        "executors",
                        "inventory",
                        "code-paths",
                        "processes",
                        "network",
                        "files",
                        "blocking",
                        "resources");
        assertThat(request).containsEntry("ringCapacity", AgentSensorSettings.DEFAULT_RING_CAPACITY);
        assertThat((Map<String, Object>) request.get("executors"))
                .containsEntry("skipTasks", AgentSensorSettings.DEFAULT_SKIP_TASKS)
                .containsEntry("skipThreads", AgentSensorSettings.DEFAULT_SKIP_THREADS);
    }

    @Test
    @SuppressWarnings("unchecked")
    void beanClassesReachTheAgentAtTheClaimAndAsAUnionAtEachRefine() {
        AgentClaim claim = AgentClaim.claim(
                access,
                "app",
                "app@1",
                "dev",
                List.of("com.example"),
                AgentSensorSettings.defaults(),
                List.of("com.example.OrderService", " com.example.OrderService "));

        assertThat((List<String>) agent.requests.get(0).get("beanClasses")).containsExactly("com.example.OrderService");
        assertThat(claim.refine(List.of(), List.of("com.example.Cart"))).containsEntry("status", "armed");
        assertThat((List<String>) agent.requests.get(1).get("beanClasses"))
                .containsExactly("com.example.OrderService", "com.example.Cart");
        assertThat(claim.refine(List.of("com.other"))).containsEntry("status", "armed");
        assertThat((List<String>) agent.requests.get(2).get("beanClasses"))
                .as("a refine without bean classes keeps them")
                .containsExactly("com.example.OrderService", "com.example.Cart");
        Map<String, Object> bridgeClaim = (Map<String, Object>) claim.result().get("claim");
        assertThat(bridgeClaim).as("status carries their count, not the names").containsEntry("beanClassCount", 2);
        assertThat(bridgeClaim).doesNotContainKey("beanClasses");
    }

    /** I4: bean classes count as instrumented only once the agent accepted them, at the claim or a refine. */
    @Test
    void beanClassesAreRecordedOnlyOnceTheAgentAcceptedThem() {
        AgentClaim first = AgentClaim.claim(
                access,
                "app",
                "app@1",
                "dev",
                List.of("com.example"),
                AgentSensorSettings.defaults(),
                List.of("com.example.OrderService"));
        assertThat(first.beanClasses()).containsExactly("com.example.OrderService");
        AgentClaim second = AgentClaim.claim(access, "app", "app@2", "dev", List.of("com.example"));

        // The replaced run's refine reaches the bridge, which refuses its stale token.
        assertThat(first.refine(List.of(), List.of("com.example.Cart"))).containsEntry("status", "stale");
        assertThat(first.beanClasses()).containsExactly("com.example.OrderService");

        AgentClaim held = AgentClaim.claim(
                access,
                "other",
                "other@1",
                "test",
                List.of("org.other"),
                AgentSensorSettings.defaults(),
                List.of("org.other.Service"));
        assertThat(held.armed()).isFalse();
        assertThat(held.beanClasses()).as("never accepted").isEmpty();
        assertThat(second.refine(List.of(), List.of("com.example.Cart"))).containsEntry("status", "armed");
        assertThat(second.beanClasses()).containsExactly("com.example.Cart");
    }

    @Test
    void theClaimOwnsOneDrainerUntilItIsDisarmed() {
        AgentClaim claim = AgentClaim.claim(access, "app", "app@1", "dev", List.of());
        AgentRecordDrainer drainer = claim.drainer();

        assertThat(claim.drainer()).isSameAs(drainer);
        drainer.route(AgentRecordDrainer.SENSOR_INVENTORY, record -> {});
        assertThat(drainer.running()).isTrue();

        claim.disarm();

        assertThat(drainer.closed()).isTrue();
        assertThat(drainer.running()).isFalse();
        assertThat(claim.drainer()).isNull();
        drainer.route(AgentRecordDrainer.SENSOR_INVENTORY, record -> {});
        assertThat(drainer.running()).as("a closed drainer never starts again").isFalse();
    }

    @Test
    void disarmDeliversAPublishedTailRecordBeforeForgettingTheRoutes() throws Exception {
        AgentClaim claim = AgentClaim.claim(access, "app", "app@1", "dev", List.of());
        AgentRecordDrainer drainer = claim.drainer();
        AtomicInteger delivered = new AtomicInteger();
        CountDownLatch routeEntered = new CountDownLatch(1);
        CountDownLatch bridgeDisarmed = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        drainer.route(AgentRecordDrainer.SENSOR_INVENTORY, record -> {
            if (record[AgentRecordDrainer.PAYLOAD] == 0L) {
                routeEntered.countDown();
            } else {
                delivered.incrementAndGet();
            }
        });
        try {
            assertThat(AgentRing.publish(
                            AgentRing.SENSOR_INVENTORY, 1, claim.generation(), System.currentTimeMillis(), 0, 0, 0, 0))
                    .isTrue();
            assertThat(routeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            Field lock = AgentRecordDrainer.class.getDeclaredField("drainLock");
            lock.setAccessible(true);
            ReentrantLock drainLock = (ReentrantLock) lock.get(drainer);
            Thread stopping;
            drainLock.lock();
            try {
                assertThat(AgentRing.publish(
                                AgentRing.SENSOR_INVENTORY,
                                1,
                                claim.generation(),
                                System.currentTimeMillis(),
                                1,
                                0,
                                0,
                                0))
                        .isTrue();
                agent.onDisarm = bridgeDisarmed::countDown;
                stopping = new Thread(() -> {
                    try {
                        claim.disarm();
                    } catch (Throwable ex) {
                        failure.set(ex);
                    }
                });
                stopping.start();
                assertThat(bridgeDisarmed.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                drainLock.unlock();
            }
            stopping.join(3000);
            assertThat(stopping.isAlive()).isFalse();
            assertThat(failure.get()).isNull();
            assertThat(delivered).hasValue(1);
            assertThat(drainer.drained()).isEqualTo(2);
            assertThat(drainer.closed()).isTrue();
            assertThat(drainer.running()).isFalse();
            assertThat(claim.drain(record -> delivered.incrementAndGet())).isZero();
            assertThat(claim.disarm()).containsEntry("status", "stale");
            assertThat(delivered).hasValue(1);
        } finally {
            drainer.close();
        }
    }

    @Test
    void aReplacedClaimsShutdownCannotDrainTheNewOwnersTailRecord() throws Exception {
        AgentClaim first = AgentClaim.claim(access, "app", "app@1", "dev", List.of());
        AtomicInteger oldDelivered = new AtomicInteger();
        AgentClaim current = AgentClaim.claim(access, "app", "app@2", "dev", List.of());
        AtomicInteger currentDelivered = new AtomicInteger();
        assertThat(AgentRing.publish(
                        AgentRing.SENSOR_INVENTORY, 1, current.generation(), System.currentTimeMillis(), 1, 0, 0, 0))
                .isTrue();

        assertThat(first.disarm()).containsEntry("status", "stale");
        assertThat(first.drain(record -> oldDelivered.incrementAndGet())).isZero();
        assertThat(oldDelivered).hasValue(0);
        assertThat(currentDelivered).hasValue(0);
        assertThat(current.drain(record -> currentDelivered.incrementAndGet())).isEqualTo(1);
        current.disarm();
        assertThat(currentDelivered).hasValue(1);
    }

    @Test
    void theRingCapacityIsClampedAndRoundedUpToAPowerOfTwo() {
        assertThat(AgentSensorSettings.ringCapacity(0)).isEqualTo(AgentSensorSettings.DEFAULT_RING_CAPACITY);
        assertThat(AgentSensorSettings.ringCapacity(-1)).isEqualTo(AgentSensorSettings.DEFAULT_RING_CAPACITY);
        assertThat(AgentSensorSettings.ringCapacity(10)).isEqualTo(1024);
        assertThat(AgentSensorSettings.ringCapacity(65_536)).isEqualTo(65_536);
        assertThat(AgentSensorSettings.ringCapacity(100_000)).isEqualTo(131_072);
        assertThat(AgentSensorSettings.ringCapacity(Integer.MAX_VALUE)).isEqualTo(4_194_304);
        assertThat(AgentSensorSettings.defaults().inventory()).isTrue();
        assertThat(new AgentSensorSettings(List.of("executors"), null, null, null).ringCapacity())
                .isEqualTo(AgentSensorSettings.DEFAULT_RING_CAPACITY);
    }

    @Test
    void anArmedClaimReturnsOnlyOnceTheSensorsThatInstrumentClassesAsTheyLoadInstalled() throws Exception {
        Map<String, Object> inventory = new LinkedHashMap<>(Map.of("id", "inventory", "state", "off", "idle", false));
        agent.sensors.add(inventory);
        AtomicBoolean installed = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            synchronized (agent) {
                inventory.put("state", "installed");
                inventory.put("idle", true);
                installed.set(true);
            }
        });
        worker.start();

        AgentClaim claim = AgentClaim.claim(access, "petclinic", "petclinic@1", "dev", List.of("com.example"));

        assertThat(claim.claimStatus()).isEqualTo(AgentClaim.ARMED);
        assertThat(installed)
                .as("the claim waited for the inventory sensor's worker")
                .isTrue();
        worker.join();
    }

    @Test
    void theInstallWaitIsBoundedInterruptibleAndSkipsSensorsWithoutABusyWorker() {
        agent.sensors.add(new LinkedHashMap<>(Map.of("id", "inventory", "state", "installing", "idle", false)));
        agent.sensors.add(new LinkedHashMap<>(Map.of("id", "processes", "state", "installing", "idle", false)));
        agent.sensors.add(new LinkedHashMap<>(Map.of("id", "executors", "state", "installing")));

        long started = System.nanoTime();
        assertThat(AgentClaim.awaitClassLoadSensors(access, List.of("inventory"), 100))
                .as("still busy at the deadline")
                .isFalse();
        assertThat(System.nanoTime() - started).isGreaterThanOrEqualTo(TimeUnit.MILLISECONDS.toNanos(100));

        assertThat(AgentClaim.awaitClassLoadSensors(access, List.of("processes", "executors", "code-paths"), 10_000))
                .as("no class-load sensor, or no row, to wait for")
                .isTrue();
        assertThat(AgentClaim.awaitClassLoadSensors(AgentBridgeAccess.absent(), List.of("inventory"), 10_000))
                .as("without a bridge")
                .isTrue();

        Thread.currentThread().interrupt();
        assertThat(AgentClaim.awaitClassLoadSensors(access, List.of("inventory"), 10_000))
                .isFalse();
        assertThat(Thread.interrupted()).as("the interrupt is kept").isTrue();
    }

    @Test
    void aRefineThatAddsWorkReturnsOnlyOnceTheClassLoadSensorsAreIdleAndAnEmptyOneNeverWaits() throws Exception {
        AgentClaim claim = AgentClaim.claim(access, "petclinic", "petclinic@1", "dev", List.of("com.example"));
        Map<String, Object> codePaths =
                new LinkedHashMap<>(Map.of("id", "code-paths", "state", "installed", "idle", false));
        synchronized (agent) {
            agent.sensors.add(codePaths);
        }

        long started = System.nanoTime();
        assertThat(claim.refine(List.of())).containsEntry("status", "armed");
        assertThat(System.nanoTime() - started)
                .as("nothing added, nothing to wait for")
                .isLessThan(TimeUnit.MILLISECONDS.toNanos(AgentClaim.INSTALL_WAIT_MILLIS / 2));

        AtomicBoolean retransformed = new AtomicBoolean();
        Thread worker = new Thread(() -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            synchronized (agent) {
                codePaths.put("idle", true);
                retransformed.set(true);
            }
        });
        worker.start();

        assertThat(claim.refine(List.of(), List.of("com.example.Cart"))).containsEntry("status", "armed");
        assertThat(retransformed)
                .as("the refine waited for the code-paths worker")
                .isTrue();
        worker.join();
    }

    @Test
    void theBlockingSensorIsWaitedForThroughItsCallSiteVisitOnly() {
        agent.sensors.add(new LinkedHashMap<>(Map.of("id", "blocking", "idle", false, "callSitesIdle", true)));
        assertThat(AgentClaim.awaitClassLoadSensors(access, List.of("blocking"), 10_000))
                .as("its side-effect hooks are sampled at the claim, not waited for")
                .isTrue();

        agent.sensors.clear();
        agent.sensors.add(new LinkedHashMap<>(Map.of("id", "blocking", "idle", true, "callSitesIdle", false)));
        assertThat(AgentClaim.awaitClassLoadSensors(access, List.of("blocking"), 100))
                .as("its call sites are still being rewritten")
                .isFalse();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> bridgeClaim() {
        return (Map<String, Object>) AgentBridge.status().get("claim");
    }
}
