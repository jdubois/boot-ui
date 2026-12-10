package io.github.jdubois.bootui.engine.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.engine.journal.WorkloadWindowQualifier.GcOrigin;
import io.github.jdubois.bootui.engine.memory.BootUiDiagnosticGcTracker;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

class WorkloadWindowQualifierTests {

    @Test
    void steadyStateStartAndFloorTreatLossHorizonAsExclusiveAndRequireKnownStartForWarmup() {
        assertThat(WorkloadWindowQualifier.steadyStateFloorMillis(1_000L, 0L, 5_000L))
                .isEqualTo(6_000L);
        assertThat(WorkloadWindowQualifier.steadyStateFloorMillis(1_000L, 9_500L, 5_000L))
                .isEqualTo(9_501L);
        assertThat(WorkloadWindowQualifier.steadyStateFloorMillis(-1L, 4_200L, 5_000L))
                .isEqualTo(4_201L);
        assertThat(WorkloadWindowQualifier.steadyStateFloorMillis(Long.MAX_VALUE, Long.MAX_VALUE, 100L))
                .isEqualTo(Long.MAX_VALUE);

        assertThat(WorkloadWindowQualifier.steadyStateStartMillis(-1L, 4_200L, 5_000L))
                .isEmpty();
        assertThat(WorkloadWindowQualifier.steadyStateStartMillis(-1L, 4_200L, 0L))
                .hasValue(4_201L);
        assertThat(WorkloadWindowQualifier.steadyStateStartMillis(1_000L, 9_500L, 5_000L))
                .hasValue(9_501L);
    }

    @Test
    void diagnosticGcDetectionSeparatesInspectionCausesTrackerAndUnknownProvenance() {
        GcPayload inspection = new GcPayload(
                "G1 Old Generation", 3L, "end of major GC", "Heap Inspection Initiated GC", true, 100, 50);
        GcPayload heapDump =
                new GcPayload("G1 Old Generation", 4L, "end of major GC", "Heap Dump Initiated GC", true, 100, 50);
        GcPayload appSystemGc = new GcPayload("G1 Old Generation", 5L, "end of major GC", "System.gc()", true, 100, 50);
        GcPayload evacuation =
                new GcPayload("G1 Young Generation", 12L, "end of minor GC", "G1 Evacuation Pause", true, 100, 20);

        assertThat(WorkloadWindowQualifier.isDiagnosticGc(inspection, null)).isTrue();
        assertThat(WorkloadWindowQualifier.isDiagnosticGc(heapDump, null)).isTrue();
        assertThat(WorkloadWindowQualifier.isDiagnosticGc(appSystemGc, null)).isFalse();
        assertThat(WorkloadWindowQualifier.isDiagnosticGc(
                        appSystemGc, (collector, id) -> "G1 Old Generation".equals(collector) && id == 5L))
                .isTrue();
        assertThat(WorkloadWindowQualifier.isDiagnosticGc(
                        evacuation, BootUiDiagnosticGcTracker.SHARED::isDiagnosticCollection))
                .isFalse();

        assertThat(WorkloadWindowQualifier.classifyGc(appSystemGc, (c, id) -> GcOrigin.UNKNOWN))
                .isEqualTo(GcOrigin.UNKNOWN);
        assertThat(WorkloadWindowQualifier.classifyGc(inspection, (c, id) -> GcOrigin.UNKNOWN))
                .isEqualTo(GcOrigin.DIAGNOSTIC);
        assertThat(WorkloadWindowQualifier.classifyGc(null, null)).isEqualTo(GcOrigin.UNKNOWN);
    }

    @Test
    void totalVariationDistanceHandlesNullValuesAndHugeProportionalCounts() {
        Map<String, Long> base = Map.of("GET /owners", 80L, "POST /visits", 20L);
        Map<String, Long> close = Map.of("GET /owners", 75L, "POST /visits", 25L);
        Map<String, Long> disjoint = Map.of("GET /admin/export", 100L);

        assertThat(WorkloadWindowQualifier.totalVariationDistance(base, base)).isEqualTo(0.0);
        assertThat(WorkloadWindowQualifier.totalVariationDistance(base, close)).isCloseTo(0.05, Offset.offset(1e-9));
        assertThat(WorkloadWindowQualifier.totalVariationDistance(base, disjoint))
                .isEqualTo(1.0);
        assertThat(WorkloadWindowQualifier.totalVariationDistance(Map.of(), base))
                .isNaN();

        Map<String, Long> withNull = new HashMap<>();
        withNull.put("GET /owners", 80L);
        withNull.put("POST /visits", 20L);
        withNull.put("DELETE /unused", null);
        assertThat(WorkloadWindowQualifier.totalVariationDistance(withNull, base))
                .isCloseTo(0.0, Offset.offset(1e-12));

        Map<String, Long> huge = Map.of("a", Long.MAX_VALUE, "b", Long.MAX_VALUE);
        Map<String, Long> small = Map.of("a", 1L, "b", 1L);
        assertThat(WorkloadWindowQualifier.totalVariationDistance(huge, small)).isCloseTo(0.0, Offset.offset(1e-12));

        assertThat(WorkloadWindowQualifier.mixHomogeneous(base, close, 0.10)).isTrue();
        assertThat(WorkloadWindowQualifier.mixHomogeneous(base, disjoint, 0.25)).isFalse();
        assertThatThrownBy(() -> WorkloadWindowQualifier.mixHomogeneous(base, close, 1.5))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void coLocatedUrlMatchesRawAndShapeFormsAndRejectsSpoofedHosts() {
        List<String> localUrls = List.of(
                "jdbc:postgresql://user:secret@localhost:5432/petclinic?ssl=false",
                "jdbc:mysql://127.0.0.1:3306/app",
                "jdbc:mysql://127.0.0.42:3306/app",
                "jdbc:postgresql://[::1]:5432/app",
                "jdbc:postgresql://[0:0:0:0:0:0:0:1]:5432/app",
                "jdbc:sqlserver://localhost;databaseName=sales",
                "jdbc:sqlserver://localhost\\SQLEXPRESS;databaseName=sales",
                "jdbc:mysql://localhost,db2.prod.internal/app",
                "jdbc:oracle:thin:@//localhost:1521/XEPDB1",
                "jdbc:oracle:thin:@localhost:1521:XE",
                "jdbc:postgresql:///mydb?host=/var/run/postgresql",
                "jdbc:tc:postgresql:17:///testdb",
                "jdbc:h2:mem:testdb",
                "jdbc:postgresql://host.docker.internal:5432/app");
        for (String url : localUrls) {
            assertThat(ComparabilityFacts.isCoLocatedUrl(url)).as(url).isTrue();
        }

        for (String shapeDriven : List.of(
                "jdbc:sqlserver://localhost;databaseName=sales",
                "jdbc:mysql://localhost,db2.prod.internal/app",
                "jdbc:postgresql://[::1]:5432/app",
                "jdbc:tc:postgresql:17:///testdb",
                "jdbc:h2:mem:testdb")) {
            assertThat(ComparabilityFacts.isCoLocatedUrl(ComparabilityFacts.urlShape(shapeDriven)))
                    .as("shape of " + shapeDriven)
                    .isTrue();
        }

        List<String> remoteUrls = List.of(
                "jdbc:postgresql://db.prod.internal:5432/app",
                "jdbc:postgresql://127.prod.internal:5432/app",
                "jdbc:postgresql://127.999.0.1:5432/app",
                "jdbc:postgresql://localhost@db.prod.internal:5432/app",
                "jdbc:postgresql://db.prod.internal/app:mem",
                "jdbc:sqlserver://db.prod.internal;workstationId=dev.containers.internal",
                "jdbc:postgresql:///cloudsql-db?cloudSqlInstance=proj:region:inst");
        for (String url : remoteUrls) {
            assertThat(ComparabilityFacts.isCoLocatedUrl(url)).as(url).isFalse();
            assertThat(ComparabilityFacts.isCoLocatedUrl(ComparabilityFacts.urlShape(url)))
                    .as("shape of " + url)
                    .isFalse();
        }
        assertThat(ComparabilityFacts.isCoLocatedUrl(null)).isFalse();
    }
}
