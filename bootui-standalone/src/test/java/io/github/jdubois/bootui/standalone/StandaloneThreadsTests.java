package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.standalone.BootUiTests.settings;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.jdubois.bootui.conformance.BootUiApiContractCatalog;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.core.dto.ThreadObservationReport;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.support.BootUiThreads;
import io.github.jdubois.bootui.engine.threads.ThreadAnalysisException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class StandaloneThreadsTests {
    private static final String THREADS = "/api/threads";
    private static final String CAPTURES = THREADS + "/captures";
    private static final String OBSERVATIONS = THREADS + "/observations";

    @Test
    void liveReadsAndTextDownloadsRespectLimitsAndExposureWithoutRetainingEvidence() throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.threads.max-threads", "4",
                "bootui.threads.max-stack-depth", "7",
                "bootui.expose-values", "METADATA_ONLY")))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            var live =
                    probe.get(THREADS + "?offset=0&limit=1&includeBootUi=false").json();
            assertThat(live.path("totalThreads").asInt()).isBetween(1, 4);
            assertThat(live.at("/quality/maxStackDepth").asInt()).isEqualTo(7);
            assertThat(live.path("threads").size()).isEqualTo(1);
            assertThat(live.at("/threads/0/stackTrace").isArray()).isTrue();
            assertThat(live.at("/threads/0/stackTrace").size()).isZero();
            assertThat(probe.get(THREADS + "?q=no-such-standalone-thread")
                            .json()
                            .at("/page/matched")
                            .asInt(-1))
                    .isZero();
            var download = probe.post(THREADS + "/download", headers(probe));
            assertThat(download.status()).isEqualTo(200);
            assertThat(download.contentType()).startsWith("text/plain");
            assertThat(download.headerValues("Content-Disposition"))
                    .containsExactly("attachment; filename=\"thread-dump.txt\"");
            assertThat(download.body()).startsWith("BootUI thread dump\n").doesNotContain("\tat ");
            var inventory = probe.get(CAPTURES).json();
            assertThat(inventory.path("captures").size()).isZero();
            assertThat(inventory.path("observationId").isNull()).isTrue();
        }
    }

    @Test
    void retainedReadsAndExportUseTheSameCaptureUntilCleared() throws Exception {
        try (var app = BootUi.start(settings(Map.of()))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            var headers = headers(probe);
            var capture = captureWithWaiter(probe);
            String id = capture.get("id").asText();
            String path = CAPTURES + "/" + id;
            assertThat(capture.get("run"))
                    .isEqualTo(probe.get("/api/overview").json().get("run"));
            assertThat(probe.get(CAPTURES + "?limit=1").json().at("/captures/0"))
                    .isEqualTo(capture);
            var report = probe.get(path + "?limit=1").json();
            assertThat(report.get("capture")).isEqualTo(capture);
            assertThat(probe.get(path + "/contention?limit=1").json()).isEqualTo(report);

            String page = path + "/threads?q=bootui-test-waiter&state=TIMED_WAITING&sort=name&direction=desc&limit=1";
            JsonNode row = probe.get(page).json().at("/threads/0");
            String observationId = row.get("observationId").asText();
            String encoded = observationId.replace(":", "%3A");
            assertThat(probe.get(page + "&includeBootUi=false")
                            .json()
                            .get("threads")
                            .size())
                    .isZero();
            assertThat(probe.get(path + "/threads/" + encoded).json()).isEqualTo(row);
            var lock = probe.get(path + "/locks/" + encoded + "?limit=1").json();
            assertThat(lock.get("id").asText()).isEqualTo(observationId);
            assertThat(lock.at("/waiters/0/waiterId").asText()).isEqualTo(observationId);

            var export = probe.post(path + "/export", headers);
            assertThat(export.isJson()).isTrue();
            assertThat(export.headerValues("Content-Disposition"))
                    .containsExactly("attachment; filename=\"bootui-thread-capture-" + id + ".json\"");
            var artifact = export.json();
            assertThat(artifact.get("format").asText()).isEqualTo("bootui-thread-capture");
            assertThat(artifact.get("schemaVersion").asInt()).isEqualTo(1);
            assertThat(artifact.get("capture")).isEqualTo(capture);
            assertThat(artifact.get("threads").size())
                    .isEqualTo(capture.at("/quality/capturedThreads").asInt());

            var mismatch = probe.get(CAPTURES + "/00000000-0000-0000-0000-000000000000/threads/" + encoded);
            assertThat(mismatch.status()).isEqualTo(400);
            assertThat(mismatch.json().get("error").asText())
                    .isEqualTo("Thread observation does not belong to this capture.");
            assertThat(probe.get(path + "/threads?sort=unknown").status()).isEqualTo(400);
            assertThat(probe.get(path + "/contention?offset=-1").status()).isEqualTo(400);
            assertThat(probe.get(CAPTURES + "/bad-id").status()).isEqualTo(400);
            assertThat(probe.post(path + "/export/extra", headers).status()).isEqualTo(404);
            assertThat(probe.post(CAPTURES + "/clear", headers)
                            .json()
                            .get("clearedCaptures")
                            .asInt())
                    .isEqualTo(1);
            assertThat(probe.get(path).status()).isEqualTo(409);
            assertThat(probe.post(path + "/export", headers).status()).isEqualTo(409);
            assertThat(probe.get(CAPTURES).json().get("captures").size()).isZero();
        }
    }

    // Give the capture one known BootUI waiter without depending on the host JVM's other threads.
    private static JsonNode captureWithWaiter(BootUiHttpProbe probe) throws InterruptedException {
        var ready = new CountDownLatch(1);
        var monitor = new Object();
        var waiter = BootUiThreads.newDaemonThread(
                "bootui-test-waiter",
                () -> {
                    synchronized (monitor) {
                        ready.countDown();
                        try {
                            monitor.wait(30_000);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                    }
                },
                BootUiThreads.ENGINE_LOADER);
        waiter.start();
        try {
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            synchronized (monitor) {
                var response = probe.post(CAPTURES, headers(probe));
                assertThat(response.status()).isEqualTo(200);
                return response.json();
            }
        } finally {
            waiter.interrupt();
            waiter.join(5000);
            assertThat(waiter.isAlive()).isFalse();
        }
    }

    @Test
    void validatesObservationRequestsBeforeSchedulingAndExposesStatusAndCancellation() throws Exception {
        try (var app = BootUi.start(settings(Map.of(
                "bootui.threads.max-captures", "4",
                "bootui.threads.max-retained-bytes", "4194304",
                "bootui.threads.max-capture-bytes", "1048576",
                "bootui.threads.capture-deadline-millis", "2100",
                "bootui.threads.observation-samples", "3",
                "bootui.threads.observation-interval-millis", "1500")))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            var headers = headers(probe);
            var limits = probe.get(CAPTURES).json();
            assertThat(limits.get("captureLimit").asInt()).isEqualTo(4);
            assertThat(limits.get("retainedByteLimit").asLong()).isEqualTo(4194304);
            assertThat(limits.get("maxObservationSamples").asInt()).isEqualTo(3);
            assertThat(limits.get("captureDeadlineMillis").asLong()).isEqualTo(2100);
            assertThat(limits.get("observationIntervalMillis").asLong()).isEqualTo(1500);
            for (String body : new String[] {
                "{",
                "[]",
                "{\"sample\":2}",
                "{\"samples\":2,\"samples\":3}",
                "{\"samples\":\"2\"}",
                "{\"samples\":2.5}",
                "{\"samples\":4294967298}",
                "{\"samples\":4}",
                "{\"intervalMillis\":1000.1}",
                "{\"intervalMillis\":999}",
                "{\"samples\":2,\"intervalMillis\":28000}"
            }) {
                assertThat(probe.request("POST", OBSERVATIONS, headers, body).status())
                        .as(body)
                        .isEqualTo(400);
            }
            assertThat(probe.get(CAPTURES).json().get("observationId").isNull()).isTrue();
            var start = probe.request(
                    "POST", OBSERVATIONS + "?includeBootUi=false", headers, "{\"samples\":2,\"intervalMillis\":10000}");
            assertThat(start.status()).isEqualTo(200);
            assertThat(start.json().get("requestedSamples").asInt()).isEqualTo(2);
            String id = start.json().get("id").asText();
            String path = OBSERVATIONS + "/" + id;
            assertThat(probe.get(CAPTURES).json().get("observationId").asText()).isEqualTo(id);
            var status =
                    probe.get(path + "?includeBootUi=false&offset=0&limit=1").json();
            assertThat(status.get("id").asText()).isEqualTo(id);
            assertThat(status.at("/page/limit").asInt()).isEqualTo(1);
            var cancel = probe.post(path + "/cancel?includeBootUi=false", headers);
            assertThat(cancel.json().get("status").asText()).isIn("CANCEL_REQUESTED", "CANCELLED", "COMPLETED");
        }
    }

    @Test
    void readOnlyKeepsInventoryReadableButBlocksEveryAction() throws Exception {
        try (var app = BootUi.start(settings(Map.of("bootui.panels.threads.read-only", "true")))) {
            var probe = new BootUiHttpProbe(app.url().orElseThrow().toString());
            assertThat(probe.get(CAPTURES).status()).isEqualTo(200);
            for (var action : BootUiApiContractCatalog.actions()) {
                if (!"threads".equals(action.panelId())) continue;
                var response = probe.post("/api" + action.relativePath(), headers(probe));
                assertThat(response.status()).as(action.id()).isEqualTo(403);
                assertThat(response.json().get("panel").asText()).isEqualTo("threads");
            }
        }
    }

    @Test
    void sharesTheLiveFootprintFlagAndDisposesAnActiveObservation() {
        var config = settings(Map.of("bootui.threads.observation-samples", "2"));
        var lowFootprint = new AtomicBoolean();
        var threads = new StandaloneThreads(config, RunIdentity.start(), lowFootprint::get);
        var analysis = threads.analysis();
        try (threads) {
            assertThat(analysis.list(null).lowFootprint()).isFalse();
            lowFootprint.set(true);
            assertThat(analysis.list(null).lowFootprint()).isTrue();
            var start = new StandaloneRequest("POST", "/threads/observations", Map.of(), "");
            assertThat(((ThreadObservationReport) threads.handle(start)).requestedSamples())
                    .isEqualTo(2);
        }
        assertThatThrownBy(() -> analysis.list(null))
                .isInstanceOf(ThreadAnalysisException.class)
                .hasMessage("Thread analysis is closed.");
    }

    @Test
    void rejectsInvalidCaptureLimitsAtConstruction() {
        for (String key : new String[] {"max-owned-locks", "ttl-millis", "max-stack-depth", "max-threads"}) {
            var config = settings(Map.of("bootui.threads." + key, "0"));
            assertThatThrownBy(() -> new StandaloneThreads(config, RunIdentity.start(), () -> false))
                    .as(key)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("thread capture limits");
        }
    }

    private static Map<String, String> headers(BootUiHttpProbe probe) {
        return Map.of("Origin", probe.origin(), "Content-Type", "application/json");
    }
}
