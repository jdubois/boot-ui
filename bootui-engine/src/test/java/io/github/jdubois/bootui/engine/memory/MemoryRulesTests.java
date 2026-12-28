package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.HeapClassHistogramEntryDto;
import io.github.jdubois.bootui.core.dto.MemoryReport;
import io.github.jdubois.bootui.core.dto.MemoryRuleResultDto;
import io.github.jdubois.bootui.core.dto.MemorySeverityCountDto;
import io.github.jdubois.bootui.core.dto.ThreadInfoDto;
import io.github.jdubois.bootui.core.dto.ThreadStateCountDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorRuleRefusals;
import io.github.jdubois.bootui.engine.advisor.AdvisorScanState;
import io.github.jdubois.bootui.engine.memory.BootUiDiagnosticGcTracker.Accounting;
import io.github.jdubois.bootui.engine.memory.MemoryContext.ClassLoadingData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcEvent;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcSample;
import io.github.jdubois.bootui.engine.memory.MemoryContext.GcTrend;
import io.github.jdubois.bootui.engine.memory.MemoryContext.HeapContentData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.MemoryPoolSnapshot;
import io.github.jdubois.bootui.engine.memory.MemoryContext.PostGcHeapData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.RuntimeData;
import io.github.jdubois.bootui.engine.memory.MemoryContext.ThreadData;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Focused unit tests for the rules reworked or added in the Memory Advisor hardening phase. */
class MemoryRulesTests {

    private static final long MB = 1024L * 1024;
    private static final long GB = 1024L * 1024 * 1024;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-06T08:00:00Z"), ZoneOffset.UTC);

    // --- MEM-HEAP-001: post-GC dual snapshot -------------------------------------------------

    @Test
    void postHistogramOccupancyDoesNotClaimConfirmedFullGcOrRetention() {
        MemoryData memory = memory(500 * MB, 1 * GB, List.of(), null, List.of("-Xmx1g"));
        MemoryContext context =
                context(memory, ThreadData.empty(), new PostGcHeapData(true, 980 * MB, false, -1), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-HEAP-001");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.sampleViolations().get(0))
                .contains("post-histogram snapshot")
                .doesNotContain("after a full GC");
    }

    @Test
    void heapUtilizationHighInSingleSnapshotWithoutPostGcIsReportedMedium() {
        MemoryData memory = memory(980 * MB, 1 * GB, List.of(), null, List.of("-Xmx1g"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-HEAP-001");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
    }

    @Test
    void heapUtilizationThatDropsAfterGcIsNotReported() {
        MemoryData memory = memory(980 * MB, 1 * GB, List.of(), null, List.of("-Xmx1g"));
        MemoryContext context =
                context(memory, ThreadData.empty(), new PostGcHeapData(true, 300 * MB, false, -1), healthyRuntime());

        assertThat(find(scan(context), "MEM-HEAP-001")).isNull();
    }

    @Test
    void heapUtilizationFallsBackToCollectionUsageWhenPostGcHeapIsUnavailable() {
        MemoryPoolSnapshot oldGen = new MemoryPoolSnapshot("G1 Old Gen", 990 * MB, 1 * GB, 1 * GB, 980 * MB);
        MemoryData highAfterCollection = memory(500 * MB, 1 * GB, List.of(oldGen), null, List.of("-Xmx1g"));
        MemoryContext highContext =
                context(highAfterCollection, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto flagged = find(scan(highContext), "MEM-HEAP-001");
        assertThat(flagged).isNotNull();
        assertThat(flagged.sampleViolations().get(0)).contains("collectionUsage");

        MemoryPoolSnapshot reclaimedOldGen = new MemoryPoolSnapshot("G1 Old Gen", 980 * MB, 1 * GB, 1 * GB, 300 * MB);
        MemoryData lowAfterCollection = memory(980 * MB, 1 * GB, List.of(reclaimedOldGen), null, List.of("-Xmx1g"));
        MemoryContext lowContext =
                context(lowAfterCollection, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(lowContext), "MEM-HEAP-001")).isNull();
    }

    // --- MEM-HEAP-002: post-GC old generation ------------------------------------------------

    @Test
    void oldGenerationStillFullAfterGcIsFlagged() {
        MemoryPoolSnapshot oldGen = new MemoryPoolSnapshot("G1 Old Gen", 200 * MB, 512 * MB, 1 * GB);
        MemoryData memory = memory(600 * MB, 2 * GB, List.of(oldGen), null, List.of("-Xmx2g"));
        MemoryContext context = context(
                memory, ThreadData.empty(), new PostGcHeapData(true, 600 * MB, true, 900 * MB), healthyRuntime());

        assertThat(find(scan(context), "MEM-HEAP-002")).isNotNull();
    }

    @Test
    void oldGenerationThatDropsAfterGcIsNotReportedEvenWhenPreGcWasHigh() {
        MemoryPoolSnapshot oldGen = new MemoryPoolSnapshot("G1 Old Gen", 970 * MB, 990 * MB, 1 * GB);
        MemoryData memory = memory(600 * MB, 2 * GB, List.of(oldGen), null, List.of("-Xmx2g"));
        MemoryContext context = context(
                memory, ThreadData.empty(), new PostGcHeapData(true, 600 * MB, true, 100 * MB), healthyRuntime());

        assertThat(find(scan(context), "MEM-HEAP-002")).isNull();
    }

    @Test
    void oldGenerationFallsBackToCollectionUsageWhenPostGcHeapIsUnavailable() {
        MemoryPoolSnapshot highCollectionOldGen =
                new MemoryPoolSnapshot("G1 Old Gen", 400 * MB, 950 * MB, 1 * GB, 900 * MB);
        MemoryData highMemory = memory(600 * MB, 2 * GB, List.of(highCollectionOldGen), null, List.of("-Xmx2g"));
        MemoryContext highContext =
                context(highMemory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto flagged = find(scan(highContext), "MEM-HEAP-002");
        assertThat(flagged).isNotNull();
        assertThat(flagged.sampleViolations().get(0)).contains("collectionUsage");

        MemoryPoolSnapshot lowCollectionOldGen =
                new MemoryPoolSnapshot("G1 Old Gen", 920 * MB, 950 * MB, 1 * GB, 200 * MB);
        MemoryData lowMemory = memory(600 * MB, 2 * GB, List.of(lowCollectionOldGen), null, List.of("-Xmx2g"));
        MemoryContext lowContext =
                context(lowMemory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(lowContext), "MEM-HEAP-002")).isNull();
    }

    // --- MEM-HEAP-003: dead unbounded-heap branch removed ------------------------------------

    @Test
    void heapMaxNotReportedIsSkippedNotFlagged() {
        MemoryData memory = memory(500 * MB, 0, List.of(), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-HEAP-003");

        // Should be skipped, not a violation
        assertThat(result).isNull();
    }

    // --- MEM-HEAP-004: compressed-oops with ground-truth VM option ---------------------------

    @Test
    void compressedOopsCliffIsSkippedForZgc() {
        MemoryData memory = memory(10 * GB, 40 * GB, List.of(), null, List.of("-Xmx40g"), List.of("ZGC Cycles"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-HEAP-004")).isNull();
    }

    @Test
    void compressedOopsCliffReportsHotSpotErgonomicDisableAboveBoundary() {
        MemoryData memory =
                memory(10 * GB, 40 * GB, List.of(), null, List.of("-Xmx40g"), List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithCompressedOops(Boolean.FALSE);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-HEAP-004")).isNotNull();
    }

    @Test
    void compressedOopsCliffIsSkippedWhenExplicitlyDisabled() {
        MemoryData memory = memory(
                10 * GB,
                40 * GB,
                List.of(),
                null,
                List.of("-Xmx40g", "-XX:-UseCompressedOops"),
                List.of("G1 Young Generation"));
        MemoryContext context = context(
                memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtimeWithCompressedOops(Boolean.FALSE));

        assertThat(find(scan(context), "MEM-HEAP-004")).isNull();
    }

    @Test
    void compressedOopsBoundaryShiftsWithObjectAlignment() {
        MemoryData memory = memory(
                10 * GB,
                70 * GB,
                List.of(),
                null,
                List.of("-Xmx70g", "-XX:ObjectAlignmentInBytes=16"),
                List.of("G1 Young Generation"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-HEAP-004");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("object alignment 16 bytes");
    }

    @Test
    void heapFarAboveCompressedOopsBoundaryIsNotDescribedAsJustAbove() {
        MemoryData memory =
                memory(10 * GB, 47 * GB, List.of(), null, List.of("-Xmx47g"), List.of("G1 Young Generation"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-HEAP-004")).isNull();
    }

    @Test
    void classicXmx32gIsReportedBecauseTheEffectiveLimitIsBelow32GiB() {
        // HotSpot keeps compressed oops only up to 32 GiB minus alignment padding, so -Xmx32g turns them off.
        MemoryData memory =
                memory(10 * GB, 32 * GB - 64 * MB, List.of(), null, List.of("-Xmx32g"), List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithOptions(Boolean.FALSE, 32 * GB, 8, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        MemoryRuleResultDto result = find(scan(context), "MEM-HEAP-004");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("INFO");
        assertThat(result.sampleViolations().get(0))
                .contains("32.00 GiB")
                .contains("compressed object pointers are off");
    }

    @Test
    void liveCompressedOopsInEffectPassesEvenNearTheLimit() {
        MemoryData memory =
                memory(10 * GB, 31 * GB, List.of(), null, List.of("-Xmx31g"), List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithOptions(Boolean.TRUE, 31 * GB, 8, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-HEAP-004")).isNull();
    }

    @Test
    void compressedOopsOffAtASmallHeapIsNotACliff() {
        MemoryData memory = memory(1 * GB, 4 * GB, List.of(), null, List.of("-Xmx4g"), List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithOptions(Boolean.FALSE, 4 * GB, 8, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-HEAP-004")).isNull();
    }

    @Test
    void unknownLiveFlagReportsAHeapAtTheEncodingLimit() {
        // The Serial/Parallel MXBean maximum excludes a survivor space; the live MaxHeapSize is preferred.
        MemoryData memory = memory(
                10 * GB, 32 * GB - 64 * MB, List.of(), null, List.of("-Xmx32g"), List.of("Copy", "MarkSweepCompact"));
        RuntimeData runtime = runtimeWithOptions(null, 32 * GB, -1, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-HEAP-004")).isNotNull();
    }

    @Test
    void liveObjectAlignmentAndLastAlignmentArgumentAreUsed() {
        MemoryData memory = memory(
                10 * GB,
                70 * GB,
                List.of(),
                null,
                List.of("-Xmx70g", "-XX:ObjectAlignmentInBytes=8", "-XX:ObjectAlignmentInBytes=16"),
                List.of("G1 Young Generation"));
        MemoryContext fromArguments = context(
                memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtimeWithOptions(null, -1, -1, null));
        MemoryContext fromLiveOption = context(
                memory,
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                runtimeWithOptions(Boolean.FALSE, 70 * GB, 16, null));

        assertThat(find(scan(fromArguments), "MEM-HEAP-004").sampleViolations().get(0))
                .contains("object alignment 16 bytes");
        assertThat(find(scan(fromLiveOption), "MEM-HEAP-004")).isNotNull();
    }

    @Test
    void laterExplicitReenableDoesNotSuppressTheCliff() {
        MemoryData memory = memory(
                10 * GB,
                32 * GB,
                List.of(),
                null,
                List.of("-Xmx32g", "-XX:-UseCompressedOops", "-XX:+UseCompressedOops"),
                List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithOptions(Boolean.FALSE, 32 * GB, 8, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-HEAP-004")).isNotNull();
    }

    // --- MEM-FOOTPRINT-002: platform thread stack reservation --------------------------------

    @Test
    void largeAbsoluteStackReservationWithoutContainerIsLow() {
        ThreadData threads = threads(1100);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of("-Xmx2g"));
        MemoryContext context = context(memory, threads, PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
    }

    @Test
    void stackReservationLargeRelativeToContainerWithoutCurrentUsageIsLow() {
        // Container current-usage is unknown (containerMemoryCurrentBytes not supplied), so the rule
        // cannot confirm resident risk; a reservation alone stays LOW.
        ThreadData threads = threads(300);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 1 * GB, List.of("-Xmx2g"));
        MemoryContext context = context(memory, threads, PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.sampleViolations().get(0)).contains("virtual-memory reservation, not confirmed");
    }

    @Test
    void reservationsAboveTheContainerLimitKeepTheirActualShareWithoutImplyingResidentPressure() {
        MemoryData memory = memoryWithCurrent(128 * MB, 432 * MB, GB, 256 * MB);
        MemoryContext context = context(memory, threads(1536), PostGcHeapData.unavailable(), healthyRuntime());

        var results = scan(context);
        var stacks = find(results, "MEM-FOOTPRINT-002");
        assertThat(stacks.sampleViolations().get(0))
                .contains("150% of the container memory limit", "not confirmed resident");
        var envelope = find(results, "MEM-FOOTPRINT-001");
        assertThat(envelope.sampleViolations().get(0)).contains("200% of the container memory limit");
        assertThat(envelope.severity()).isEqualTo("LOW");
        assertThat(find(results, "MEM-FOOTPRINT-003")).isNull();
    }

    @Test
    void stackReservationDoesNotDoubleCountTouchedPagesToEscalateSeverity() {
        // 300 threads * 1 MiB stack = 300 MiB reservation, >=20% of the 1 GiB limit (ratio breach).
        // Container usage already includes touched stack pages; adding all reserved pages again
        // cannot corroborate resident pressure.
        ThreadData threads = threads(300);
        MemoryData memory = memoryWithCurrent(256 * MB, 2 * GB, 1 * GB, 800 * MB);
        MemoryContext context = context(memory, threads, PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.sampleViolations().get(0)).contains("not confirmed resident");
    }

    @Test
    void stackReservationLargeButLittleResidentUsageIsNotEscalatedToHigh() {
        // Regression test for the audited false positive: many idle/shallow threads reserve a large
        // amount of virtual address space (2 GiB of 4 GiB limit, an easy ratio breach) while actual
        // resident usage is small (300 MiB), so realizing the whole reservation would not come close
        // to breaching the limit (2348 MiB < 4096 MiB). It stays LOW: a reservation is not charged memory.
        ThreadData threads = threads(2048);
        MemoryData memory = memoryWithCurrent(256 * MB, 2 * GB, 4 * GB, 300 * MB);
        MemoryContext context = context(memory, threads, PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
    }

    @Test
    void modestStackReservationIsNotFlagged() {
        ThreadData threads = threads(40);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of("-Xmx2g"));
        MemoryContext context = context(memory, threads, PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-FOOTPRINT-002")).isNull();
    }

    // --- MEM-THREAD-002: absolute trigger now requires minimum ratio -------------------------

    @Test
    void manyBlockedThreadsInLargePoolBelowRatioThresholdNotFlagged() {
        // 25 blocked out of 500 = 5% < 10% MIN_RATIO_FOR_ABSOLUTE
        ThreadData threads = new ThreadData(
                500,
                500,
                0,
                false,
                false,
                List.of(),
                List.of(new ThreadStateCountDto("BLOCKED", 25), new ThreadStateCountDto("RUNNABLE", 475)),
                List.of());
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                threads,
                PostGcHeapData.unavailable(),
                healthyRuntime());

        assertThat(find(scan(context), "MEM-THREAD-002")).isNull();
    }

    @Test
    void blockedThreadsAbsoluteWithSufficientRatioIsFlagged() {
        // 25 blocked out of 100 = 25% >= both thresholds
        ThreadData threads = new ThreadData(
                100,
                100,
                0,
                false,
                false,
                List.of(),
                List.of(new ThreadStateCountDto("BLOCKED", 25), new ThreadStateCountDto("RUNNABLE", 75)),
                List.of());
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                threads,
                PostGcHeapData.unavailable(),
                healthyRuntime());

        assertThat(find(scan(context), "MEM-THREAD-002")).isNotNull();
    }

    // --- MEM-CONTENT-003: all array types excluded -------------------------------------------

    @Test
    void objectArrayDoesNotTriggerDominantClassRule() {
        // Object[] is routinely the top class; it should be excluded, not flagged
        List<HeapClassHistogramEntryDto> histogram = List.of(
                new HeapClassHistogramEntryDto(1, "Object[]", 100_000, 80 * MB),
                new HeapClassHistogramEntryDto(2, "java.lang.String", 50_000, 10 * MB));
        HeapContentData heap = new HeapContentData(true, histogram, 150_000, 120 * MB);
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()), ThreadData.empty(), heap, healthyRuntime());

        assertThat(find(scan(context), "MEM-CONTENT-003")).isNull();
    }

    @Test
    void nonArrayClassDominatingHeapIsFlagged() {
        List<HeapClassHistogramEntryDto> histogram = List.of(
                new HeapClassHistogramEntryDto(1, "com.example.BigCache", 500, 80 * MB),
                new HeapClassHistogramEntryDto(2, "java.lang.String", 50_000, 5 * MB));
        HeapContentData heap = new HeapContentData(true, histogram, 50_500, 100 * MB);
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()), ThreadData.empty(), heap, healthyRuntime());

        assertThat(find(scan(context), "MEM-CONTENT-003")).isNotNull();
    }

    // --- MEM-CONTENT-002: dynamic severity ---------------------------------------------------

    @Test
    void largeCollectionShareIsMedium() {
        List<HeapClassHistogramEntryDto> histogram =
                List.of(new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, 120 * MB));
        HeapContentData heap = new HeapContentData(true, histogram, 2_000_000, 150 * MB);
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()), ThreadData.empty(), heap, healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-CONTENT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
    }

    @Test
    void smallerUncorroboratedCollectionIsLow() {
        List<HeapClassHistogramEntryDto> histogram =
                List.of(new HeapClassHistogramEntryDto(1, "java.util.ArrayList", 1_000, 60 * MB));
        HeapContentData heap = new HeapContentData(true, histogram, 1_000, 600 * MB);
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()), ThreadData.empty(), heap, healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-CONTENT-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
    }

    @ParameterizedTest
    @CsvSource({
        "16, -1, 64, NONE",
        "16, 0, 64, LOW",
        "16, 1, 64, LOW",
        "32, -1, 320, NONE",
        "32, 0, 320, LOW",
        "32, 1, 320, LOW",
        "50, -1, 1024, NONE",
        "50, 0, 1024, LOW",
        "50, 1, 1024, LOW",
        "64, -1, 128, LOW",
        "64, 0, 128, MEDIUM",
        "64, 1, 128, MEDIUM",
        "80, -1, 320, LOW",
        "80, 0, 320, MEDIUM",
        "80, 1, 320, MEDIUM",
        "100, -1, 1024, LOW",
        "100, 0, 1024, MEDIUM",
        "100, 1, 1024, MEDIUM"
    })
    void collectionByteFloorsAndExistingShareAndAbsoluteBoundariesAreInclusive(
            long mebibytes, long byteOffset, long totalMebibytes, String expectedSeverity) {
        MemoryContext context = histogramContext(
                totalMebibytes * MB,
                new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, mebibytes * MB + byteOffset));

        MemoryRuleResultDto result = new CollectionBloatRule().evaluate(context);

        assertThat(result.status()).isEqualTo(expectedSeverity.equals("NONE") ? "PASS" : "VIOLATION");
        if (!expectedSeverity.equals("NONE")) {
            assertThat(result.severity()).isEqualTo(expectedSeverity);
            assertThat(result.violationCount()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "16, -1, 32, PASS",
        "16, 0, 32, VIOLATION",
        "16, 1, 32, VIOLATION",
        "32, -1, 128, PASS",
        "32, 0, 128, VIOLATION",
        "32, 1, 128, VIOLATION"
    })
    void dominantClassRequiresBothTheInclusiveByteFloorAndShare(
            long mebibytes, long byteOffset, long totalMebibytes, String expectedStatus) {
        MemoryContext context = histogramContext(
                totalMebibytes * MB,
                new HeapClassHistogramEntryDto(1, "com.example.Document", 2_000_000, mebibytes * MB + byteOffset));

        MemoryRuleResultDto result = new DominantClassRule().evaluate(context);

        assertThat(result.status()).isEqualTo(expectedStatus);
        assertThat(result.severity()).isEqualTo("LOW");
    }

    @Test
    void tinyDevelopmentHistogramDoesNotTurnLargeRelativeSharesIntoContentFindings() {
        MemoryContext context = histogramContext(
                10 * MB,
                new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 200_000, 8 * MB),
                new HeapClassHistogramEntryDto(2, "com.example.Document", 50_000, 2 * MB));

        assertThat(new CollectionBloatRule().evaluate(context).status()).isEqualTo("PASS");
        assertThat(new DominantClassRule().evaluate(context).status()).isEqualTo("PASS");
    }

    @Test
    void dominantCollectionIsOwnedByContent002WithoutSuppressingOtherDominantClasses() {
        MemoryContext context = histogramContext(
                256 * MB,
                new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, 120 * MB),
                new HeapClassHistogramEntryDto(2, "com.example.Document", 2_000_000, 80 * MB),
                new HeapClassHistogramEntryDto(3, "byte[]", 2_000_000, 56 * MB));

        MemoryRuleResultDto collection = new CollectionBloatRule().evaluate(context);
        MemoryRuleResultDto dominant = new DominantClassRule().evaluate(context);

        assertThat(collection.severity()).isEqualTo("MEDIUM");
        assertThat(collection.sampleViolations()).singleElement().asString().contains("java.util.HashMap$Node");
        assertThat(dominant.status()).isEqualTo("VIOLATION");
        assertThat(dominant.severity()).isEqualTo("LOW");
        assertThat(dominant.sampleViolations())
                .singleElement()
                .asString()
                .contains("com.example.Document")
                .doesNotContain("java.util.HashMap$Node");

        MemoryContext onlyCollection = histogramContext(
                150 * MB, new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, 120 * MB));
        assertThat(new CollectionBloatRule().evaluate(onlyCollection).status()).isEqualTo("VIOLATION");
        assertThat(new DominantClassRule().evaluate(onlyCollection).status()).isEqualTo("PASS");
    }

    @Test
    void collectionLikeNameWithoutAnOwnedRowRemainsEligibleForDominantClass() {
        MemoryContext context = histogramContext(
                64 * MB,
                new HeapClassHistogramEntryDto(1, "java.util.HashMapApplication", 2_000_000, 32 * MB),
                new HeapClassHistogramEntryDto(2, "java.util.HashMap$Node", 200_000, 4 * MB));

        assertThat(new CollectionBloatRule().evaluate(context).status()).isEqualTo("PASS");
        MemoryRuleResultDto dominant = new DominantClassRule().evaluate(context);
        assertThat(dominant.status()).isEqualTo("VIOLATION");
        assertThat(dominant.sampleViolations()).singleElement().asString().contains("java.util.HashMapApplication");
    }

    @ParameterizedTest
    @CsvSource({"-1, LOW", "0, MEDIUM", "1, MEDIUM"})
    void combinedCollectionFloorAppliesToAllSelectedBytesNotEachRowsSeverity(long byteOffset, String expectedSeverity) {
        MemoryContext context = histogramContext(
                128 * MB,
                new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, 32 * MB),
                new HeapClassHistogramEntryDto(2, "java.util.LinkedHashMap$Entry", 2_000_000, 32 * MB + byteOffset));

        MemoryRuleResultDto result = new CollectionBloatRule().evaluate(context);

        assertThat(result.status()).isEqualTo("VIOLATION");
        assertThat(result.severity()).isEqualTo(expectedSeverity);
        assertThat(result.violationCount()).isEqualTo(2);
    }

    @Test
    void calibratedContentGroupsKeepRawDetailsSeverityCountsAndDismissalsConsistent() {
        MemoryContext context = histogramContext(
                256 * MB,
                new HeapClassHistogramEntryDto(1, "com.example.Document", 2_000_000, 100 * MB),
                new HeapClassHistogramEntryDto(2, "java.util.HashMap$Node", 2_000_000, 80 * MB),
                new HeapClassHistogramEntryDto(3, "byte[]", 2_000_000, 44 * MB),
                new HeapClassHistogramEntryDto(4, "java.util.ArrayList", 2_000_000, 32 * MB));
        MemoryScanner scanner = new MemoryScanner(() -> context, CLOCK);

        MemoryReport report = scanner.scan();

        assertThat(report.results())
                .extracting(MemoryRuleResultDto::id)
                .containsExactly("MEM-CONTENT-002", "MEM-CONTENT-003");
        MemoryRuleResultDto collection = find(report, "MEM-CONTENT-002");
        MemoryRuleResultDto dominant = find(report, "MEM-CONTENT-003");
        assertThat(collection.severity()).isEqualTo("MEDIUM");
        assertThat(collection.violationCount()).isEqualTo(2);
        assertThat(collection.sampleViolations())
                .containsExactly(
                        "java.util.HashMap$Node occupies 80.0 MiB (31% of histogram bytes, shallow) across 2000000 instances; confirm this collection is bounded.",
                        "java.util.ArrayList occupies 32.0 MiB (12% of histogram bytes, shallow) across 2000000 instances; confirm this collection is bounded.");
        assertThat(dominant.severity()).isEqualTo("LOW");
        assertThat(dominant.violationCount()).isEqualTo(1);
        assertThat(report.severityCounts())
                .contains(new MemorySeverityCountDto("MEDIUM", 2), new MemorySeverityCountDto("LOW", 1));
        assertThat(report.violationDetails().total()).isEqualTo(3);
        var page = scanner.ruleViolations(
                "MEM-CONTENT-002", report.violationDetails().scanId(), 0, 100);
        assertThat(page.violationCount()).isEqualTo(2);
        assertThat(page.violations()).containsExactlyElementsOf(collection.sampleViolations());

        MemoryReport dismissed = scanner.applyDismissals(report, java.util.Set.of("MEM-CONTENT-002"));
        assertThat(find(dismissed, "MEM-CONTENT-002").dismissed()).isTrue();
        assertThat(find(dismissed, "MEM-CONTENT-003").dismissed()).isFalse();
        assertThat(dismissed.violationsFound()).isEqualTo(1);
        assertThat(dismissed.severityCounts().stream()
                        .filter(count -> count.count() > 0)
                        .toList())
                .containsExactly(new MemorySeverityCountDto("LOW", 1));
        assertThat(dismissed.violationDetails()).isEqualTo(report.violationDetails());
        assertThat(find(dismissed, "MEM-CONTENT-002").sampleViolations())
                .containsExactlyElementsOf(collection.sampleViolations());
    }

    @Test
    void contentCalibrationNeverTurnsMissingFailedOrUnknownTotalHistogramIntoHealthyEvidence() {
        List<HeapContentData> unavailable = List.of(
                HeapContentData.unavailable(),
                HeapContentData.failed(),
                new HeapContentData(true, List.of(), 0, 0),
                new HeapContentData(
                        true,
                        List.of(new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 100, 32 * MB)),
                        100,
                        -1));
        for (HeapContentData heap : unavailable) {
            MemoryContext context = context(
                    memory(256 * MB, 2 * GB, List.of(), null, List.of()), ThreadData.empty(), heap, healthyRuntime());
            for (MemoryRule rule :
                    List.of(new CollectionBloatRule(), new DominantClassRule(), new BoxedNumbersRule())) {
                MemoryEvaluation evaluation = rule.evaluateWithEvidence(context);
                assertThat(evaluation.result().status())
                        .as("%s: %s", rule.definition().id(), heap)
                        .isEqualTo(heap.collectionError() == null ? "SKIPPED" : "ERROR");
                assertThat(evaluation.usable()).isFalse();
                assertThat(evaluation.requiredUnknown()).isTrue();
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"50, LOW", "100, MEDIUM"})
    void knownAbsoluteCollectionFindingsSurviveAnUnknownShareWithIncompleteEvidence(
            long mebibytes, String expectedSeverity) {
        MemoryContext context = histogramContext(
                -1, new HeapClassHistogramEntryDto(1, "java.util.HashMap$Node", 2_000_000, mebibytes * MB));

        MemoryEvaluation evaluation = new CollectionBloatRule().evaluateWithEvidence(context);

        assertThat(evaluation.result().status()).isEqualTo("VIOLATION");
        assertThat(evaluation.result().severity()).isEqualTo(expectedSeverity);
        assertThat(evaluation.result().violationCount()).isEqualTo(1);
        assertThat(evaluation.result().sampleViolations())
                .singleElement()
                .asString()
                .contains("histogram share unavailable")
                .doesNotContain("0%");
        assertThat(evaluation.usable()).isTrue();
        assertThat(evaluation.requiredUnknown()).isTrue();
    }

    // --- MEM-GC-003: recent GC overhead (cross-scan trend) -----------------------------------

    @Test
    void firstScanEstablishesGcBaselineWithoutFlagging() {
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                new RuntimeData(600_000, 10_000, 100, 0, -1, MB, 4, -1, -1, null));
        MemoryScanner scanner = new MemoryScanner(() -> context, CLOCK);

        assertThat(find(scanner.scan(), "MEM-GC-003")).isNull();
    }

    @Test
    void highRecentGcOverheadIsFlaggedOnSecondScan() {
        MemoryContext first = gcContext(600_000, 10_000, 100);
        MemoryContext second = gcContext(620_000, 16_000, 130);
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();
        MemoryRuleResultDto result = find(scanner.scan(), "MEM-GC-003");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("HIGH");
    }

    @Test
    void shortWindowBetweenScansSkipsRecentGcOverhead() {
        MemoryContext first = gcContext(600_000, 10_000, 100);
        MemoryContext second = gcContext(605_000, 16_000, 130);
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();

        assertThat(find(scanner.scan(), "MEM-GC-003")).isNull();
    }

    @Test
    void recentGcOverheadExcludesTheScansOwnForcedGc() {
        MemoryContext first = gcContext(600_000, 10_000, 100);
        MemoryContext second = new MemoryContext(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                HeapContentData.unavailable(),
                PostGcHeapData.unavailable(),
                ClassLoadingData.empty(),
                new RuntimeData(620_000, 30_000, 200, 0, -1, MB, 4, -1, -1, null),
                new GcSample(619_000, 16_000, 130),
                GcTrend.unavailable());
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();
        MemoryRuleResultDto result = find(scanner.scan(), "MEM-GC-003");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("6000 ms");
    }

    // --- MEM-GC-002: concurrent-cycle beans excluded from overhead ---------------------------

    @Test
    void concurrentCycleBeanIsRecognised() {
        assertThat(MemoryCollector.isConcurrentCycleBean("ZGC Cycles")).isTrue();
        assertThat(MemoryCollector.isConcurrentCycleBean("ZGC Major Cycles")).isTrue();
        assertThat(MemoryCollector.isConcurrentCycleBean("Shenandoah Cycles")).isTrue();
        assertThat(MemoryCollector.isConcurrentCycleBean("G1 Concurrent GC")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("ConcurrentMarkSweep")).isTrue();
        assertThat(MemoryCollector.isConcurrentCycleBean("G1 Young Generation")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("G1 Old Generation")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("ZGC Pauses")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("Shenandoah Pauses")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("Copy")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean("MarkSweepCompact")).isFalse();
        assertThat(MemoryCollector.isConcurrentCycleBean(null)).isFalse();
    }

    // --- MEM-POOL-005: Compressed Class Space -----------------------------------------------

    @Test
    void compressedClassSpaceNearMaxIsFlagged() {
        MemoryPoolSnapshot ccs = new MemoryPoolSnapshot("Compressed Class Space", 900 * MB, 950 * MB, GB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(ccs), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-005");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
    }

    @Test
    void lowCompressedClassSpaceUsageIsNotFlagged() {
        MemoryPoolSnapshot ccs = new MemoryPoolSnapshot("Compressed Class Space", 200 * MB, 250 * MB, GB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(ccs), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-005")).isNull();
    }

    @Test
    void compressedClassSpaceNearMaxNotesCompactObjectHeadersWhenEnabled() {
        MemoryPoolSnapshot ccs = new MemoryPoolSnapshot("Compressed Class Space", 900 * MB, 950 * MB, GB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(ccs), null, List.of("-XX:+UseCompactObjectHeaders"));
        MemoryContext fromInputArg =
                context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(fromInputArg), "MEM-POOL-005");
        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0))
                .contains("UseCompactObjectHeaders")
                .contains("22-bit");

        RuntimeData liveCompactHeaders = new RuntimeData(
                300_000, 1_500, 50, 0, -1, MB, 4, -1, -1, null, -1, -1, null, -1, -1, -1, null, Boolean.TRUE);
        MemoryContext fromLiveOption = context(
                memory(256 * MB, 2 * GB, List.of(ccs), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                liveCompactHeaders);
        assertThat(find(scan(fromLiveOption), "MEM-POOL-005").sampleViolations().get(0))
                .contains("UseCompactObjectHeaders")
                .contains("JEP 450")
                .contains("JEP 519")
                .contains("JEP 534");

        // On JDK 27+, JEP 534 enables Compact Object Headers by default unless explicitly disabled
        MemoryContext jdk27Default = context(
                        memory(256 * MB, 2 * GB, List.of(ccs), null, List.of()),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(27);
        assertThat(find(scan(jdk27Default), "MEM-POOL-005").sampleViolations().get(0))
                .contains("JEP 534");

        MemoryContext jdk27ExplicitlyDisabled = context(
                        memory(256 * MB, 2 * GB, List.of(ccs), null, List.of("-XX:-UseCompactObjectHeaders")),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(27);
        assertThat(find(scan(jdk27ExplicitlyDisabled), "MEM-POOL-005")
                        .sampleViolations()
                        .get(0))
                .doesNotContain("UseCompactObjectHeaders");
    }

    // --- MEM-FOOTPRINT-003: container memory current usage ----------------------------------

    @Test
    void containerCurrentNearLimitIsFlagged() {
        MemoryData memory = memoryWithCurrent(256 * MB, 2 * GB, 4 * GB, 3700L * MB);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-003");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("HIGH");
    }

    @Test
    void containerCurrentWithNoLimitIsSkipped() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-FOOTPRINT-003")).isNull();
    }

    @Test
    void containerCurrentWellBelowLimitIsNotFlagged() {
        MemoryData memory = memoryWithCurrent(256 * MB, 2 * GB, 4 * GB, GB);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-FOOTPRINT-003")).isNull();
    }

    @Test
    void reclaimableInactiveFileCacheDoesNotTriggerContainerPressure() {
        MemoryData memory = memoryWithWorkingSet(256 * MB, 2 * GB, 4 * GB, 3700L * MB, 2 * GB);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-FOOTPRINT-003")).isNull();
    }

    // --- MEM-GC-004: Serial GC on multi-core ------------------------------------------------

    @Test
    void serialGcOnMultiCoreIsFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of(), List.of("Copy", "MarkSweepCompact"));
        RuntimeData runtime = runtimeWithCpus(4);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-004");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("4-CPU");
    }

    @Test
    void serialGcOnSingleCpuIsSkipped() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of(), List.of("Copy", "MarkSweepCompact"));
        RuntimeData runtime = runtimeWithCpus(1);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-GC-004")).isNull();
    }

    @Test
    void g1GcDoesNotTriggerSerialGcRule() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of(), List.of("G1 Young Generation"));
        RuntimeData runtime = runtimeWithCpus(8);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-GC-004")).isNull();
    }

    @Test
    void serialGcOnMultiCoreWithSmallContainerMemoryIsSkipped() {
        // Below Oracle's historical "server-class machine" threshold (2 CPUs AND ~2 GiB memory):
        // a 512 MiB container limit means Serial GC is the JVM's own correct ergonomics choice here,
        // even though 4 CPUs are visible.
        MemoryData memory =
                memory(256 * MB, 2 * GB, List.of(), 512 * MB, List.of(), List.of("Copy", "MarkSweepCompact"));
        RuntimeData runtime = runtimeWithCpus(4);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-GC-004")).isNull();
    }

    @Test
    void serialGcOnMultiCoreWithSufficientContainerMemoryIsFlagged() {
        // 4 CPUs and a 4 GiB container limit are both above the "server-class machine" threshold, so
        // Serial GC is a genuine misconfiguration here.
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of(), List.of("Copy", "MarkSweepCompact"));
        RuntimeData runtime = runtimeWithCpus(4);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-004");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("4-CPU");
    }

    // --- MEM-GC-005: G1 Full GC frequency ---------------------------------------------------

    @Test
    void g1FullGcCountIncreaseIsFlagged() {
        MemoryContext first =
                gcContextWithCollectors(600_000, 10_000, Map.of("G1 Young Generation", 100L, "G1 Old Generation", 0L));
        MemoryContext second =
                gcContextWithCollectors(620_000, 11_000, Map.of("G1 Young Generation", 110L, "G1 Old Generation", 2L));
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();
        MemoryRuleResultDto result = find(scanner.scan(), "MEM-GC-005");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("2 time(s)");
        // Full-GC activity does not identify allocation failure: explicit GC and diagnostics count too.
        assertThat(result.sampleViolations().get(0)).doesNotContainIgnoringCase("single-threaded");
        assertThat(result.severity()).isEqualTo("INFO");
        assertThat(result.description()).contains("explicit GC", "diagnostic", "does not identify the cause");
    }

    @Test
    void noG1FullGcDoesNotTriggerRule() {
        MemoryContext first =
                gcContextWithCollectors(600_000, 10_000, Map.of("G1 Young Generation", 100L, "G1 Old Generation", 0L));
        MemoryContext second =
                gcContextWithCollectors(620_000, 11_000, Map.of("G1 Young Generation", 110L, "G1 Old Generation", 0L));
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();

        assertThat(find(scanner.scan(), "MEM-GC-005")).isNull();
    }

    @Test
    void g1FullGcLifetimeCountIsNotReportedAsAScanDelta() {
        MemoryContext first =
                gcContextWithCollectors(600_000, 10_000, Map.of("G1 Young Generation", 100L, "G1 Old Generation", 3L));
        MemoryContext second =
                gcContextWithCollectors(620_000, 11_000, Map.of("G1 Young Generation", 110L, "G1 Old Generation", 3L));
        MemoryScanner scanner = new MemoryScanner(sequence(first, second), CLOCK);

        scanner.scan();

        assertThat(find(scanner.scan(), "MEM-GC-005")).isNull();
    }

    // --- MEM-POOL-001: Metaspace saturation (test coverage gap) ------------------------------

    @Test
    void metaspaceNearMaxIsFlagged() {
        MemoryPoolSnapshot metaspace = new MemoryPoolSnapshot("Metaspace", 90 * MB, 95 * MB, 100 * MB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(metaspace), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-001");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("90% full").contains("JVM uptime 5m");

        MemoryContext unknownUptime =
                context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), RuntimeData.empty());
        assertThat(new MetaspaceSaturationRule().evaluate(unknownUptime).sampleViolations())
                .singleElement()
                .asString()
                .contains("90% full")
                .doesNotContain("JVM uptime");
    }

    @Test
    void metaspaceBelowThresholdIsNotFlagged() {
        MemoryPoolSnapshot metaspace = new MemoryPoolSnapshot("Metaspace", 50 * MB, 60 * MB, 100 * MB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(metaspace), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-001")).isNull();
    }

    @Test
    void metaspaceWithoutConfiguredMaxIsInapplicableWhileNegativeUsageIsUnknownEvidence() {
        MemoryPoolSnapshot unboundedMetaspace = new MemoryPoolSnapshot("Metaspace", 90 * MB, 95 * MB, -1);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(unboundedMetaspace), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryEvaluation inapplicable = new MetaspaceSaturationRule().evaluateWithEvidence(context);
        assertThat(inapplicable.result().status()).isEqualTo("SKIPPED");
        assertThat(inapplicable.usable()).isFalse();
        assertThat(inapplicable.requiredUnknown()).isFalse();
        assertThat(find(scan(context), "MEM-POOL-001")).isNull();

        MemoryPoolSnapshot unknownUsed = new MemoryPoolSnapshot("Metaspace", -1, 95 * MB, 100 * MB);
        MemoryEvaluation unknown = new MetaspaceSaturationRule()
                .evaluateWithEvidence(context(
                        memory(256 * MB, 2 * GB, List.of(unknownUsed), null, List.of()),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime()));
        assertThat(unknown.result().status()).isEqualTo("SKIPPED");
        assertThat(unknown.usable()).isFalse();
        assertThat(unknown.requiredUnknown()).isTrue();
    }

    // --- MEM-POOL-002: code cache saturation (test coverage gap) -----------------------------

    @Test
    void singleFullCodeHeapSegmentIsNotFlaggedBecauseHotSpotFallsBackToAnotherSegment() {
        MemoryData memory = memory(
                256 * MB,
                2 * GB,
                List.of(
                        new MemoryPoolSnapshot("CodeHeap 'non-nmethods'", 5 * MB, 5 * MB, 5 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'profiled nmethods'", 20 * MB, 30 * MB, 120 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'non-profiled nmethods'", 10 * MB, 20 * MB, 120 * MB)),
                null,
                List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-002")).isNull();
    }

    @Test
    void fullCompiledMethodSegmentsAreFlaggedEvenWhenTheAggregateLooksHealthy() {
        // nmethods cannot fall back into the non-nmethods segment, so an oversized non-nmethods heap
        // must not hide exhausted compiled-method capacity.
        MemoryData memory = memory(
                256 * MB,
                2 * GB,
                List.of(
                        new MemoryPoolSnapshot("CodeHeap 'non-nmethods'", 5 * MB, 10 * MB, 200 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'profiled nmethods'", 58 * MB, 60 * MB, 60 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'non-profiled nmethods'", 57 * MB, 60 * MB, 60 * MB)),
                null,
                List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-002");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.sampleViolations().get(0)).contains("compiled-method").contains("95% full");
        assertThat(result.sampleViolations()).anyMatch(detail -> detail.contains("'profiled nmethods'"));
    }

    @Test
    void aggregateCodeCacheNearMaxIsFlagged() {
        MemoryData memory = memory(
                256 * MB,
                2 * GB,
                List.of(
                        new MemoryPoolSnapshot("CodeHeap 'non-nmethods'", 5 * MB, 5 * MB, 5 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'profiled nmethods'", 112 * MB, 115 * MB, 120 * MB),
                        new MemoryPoolSnapshot("CodeHeap 'non-profiled nmethods'", 108 * MB, 115 * MB, 120 * MB)),
                null,
                List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-002");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("The code cache is 91% full");
    }

    @Test
    void codeCacheWithAnUndefinedSegmentMaximumIsSkipped() {
        MemoryData memory = memory(
                256 * MB,
                2 * GB,
                List.of(
                        new MemoryPoolSnapshot("CodeHeap 'non-nmethods'", 5 * MB, 5 * MB, -1),
                        new MemoryPoolSnapshot("CodeHeap 'profiled nmethods'", 119 * MB, 120 * MB, 120 * MB)),
                null,
                List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(new CodeCacheSaturationRule().evaluate(context).status()).isEqualTo("SKIPPED");
    }

    @Test
    void codeCacheBelowThresholdIsNotFlagged() {
        MemoryPoolSnapshot segment = new MemoryPoolSnapshot("CodeHeap 'non-nmethods'", 2 * MB, 3 * MB, 5 * MB);
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(segment), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-002")).isNull();
    }

    @Test
    void noCodeCachePoolIsSkipped() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-002")).isNull();
    }

    // --- MEM-POOL-003: direct buffer growth (test coverage gap) ------------------------------

    @Test
    void directBufferNearExplicitCapIsFlagged() {
        MemoryData memory = new MemoryData(
                256 * MB,
                256 * MB,
                2 * GB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                90 * MB,
                90 * MB,
                20,
                100 * MB,
                List.of("-XX:MaxDirectMemorySize=100m"),
                List.of("G1 Young Generation"),
                null,
                null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-003");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("effective NIO direct-memory cap");
    }

    @Test
    void directBufferNearCapIsMediumWhenExplicitGcIsDisabled() {
        MemoryContext context =
                directBufferContext(90 * MB, List.of("-XX:MaxDirectMemorySize=100m", "-XX:+DisableExplicitGC"));

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-003");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.sampleViolations().get(0)).contains("-XX:+DisableExplicitGC is set");
    }

    @Test
    void laterExplicitGcReenableKeepsDirectBufferFindingLow() {
        MemoryContext context = directBufferContext(
                90 * MB, List.of("-XX:MaxDirectMemorySize=100m", "-XX:+DisableExplicitGC", "-XX:-DisableExplicitGC"));

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-003");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.sampleViolations().get(0)).doesNotContain("DisableExplicitGC");
    }

    @Test
    void disabledExplicitGcAloneDoesNotCreateADirectBufferFinding() {
        MemoryContext context =
                directBufferContext(50 * MB, List.of("-XX:MaxDirectMemorySize=100m", "-XX:+DisableExplicitGC"));

        assertThat(find(scan(context), "MEM-POOL-003")).isNull();
    }

    @Test
    void directBufferNearEffectiveHeapCapIsFlagged() {
        // The collector resolved the live HotSpot default to max heap.
        MemoryData memory = new MemoryData(
                256 * MB,
                256 * MB,
                1 * GB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                900 * MB,
                900 * MB,
                20,
                1 * GB,
                List.of("-Xmx1g"),
                List.of("G1 Young Generation"),
                null,
                null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-POOL-003");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("effective NIO direct-memory cap");
    }

    @Test
    void modestDirectBufferUsageIsNotFlagged() {
        MemoryData memory = new MemoryData(
                256 * MB,
                256 * MB,
                2 * GB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                10 * MB,
                10 * MB,
                5,
                100 * MB,
                List.of("-XX:MaxDirectMemorySize=100m"),
                List.of("G1 Young Generation"),
                null,
                null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-POOL-003")).isNull();
    }

    // --- MEM-GC-001: missing heap sizing in container (test coverage gap) --------------------

    @Test
    void containerLimitWithoutHeapSizingIsFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-001");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("-Xmx");
    }

    @Test
    void containerLimitWithExplicitMaxHeapIsNotFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-Xmx2g"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-001")).isNull();
    }

    @Test
    void containerLimitWithHotSpotMaxHeapAliasIsNotFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MaxHeapSize=2g"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-001")).isNull();
    }

    @Test
    void containerLimitWithRamPercentageIsNotFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MaxRAMPercentage=75.0"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-001")).isNull();
    }

    @Test
    void containerLimitWithMaxRamFractionOnlyCountsBeforeJdk24AndMaxRamAloneNeverCounts() {
        MemoryData fractionMemory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MaxRAMFraction=2"));
        MemoryContext jdk21Fraction = context(
                        fractionMemory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())
                .withJavaFeatureVersion(21);
        assertThat(find(scan(jdk21Fraction), "MEM-GC-001")).isNull();

        for (int jdk : List.of(24, 25, 26, 27)) {
            MemoryRuleResultDto expiredFraction = find(scan(jdk21Fraction.withJavaFeatureVersion(jdk)), "MEM-GC-001");
            assertThat(expiredFraction).as("JDK %d", jdk).isNotNull();
            assertThat(expiredFraction.sampleViolations().get(0)).contains("expired in JDK 24");
        }

        for (int jdk : List.of(21, 25, 26, 27)) {
            MemoryData maxRamOnly = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MaxRAM=4g"))
                    .withJavaFeatureVersion(jdk);
            MemoryRuleResultDto maxRamFlagged = find(
                    scan(context(maxRamOnly, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                    "MEM-GC-001");
            assertThat(maxRamFlagged).as("MaxRAM alone on JDK %d", jdk).isNotNull();
            assertThat(maxRamFlagged.sampleViolations().get(0))
                    .contains(jdk >= 27 ? "removed in JDK 27" : "JVM-visible RAM");
        }

        MemoryData pairedPercentages = memory(
                256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MaxRAMPercentage=75.0", "-XX:MinRAMPercentage=75.0"));
        assertThat(find(
                        scan(context(
                                pairedPercentages, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                        "MEM-GC-001"))
                .isNull();

        for (String malformed :
                List.of("-Xmx", "-XX:MaxHeapSize=", "-XX:MaxRAMPercentage=", "-XX:MaxRAMPercentageX=75")) {
            MemoryData invalid = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of(malformed));
            assertThat(find(
                            scan(context(invalid, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                            "MEM-GC-001"))
                    .as(malformed)
                    .isNotNull();
        }
    }

    @Test
    void containerLimitWithOnlyMinRamPercentageIsStillFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-XX:MinRAMPercentage=50.0"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-001")).isNotNull();
    }

    @Test
    void noContainerLimitIsSkipped() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of());
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-001")).isNull();
    }

    // --- MEM-GC-007: container support explicitly disabled -----------------------------------

    @Test
    void disabledContainerSupportWithCgroupLimitIsHighPriority() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), 4 * GB, List.of("-Xmx2g", "-XX:-UseContainerSupport"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-007");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations().get(0)).contains("-XX:-UseContainerSupport");
    }

    @Test
    void disabledContainerSupportWithoutCgroupLimitIsNotFlagged() {
        MemoryData memory = memory(256 * MB, 2 * GB, List.of(), null, List.of("-XX:-UseContainerSupport"));
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-007")).isNull();
    }

    // --- MEM-FOOTPRINT-001: configured container headroom ------------------------------------

    @Test
    void maximumHeapIsUsedForConfiguredContainerHeadroom() {
        MemoryData memory = new MemoryData(
                256 * MB,
                512 * MB,
                7 * GB,
                128 * MB,
                512 * MB,
                -1,
                List.of(),
                64 * MB,
                64 * MB,
                10,
                -1,
                List.of("-Xmx7g"),
                List.of("G1 Young Generation"),
                8 * GB,
                null);
        MemoryContext context = context(memory, threads(128), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto result = find(scan(context), "MEM-FOOTPRINT-001");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.sampleViolations().get(0)).contains("maximum heap").contains("headroom");
    }

    @Test
    void configuredContainerHeadroomDowngradesToLowWhenCrossedOnlyByThreadStacksWithLowWorkingSet() {
        // coreFootprint = 512 MiB + 120 MiB + 0 = 632 MiB (61% of 1 GiB < 90%).
        // Adding 300 threads * 1 MiB = 300 MiB reaches 932 MiB (91% >= 90%), while cgroup workingSet is 400 MiB (39% <
        // 75%).
        MemoryData lowWorkingSetMemory = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                100 * MB,
                120 * MB,
                -1,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                500 * MB,
                400 * MB,
                List.of());
        MemoryContext lowWorkingSetContext =
                context(lowWorkingSetMemory, threads(300), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto downgraded = find(scan(lowWorkingSetContext), "MEM-FOOTPRINT-001");
        assertThat(downgraded).isNotNull();
        assertThat(downgraded.severity()).isEqualTo("LOW");

        // When cgroup workingSet is >= 75% (800 MiB = 78%), severity remains MEDIUM.
        MemoryData highWorkingSetMemory = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                100 * MB,
                120 * MB,
                -1,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                850 * MB,
                800 * MB,
                List.of());
        MemoryContext highWorkingSetContext =
                context(highWorkingSetMemory, threads(300), PostGcHeapData.unavailable(), healthyRuntime());

        MemoryRuleResultDto staysMedium = find(scan(highWorkingSetContext), "MEM-FOOTPRINT-001");
        assertThat(staysMedium).isNotNull();
        assertThat(staysMedium.severity()).isEqualTo("MEDIUM");
    }

    // --- MEM-CLASS-001: excessive loaded classes (test coverage gap) -------------------------

    @Test
    void manyLoadedClassesWithLittleUnloadingIsFlagged() {
        MemoryContext context = classLoadingContext(60_000, 60_000, 100);

        MemoryRuleResultDto result = find(scan(context), "MEM-CLASS-001");

        assertThat(result).isNotNull();
        assertThat(result.sampleViolations().get(0)).contains("60000 classes");
        // The framework-fairness caveat (item 6): Spring-style runtime proxy/autoconfiguration class
        // generation structurally loads more classes than an equivalent build-time framework, so the
        // description must call this out rather than implying the threshold is framework-neutral.
        assertThat(result.description()).containsIgnoringCase("framework");
    }

    @Test
    void historicalUnloadingDoesNotSuppressCurrentClassCountContext() {
        MemoryContext context = classLoadingContext(60_000, 60_000, 700);

        assertThat(find(scan(context), "MEM-CLASS-001").severity()).isEqualTo("INFO");
    }

    @Test
    void modestLoadedClassCountIsNotFlagged() {
        MemoryContext context = classLoadingContext(10_000, 10_000, 0);

        assertThat(find(scan(context), "MEM-CLASS-001")).isNull();
    }

    // --- MEM-GC-008: non-generational ZGC ----------------------------------------------------

    @Test
    void nonGenerationalZgcWithReadableOptionIsInformational() {
        MemoryData memory =
                memory(1 * GB, 4 * GB, List.of(), null, List.of("-XX:+UseZGC"), List.of("ZGC Cycles", "ZGC Pauses"));
        RuntimeData runtime = runtimeWithOptions(null, -1, -1, Boolean.FALSE);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-008");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("INFO");
        assertThat(result.sampleViolations().get(0))
                .contains("JDK 21-22 default")
                .contains("-XX:+ZGenerational");
    }

    @Test
    void explicitNonGenerationalZgcIsToldToRemoveTheDeprecatedFlag() {
        MemoryData memory = memory(
                1 * GB,
                4 * GB,
                List.of(),
                null,
                List.of("-XX:+UseZGC", "-XX:-ZGenerational"),
                List.of("ZGC Cycles", "ZGC Pauses"));
        RuntimeData runtime = runtimeWithOptions(null, -1, -1, Boolean.FALSE);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(find(scan(context), "MEM-GC-008").sampleViolations().get(0))
                .contains("-XX:-ZGenerational keeps the legacy mode");
        assertThat(find(scan(context.withJavaFeatureVersion(23)), "MEM-GC-008")
                        .sampleViolations()
                        .get(0))
                .contains("-XX:-ZGenerational keeps the legacy mode")
                .contains("removed in JDK 24")
                .contains("JDK-8369983");
        assertThat(new NonGenerationalZgcRule().definition().recommendation())
                .contains("JDK 21-22")
                .contains("JDK-8369983")
                .contains("fails JVM startup");
    }

    @Test
    void zgcWithoutAReadableGenerationalOptionIsNotReported() {
        // JDK 17-20: non-generational is the only ZGC mode, and ZGenerational does not exist.
        MemoryData memory =
                memory(1 * GB, 4 * GB, List.of(), null, List.of("-XX:+UseZGC"), List.of("ZGC Cycles", "ZGC Pauses"));
        RuntimeData runtime = runtimeWithOptions(null, -1, -1, null);
        MemoryContext context = context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), runtime);

        assertThat(new NonGenerationalZgcRule().evaluate(context).status()).isEqualTo("SKIPPED");
    }

    @Test
    void generationalZgcAndOtherCollectorsAreNotReported() {
        MemoryData generational = memory(
                1 * GB,
                4 * GB,
                List.of(),
                null,
                List.of("-XX:+UseZGC"),
                List.of("ZGC Minor Cycles", "ZGC Minor Pauses", "ZGC Major Cycles", "ZGC Major Pauses"));
        MemoryData g1 = memory(1 * GB, 4 * GB, List.of(), null, List.of(), List.of("G1 Young Generation"));
        RuntimeData generationalRuntime = runtimeWithOptions(null, -1, -1, Boolean.TRUE);
        RuntimeData g1Runtime = runtimeWithOptions(null, -1, -1, Boolean.FALSE);

        assertThat(find(
                        scan(context(
                                generational, ThreadData.empty(), PostGcHeapData.unavailable(), generationalRuntime)),
                        "MEM-GC-008"))
                .isNull();
        assertThat(find(scan(context(g1, ThreadData.empty(), PostGcHeapData.unavailable(), g1Runtime)), "MEM-GC-008"))
                .isNull();
    }

    @Test
    void concurrentCycleEventIsNotReportedAsALongGcEvent() {
        GcEvent zgcCycle = new GcEvent(7, 290_000, 2_400, "ZGC Major Cycles");
        MemoryContext context = gcEventContext(zgcCycle, GcEvent.unavailable());

        assertThat(find(scan(context), "MEM-GC-006")).isNull();
    }

    // --- MEM-GC-006: latest GC event duration -------------------------------------------------

    @Test
    void latestGcEventAboveThresholdIsFlagged() {
        RuntimeData runtime = runtimeWithLastGcPause(1_500, "G1 Young Generation");
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                runtime);

        MemoryRuleResultDto result = find(scan(context), "MEM-GC-006");

        assertThat(result).isNotNull();
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.sampleViolations().get(0)).contains("1500 ms").contains("G1 Young Generation");
    }

    @Test
    void latestGcEventBelowThresholdIsNotFlagged() {
        RuntimeData runtime = runtimeWithLastGcPause(200, "G1 Young Generation");
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                runtime);

        assertThat(find(scan(context), "MEM-GC-006")).isNull();
    }

    @Test
    void latestGcEventUnavailableIsSkipped() {
        MemoryContext context = context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                healthyRuntime());

        assertThat(find(scan(context), "MEM-GC-006")).isNull();
    }

    @Test
    void priorScansHistogramGcEventIsNotReportedAsANewOutlier() {
        GcEvent applicationEvent = new GcEvent(5, 500, 200, "G1 Young Generation");
        GcEvent histogramEvent = new GcEvent(6, 1_000, 1_500, "G1 Old Generation");
        MemoryScanner scanner = new MemoryScanner(
                sequence(
                        gcEventContext(applicationEvent, histogramEvent),
                        gcEventContext(histogramEvent, new GcEvent(7, 2_000, 1_500, "G1 Old Generation"))),
                CLOCK);

        assertThat(find(scanner.scan(), "MEM-GC-006")).isNull();
        assertThat(find(scanner.scan(), "MEM-GC-006")).isNull();
    }

    // --- Retired rules: MEM-HEAP-008, MEM-POOL-007, MEM-CLASS-002, MEM-THREAD-004 ------------

    @Test
    void retiredMemoryRulesStayReservedAndNeverEmitFindings() {
        assertThat(MemoryRules.RETIRED_RULE_IDS)
                .isEqualTo(MemoryRuleRegistry.RETIRED_RULE_IDS)
                .isEqualTo(MemoryScanner.RETIRED_RULE_IDS)
                .contains("MEM-HEAP-008", "MEM-POOL-007", "MEM-CLASS-002", "MEM-THREAD-004");

        ThreadInfoDto hotThread = new ThreadInfoDto(
                42,
                "netty-nio-1",
                "RUNNABLE",
                5,
                false,
                false,
                290_000L,
                100_000L,
                0,
                0,
                false,
                false,
                false,
                null,
                null,
                null,
                List.of());
        ThreadData threads = new ThreadData(
                20,
                20,
                5,
                true,
                false,
                List.of(),
                List.of(new ThreadStateCountDto("RUNNABLE", 20)),
                List.of(hotThread));
        MemoryScanner scanner = new MemoryScanner(
                sequence(
                        retiredSignalsContext(100 * MB, 100 * MB, threads, 60_000L),
                        retiredSignalsContext(150 * MB, 150 * MB, threads, 60_000L),
                        retiredSignalsContext(200 * MB, 200 * MB, threads, 60_000L),
                        retiredSignalsContext(250 * MB, 250 * MB, threads, 60_000L)),
                CLOCK);

        scanner.scan();
        scanner.scan();
        scanner.scan();
        MemoryReport fourthScan = scanner.scan();

        assertThat(fourthScan.results())
                .extracting(MemoryRuleResultDto::id)
                .doesNotContainAnyElementsOf(MemoryRules.RETIRED_RULE_IDS);
    }

    // --- MEM-FOOTPRINT-005: cgroup v2 memory.high and memory.events --------------------------

    @Test
    void cgroupV2MemoryHighNearLimitIsMediumAndAtOrAboveLimitIsHigh() {
        MemoryData nearHigh = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                720 * MB,
                700 * MB,
                List.of(),
                768 * MB,
                new MemoryContext.CgroupMemoryEvents(0, 0, 0, 0));
        MemoryRuleResultDto medium = find(
                scan(context(nearHigh, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                "MEM-FOOTPRINT-005");
        assertThat(medium).isNotNull();
        assertThat(medium.severity()).isEqualTo("MEDIUM");
        assertThat(medium.sampleViolations().get(0)).contains("91%").contains("memory.high");

        MemoryData aboveHigh = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                800 * MB,
                780 * MB,
                List.of(),
                768 * MB,
                new MemoryContext.CgroupMemoryEvents(0, 0, 0, 0));
        MemoryRuleResultDto high = find(
                scan(context(aboveHigh, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                "MEM-FOOTPRINT-005");
        assertThat(high).isNotNull();
        assertThat(high.severity()).isEqualTo("HIGH");
    }

    @Test
    void cgroupV2MemoryEventsFlagThrottlingAtMediumAndOomKillAtHigh() {
        MemoryData throttled = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                400 * MB,
                380 * MB,
                List.of(),
                null,
                new MemoryContext.CgroupMemoryEvents(8, 1, 0, 0));
        MemoryRuleResultDto medium = find(
                scan(context(throttled, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                "MEM-FOOTPRINT-005");
        assertThat(medium).isNotNull();
        assertThat(medium.severity()).isEqualTo("MEDIUM");
        assertThat(medium.sampleViolations().get(0)).contains("high=8, max=1");

        MemoryData oomKilled = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                400 * MB,
                380 * MB,
                List.of(),
                null,
                new MemoryContext.CgroupMemoryEvents(0, 0, 2, 1));
        MemoryRuleResultDto high = find(
                scan(context(oomKilled, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                "MEM-FOOTPRINT-005");
        assertThat(high).isNotNull();
        assertThat(high.severity()).isEqualTo("HIGH");
        assertThat(high.sampleViolations().get(0)).contains("oom_kill=1");
    }

    @ParameterizedTest
    @CsvSource({
        "16, -1, 100, 0, PASS",
        "16, 0, 160, 1, PASS",
        "16, 0, 160, 0, LOW",
        "64, -1, 200, 0, LOW",
        "64, 0, 256, 1, LOW",
        "64, 0, 256, 0, MEDIUM"
    })
    void boxedNumbersRequireBothCombinedSizeAndShare(long mib, int delta, long total, int extra, String expected) {
        MemoryContext context = histogramContext(
                total * MB + extra,
                new HeapClassHistogramEntryDto(1, "java.lang.Long", 500_000, (mib - 8) * MB + delta),
                new HeapClassHistogramEntryDto(2, "java.lang.Integer", 524_288, 8 * MB));
        MemoryEvaluation evaluation = new BoxedNumbersRule().evaluateWithEvidence(context);
        assertThat(evaluation.usable()).isTrue();
        if (expected.equals("PASS")) {
            assertThat(evaluation.result().status()).isEqualTo("PASS");
        } else {
            MemoryRuleResultDto result = find(scan(context), "MEM-CONTENT-006");
            assertThat(result.severity()).isEqualTo(expected);
            assertThat(result.sampleViolations())
                    .anySatisfy(detail -> assertThat(detail).contains("java.lang.Long", "500000", "shallow"));
        }
    }

    @Test
    void boxedRowsGiveWayToTheNextDominantClassEvenAfterDismissal() {
        var context = histogramContext(
                256 * MB,
                new HeapClassHistogramEntryDto(1, "java.lang.Integer", 6_291_456, 96 * MB),
                new HeapClassHistogramEntryDto(2, "example.Document", 2_000_000, 80 * MB),
                new HeapClassHistogramEntryDto(3, "java.lang.Long", 100, 2400),
                new HeapClassHistogramEntryDto(4, "java.lang.Double", 100, 2400),
                new HeapClassHistogramEntryDto(5, "java.lang.Float", 100, 1600),
                new HeapClassHistogramEntryDto(6, "java.lang.Short", 100, 1600),
                new HeapClassHistogramEntryDto(7, "java.lang.Character", 100, 1600));
        var scanner = new MemoryScanner(() -> context, CLOCK);
        var report = scanner.scan();
        var boxed = find(report, "MEM-CONTENT-006");
        assertThat(boxed.violationCount()).isEqualTo(1);
        assertThat(report.severityCounts()).contains(new MemorySeverityCountDto("MEDIUM", 1));
        assertThat(boxed.sampleViolations())
                .hasSize(1)
                .allSatisfy(detail -> assertThat(detail)
                        .contains("java.lang.Integer", "6291956")
                        .endsWith("Shallow bytes do not identify the owning collection."));
        assertThat(scanner.ruleViolations(
                                "MEM-CONTENT-006", report.violationDetails().scanId(), 0, 100)
                        .violations())
                .containsExactlyElementsOf(boxed.sampleViolations());
        var dismissed = scanner.applyDismissals(report, java.util.Set.of("MEM-CONTENT-006"));
        assertThat(find(dismissed, "MEM-CONTENT-003").sampleViolations())
                .singleElement()
                .asString()
                .contains("example.Document");
    }

    @Test
    void boxedNumbersDistinguishExcludedClassesFromMissingEvidence() {
        var rule = new BoxedNumbersRule();
        var excluded = histogramContext(
                128 * MB,
                new HeapClassHistogramEntryDto(1, "java.lang.Boolean", 1_000_000, 32 * MB),
                new HeapClassHistogramEntryDto(2, "java.lang.Byte", 1_000_000, 32 * MB),
                new HeapClassHistogramEntryDto(3, "java.lang.Integer[]", 1_000_000, 32 * MB),
                new HeapClassHistogramEntryDto(4, "example.Double", 1_000_000, 32 * MB));
        assertThat(rule.evaluateWithEvidence(excluded).usable()).isFalse();
        assertThat(rule.evaluateWithEvidence(excluded).requiredUnknown()).isFalse();
        for (long total : List.of(-1L, 0L)) {
            var missing = rule.evaluateWithEvidence(
                    histogramContext(total, new HeapClassHistogramEntryDto(1, "java.lang.Double", 1_000_000, 24 * MB)));
            assertThat(missing.result().status()).isEqualTo("SKIPPED");
            assertThat(missing.requiredUnknown()).isTrue();
        }
    }

    // --- MEM-CONTENT-005: dynamic ClassLoaders and generated proxy bloat ---------------------

    @Test
    void dynamicClassLoaderAccumulationIsFlaggedAtLowAndMediumThresholds() {
        HeapContentData lowLoaders = new HeapContentData(
                true,
                List.of(
                        new HeapClassHistogramEntryDto(1, "groovy.lang.GroovyClassLoader", 60, 9_600),
                        new HeapClassHistogramEntryDto(2, "java.lang.String", 10_000, 240_000)),
                10_060,
                249_600);
        MemoryRuleResultDto low = find(
                scan(context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        lowLoaders,
                        healthyRuntime())),
                "MEM-CONTENT-005");
        assertThat(low).isNotNull();
        assertThat(low.severity()).isEqualTo("LOW");
        assertThat(low.sampleViolations().get(0))
                .contains("groovy.lang.GroovyClassLoader")
                .contains("60");

        HeapContentData mediumLoaders = new HeapContentData(
                true, List.of(new HeapClassHistogramEntryDto(1, "java.net.URLClassLoader", 260, 41_600)), 260, 41_600);
        MemoryRuleResultDto medium = find(
                scan(context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        mediumLoaders,
                        healthyRuntime())),
                "MEM-CONTENT-005");
        assertThat(medium).isNotNull();
        assertThat(medium.severity()).isEqualTo("MEDIUM");
    }

    @Test
    void generatedProxyClassBloatIsFlaggedAtLowAndMediumThresholds() {
        HeapContentData lowProxies = new HeapContentData(
                true,
                List.of(new HeapClassHistogramEntryDto(1, "java.lang.String", 100, 2_400)),
                5_100,
                165_600,
                null,
                List.of(),
                0,
                5_000,
                5_000,
                160_000);
        MemoryRuleResultDto low = find(
                scan(context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        lowProxies,
                        healthyRuntime())),
                "MEM-CONTENT-005");
        assertThat(low).isNotNull();
        assertThat(low.severity()).isEqualTo("LOW");
        assertThat(low.sampleViolations().get(0)).contains("5000 generated proxy classes");

        HeapContentData mediumProxies = new HeapContentData(
                true,
                List.of(new HeapClassHistogramEntryDto(1, "java.lang.String", 100, 2_400)),
                10_100,
                322_400,
                null,
                List.of(),
                0,
                10_000,
                10_000,
                320_000);
        MemoryRuleResultDto medium = find(
                scan(context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        mediumProxies,
                        healthyRuntime())),
                "MEM-CONTENT-005");
        assertThat(medium).isNotNull();
        assertThat(medium.severity()).isEqualTo("MEDIUM");
    }

    // --- MEM-GC-009: external System.gc() pauses ---------------------------------------------

    @Test
    void externalSystemGcPauseIsFlaggedAtLowAndEscalatesToMediumWhenFrequentOrLong() {
        MemoryContext singleShort = context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withExplicitGc(new MemoryContext.ExplicitGcData(1, 180, 180, "G1 Old Generation"));
        MemoryRuleResultDto low = new ExternalExplicitGcRule().evaluate(singleShort);
        assertThat(low).isNotNull();
        assertThat(low.severity()).isEqualTo("LOW");
        assertThat(low.sampleViolations().get(0))
                .contains("1 external stop-the-world System.gc()")
                .contains("G1 Old Generation")
                .contains("180 ms");

        MemoryContext repeated =
                singleShort.withExplicitGc(new MemoryContext.ExplicitGcData(3, 120, 340, "G1 Old Generation"));
        assertThat(new ExternalExplicitGcRule().evaluate(repeated).severity()).isEqualTo("MEDIUM");

        MemoryContext longPause =
                singleShort.withExplicitGc(new MemoryContext.ExplicitGcData(1, 650, 650, "PS MarkSweep"));
        assertThat(new ExternalExplicitGcRule().evaluate(longPause).severity()).isEqualTo("MEDIUM");
    }

    @Test
    void heapInspectionAndConcurrentExplicitGcAreNotFlaggedByMemGc009() {
        GcEvent heapInspection = new GcEvent(4, 250_000, 800, "G1 Old Generation", "Heap Inspection Initiated GC");
        MemoryContext inspectionContext = gcEventContext(heapInspection, GcEvent.unavailable());
        assertThat(find(scan(inspectionContext), "MEM-GC-009")).isNull();

        MemoryData concurrentExplicit =
                memory(256 * MB, 2 * GB, List.of(), null, List.of("-XX:+ExplicitGCInvokesConcurrent"));
        assertThat(new ExternalExplicitGcRule()
                        .evaluate(context(
                                concurrentExplicit, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime()))
                        .status())
                .isEqualTo("SKIPPED");

        // Unobserved notification source must report SKIPPED (requiredUnknown = true), never a false PASS
        MemoryContext unobserved = context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withExplicitGc(MemoryContext.ExplicitGcData.unobserved());
        MemoryEvaluation unobservedEval = new ExternalExplicitGcRule().evaluateWithEvidence(unobserved);
        assertThat(unobservedEval.result().status()).isEqualTo("SKIPPED");
        assertThat(unobservedEval.requiredUnknown()).isTrue();
        assertThat(unobservedEval.usable()).isFalse();
    }

    @Test
    void diagnosticTrackerFiltersNonExplicitAndBootUiOwnedGcsWhileRetainingPreActionAndCappedEvents() {
        var sample = new java.util.concurrent.atomic.AtomicReference<>(
                new GcSample(10_000L, 100L, 5L, Map.of("G1 Old Generation", 2L)));
        var event = new java.util.concurrent.atomic.AtomicReference<>(GcEvent.unavailable());
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(sample::get, event::get, false);
        assertThat(tracker.snapshot().explicitGc().notificationsObserved()).isFalse();

        // Non-explicit causes and non-STW/young collectors are ignored
        tracker.recordGcNotification(
                "G1 Old Generation", 1L, "end of major GC", "Heap Inspection Initiated GC", 5_000L, 400L);
        tracker.recordGcNotification(
                "G1 Old Generation", 1L, "end of major GC", "Heap Dump Initiated GC", 5_000L, 400L);
        tracker.recordGcNotification("G1 Young Generation", 3L, "end of minor GC", "System.gc()", 6_000L, 30L);
        tracker.recordGcNotification("G1 Concurrent GC", 1L, "end of GC", "System.gc()", 6_100L, 20L);
        tracker.recordGcNotification("ZGC Major Pauses", 1L, "end of GC pause", "System.gc()", 6_200L, 2L);
        assertThat(tracker.snapshot().explicitGc().count()).isZero();
        assertThat(tracker.snapshot().explicitGc().notificationsObserved()).isTrue();

        // During a BootUI action (activeDepth > 0), a delayed notification for an earlier application GC (gcId <= 2)
        // is retained, while the BootUI action's own GC (gcId == 3) is excluded.
        tracker.run(() -> {
            tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 9_500L, 210L);
            sample.set(new GcSample(11_000L, 500L, 6L, Map.of("G1 Old Generation", 3L)));
            event.set(new GcEvent(3L, 11_000L, 400L, "G1 Old Generation", "System.gc()"));
            tracker.recordGcNotification("G1 Old Generation", 3L, "end of major GC", "System.gc()", 11_000L, 400L);
        });
        // Duplicate delivery of gcId 2 is deduplicated; late delivery of diagnostic gcId 3 is ignored
        tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 9_500L, 210L);
        tracker.recordGcNotification("G1 Old Generation", 3L, "end of major GC", "System.gc()", 11_000L, 400L);
        assertThat(tracker.snapshot().explicitGc().count()).isEqualTo(1L);
        assertThat(tracker.snapshot().explicitGc().maxDurationMillis()).isEqualTo(210L);
        var window = tracker.observeExplicitGc(null, tracker.snapshot().epoch(), 11_000L);
        assertThat(window.data().count()).isEqualTo(1L);
        assertThat(window.data().maxDurationMillis()).isEqualTo(210L);
        assertThat(window.data().limitation()).isNull();
        assertThat(tracker.snapshot().gcCount()).isEqualTo(1L);

        // Exceeding the 128-entry retention cap preserves the exact total count and max duration
        for (long id = 10L; id < 150L; id++) {
            tracker.recordGcNotification(
                    "G1 Old Generation", id, "end of major GC", "System.gc()", id * 1_000L, id == 20L ? 900L : 50L);
        }
        assertThat(tracker.snapshot().explicitGc().count()).isEqualTo(141L);
        assertThat(tracker.snapshot().explicitGc().maxDurationMillis()).isEqualTo(900L);
    }

    @Test
    void delayedExternalGcEndingAtDiagnosticStartIsNotAttributedToBootUiWithoutCollectorIds() {
        var sample = new java.util.concurrent.atomic.AtomicReference<>(new GcSample(1_000L, 100L, 1L));
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(sample::get, GcEvent::unavailable);
        var baseline = tracker.observeExplicitGc(null, 0L, 500L);
        tracker.run(() -> {
            tracker.recordGcNotification("G1 Old Generation", -1L, "end of major GC", "System.gc()", 1_000L, 100L);
            sample.set(new GcSample(2_000L, 200L, 2L));
            tracker.recordGcNotification("G1 Old Generation", -1L, "end of major GC", "System.gc()", 2_000L, 100L);
        });
        tracker.recordGcNotification("G1 Old Generation", -1L, "end of major GC", "System.gc()", 1_000L, 100L);
        tracker.recordGcNotification("G1 Old Generation", -1L, "end of major GC", "System.gc()", 2_000L, 100L);
        var observed = tracker.observeExplicitGc(baseline.cursor(), 0L, 2_000L);
        assertThat(observed.data().count()).isEqualTo(1L);
        assertThat(observed.data().maxDurationMillis()).isEqualTo(100L);
        assertThat(observed.data().limitation()).isNull();
        assertThat(tracker.snapshot().gcCount()).isEqualTo(1L);
        assertThat(tracker.snapshot().explicitGc().count()).isEqualTo(1L);
    }

    @Test
    void explicitGcWindowsUseExclusiveSinceAndInclusiveThroughWithLateAndDuplicateDelivery() {
        BootUiDiagnosticGcTracker tracker =
                new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable, true, () -> 100L);
        tracker.recordGcNotification("G1 Old Generation", 1L, "end of major GC", "System.gc()", 100L, 900L);
        tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 200L, 100L);
        tracker.recordGcNotification("PS MarkSweep", 2L, "end of major GC", "System.gc()", 200L, 150L);
        tracker.recordGcNotification("PS MarkSweep", 2L, "end of major GC", "System.gc()", 200L, 150L);
        var first = tracker.observeExplicitGc(null, 0L, 200L);
        assertThat(first.data().count()).isEqualTo(2L);
        assertThat(first.data().maxDurationMillis()).isEqualTo(150L);
        assertThat(first.data().totalDurationMillis()).isEqualTo(250L);
        assertThat(first.data().limitation()).isNull();

        tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 200L, 100L);
        tracker.recordGcNotification("G1 Old Generation", 3L, "end of major GC", "System.gc()", 201L, 50L);
        tracker.recordGcNotification("G1 Old Generation", 4L, "end of major GC", "System.gc()", 300L, 60L);
        tracker.recordGcNotification("G1 Old Generation", 5L, "end of major GC", "System.gc()", 301L, 70L);
        var second = tracker.observeExplicitGc(first.cursor(), 0L, 300L);
        assertThat(second.data().count()).isEqualTo(2L);
        assertThat(second.data().totalDurationMillis()).isEqualTo(110L);
        assertThat(second.data().limitation()).isNull();

        // A newly delivered event on an already assessed boundary cannot be counted in the next interval.
        tracker.recordGcNotification("MarkSweepCompact", 1L, "end of major GC", "System.gc()", 300L, 900L);
        var delayed = tracker.observeExplicitGc(second.cursor(), 0L, 400L);
        assertThat(delayed.data().count()).isEqualTo(1L);
        assertThat(delayed.data().maxDurationMillis()).isEqualTo(70L);
        assertThat(delayed.data().limitation()).contains("delivered after");
        var recovered = tracker.observeExplicitGc(delayed.cursor(), 0L, 500L);
        assertThat(recovered.data().count()).isZero();
        assertThat(recovered.data().limitation()).isNull();
    }

    @Test
    void explicitGcRetentionLossKeepsKnownFindingsAndCannotBecomeACompleteCleanPass() {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        for (long id = 1; id <= 140; id++) {
            tracker.recordGcNotification(
                    "G1 Old Generation", id, "end of major GC", "System.gc()", id * 1_000L, id == 1 ? 900L : 50L);
        }
        var first = tracker.observeExplicitGc(null, 0L, 140_000L);
        MemoryEvaluation known = new ExternalExplicitGcRule()
                .evaluateWithEvidence(gcContext(140_000L, 1_500L, 50L).withExplicitGc(first.data()));
        assertThat(first.data().count()).isEqualTo(128L);
        assertThat(known.result().status()).isEqualTo("VIOLATION");
        assertThat(known.usable()).isTrue();
        assertThat(known.requiredUnknown()).isTrue();
        assertThat(known.result().sampleViolations().get(0)).contains("history is incomplete");
        assertThat(MemoryScanner.evidence(List.of(known)).coverageComplete()).isFalse();
        assertThat(MemoryScanner.evidence(List.of(known)).limitations())
                .anyMatch(note -> note.startsWith("MEM-GC-009:"));
        assertThat(tracker.snapshot().explicitGc().count()).isEqualTo(140L);
        assertThat(tracker.snapshot().explicitGc().maxDurationMillis()).isEqualTo(900L);

        var next = tracker.observeExplicitGc(first.cursor(), 0L, 141_000L);
        assertThat(next.data().count()).isZero();
        assertThat(next.data().limitation()).isNull();
        tracker.recordGcNotification("PS MarkSweep", 1L, "end of major GC", "System.gc()", 142_000L, 900L);
        // Later-completing notifications can evict every retained event from the current interval.
        for (long id = 141; id <= 268; id++) {
            tracker.recordGcNotification("G1 Old Generation", id, "end of major GC", "System.gc()", 200_000L + id, 50L);
        }
        var lost = tracker.observeExplicitGc(next.cursor(), 0L, 142_000L);
        MemoryEvaluation unknown = new ExternalExplicitGcRule()
                .evaluateWithEvidence(gcContext(142_000L, 1_500L, 50L).withExplicitGc(lost.data()));
        assertThat(lost.data().count()).isZero();
        assertThat(unknown.result().status()).isEqualTo("SKIPPED");
        assertThat(unknown.usable()).isFalse();
        assertThat(unknown.requiredUnknown()).isTrue();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void evictedLateTimedGcRetainsHistoricalUncertaintyAndKnownCurrentFindings(boolean knownCurrentEvent) {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        var baseline = tracker.observeExplicitGc(null, 0L, 1_000L);
        tracker.recordGcNotification("PS MarkSweep", 1L, "end of major GC", "System.gc()", 900L, 900L);
        if (knownCurrentEvent) {
            tracker.recordGcNotification("MarkSweepCompact", 1L, "end of major GC", "System.gc()", 1_500L, 100L);
        }
        int futureNotifications = knownCurrentEvent ? 127 : 128;
        for (long id = 1; id <= futureNotifications; id++) {
            tracker.recordGcNotification("G1 Old Generation", id, "end of major GC", "System.gc()", 3_000L, 50L);
        }
        var observed = tracker.observeExplicitGc(baseline.cursor(), 0L, 2_000L);
        MemoryEvaluation evaluation = new ExternalExplicitGcRule()
                .evaluateWithEvidence(gcContext(2_000L, 1_500L, 50L).withExplicitGc(observed.data()));
        assertThat(observed.data().count()).isEqualTo(knownCurrentEvent ? 1L : 0L);
        assertThat(observed.data().limitation()).contains("delivered after");
        assertThat(evaluation.requiredUnknown()).isTrue();
        assertThat(evaluation.usable()).isEqualTo(knownCurrentEvent);
        assertThat(evaluation.result().status()).isEqualTo(knownCurrentEvent ? "VIOLATION" : "SKIPPED");
        if (knownCurrentEvent) {
            assertThat(evaluation.result().severity()).isEqualTo("LOW");
            assertThat(observed.data().maxDurationMillis()).isEqualTo(100L);
        }
        assertThat(tracker.snapshot().explicitGc().count()).isEqualTo(129L);
        assertThat(tracker.snapshot().explicitGc().maxDurationMillis()).isEqualTo(900L);
        var recovered = tracker.observeExplicitGc(observed.cursor(), 0L, 2_100L);
        assertThat(recovered.data().count()).isZero();
        assertThat(recovered.data().limitation()).isNull();
    }

    @Test
    void explicitGcResetWithUnknownClockCannotClaimAComparableNewEpochWindow() {
        var resetClock = new java.util.concurrent.atomic.AtomicLong(0L);
        BootUiDiagnosticGcTracker tracker =
                new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable, true, resetClock::get);
        var first = tracker.observeExplicitGc(null, 0L, 1_000L);
        resetClock.set(-1L);
        tracker.reset();
        var reset = tracker.observeExplicitGc(first.cursor(), tracker.snapshot().epoch(), 1_000L, true);
        assertThat(reset.data().limitation()).contains("incomparable");
        tracker.recordGcNotification("G1 Old Generation", 1L, "end of major GC", "System.gc()", 1_100L, 900L);
        var baseline =
                tracker.observeExplicitGc(reset.cursor(), tracker.snapshot().epoch(), 1_400L);
        assertThat(baseline.data().count()).isZero();
        assertThat(baseline.data().limitation()).contains("incomparable");
        tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 1_600L, 100L);
        var comparable =
                tracker.observeExplicitGc(baseline.cursor(), tracker.snapshot().epoch(), 2_000L);
        assertThat(comparable.data().count()).isEqualTo(1L);
        assertThat(comparable.data().maxDurationMillis()).isEqualTo(100L);
        assertThat(comparable.data().limitation()).isNull();
    }

    @Test
    void explicitGcBoundaryBeforeListenerInitializationCannotBecomeAHealthyEmptyWindow() {
        BootUiDiagnosticGcTracker tracker =
                new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable, true, () -> 1_000L);
        var first = tracker.observeExplicitGc(null, 0L, 0L);
        var second = tracker.observeExplicitGc(first.cursor(), 0L, 0L);
        assertThat(first.data().limitation()).contains("incomparable");
        assertThat(second.data().limitation()).contains("incomparable");
        var baseline = tracker.observeExplicitGc(second.cursor(), 0L, 2_000L);
        assertThat(baseline.data().count()).isZero();
        assertThat(baseline.data().limitation()).contains("incomparable");
        var comparable = tracker.observeExplicitGc(baseline.cursor(), 0L, 3_000L);
        assertThat(comparable.data().limitation()).isNull();
    }

    @Test
    void explicitGcTrackerEpochAndUntimedNotificationsRequireTruthfulNewEvidence() {
        var uptime = new java.util.concurrent.atomic.AtomicLong(100L);
        BootUiDiagnosticGcTracker tracker =
                new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable, true, uptime::get);
        tracker.recordGcNotification("G1 Old Generation", 1L, "end of major GC", "System.gc()", 200L, 900L);
        var first = tracker.observeExplicitGc(null, 0L, 300L);
        uptime.set(400L);
        tracker.reset();
        tracker.recordGcNotification("G1 Old Generation", 1L, "end of major GC", "System.gc()", 450L, 900L);
        var reset = tracker.observeExplicitGc(first.cursor(), tracker.snapshot().epoch(), 500L);
        assertThat(reset.data().count()).isZero();
        assertThat(reset.data().limitation()).contains("incomparable");
        tracker.recordGcNotification("G1 Old Generation", 2L, "end of major GC", "System.gc()", 600L, 100L);
        var newWindow =
                tracker.observeExplicitGc(reset.cursor(), tracker.snapshot().epoch(), 700L);
        assertThat(newWindow.data().count()).isEqualTo(1L);
        assertThat(newWindow.data().maxDurationMillis()).isEqualTo(100L);
        assertThat(newWindow.data().limitation()).isNull();

        tracker.recordGcNotification("PS MarkSweep", 1L, "end of major GC", "System.gc()", -1L, 900L);
        var untimed =
                tracker.observeExplicitGc(newWindow.cursor(), tracker.snapshot().epoch(), 800L);
        assertThat(untimed.data().count()).isZero();
        assertThat(untimed.data().limitation()).contains("untimed");
        var afterUntimed =
                tracker.observeExplicitGc(untimed.cursor(), tracker.snapshot().epoch(), 900L);
        assertThat(afterUntimed.data().count()).isZero();
        assertThat(afterUntimed.data().limitation()).isNull();
    }

    @Test
    void diagnosticAccountingRejectsAnActiveWindowUntilItsCounterDeltaIsRecorded() {
        var sample = new java.util.concurrent.atomic.AtomicReference<>(
                new GcSample(1_000L, 0L, 0L, Map.of("G1 Old Generation", 0L)));
        var event = new java.util.concurrent.atomic.AtomicReference<>(GcEvent.unavailable());
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(sample::get, event::get);
        GcEvent own = new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation");
        var absent = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(absent.time()).isEqualTo(Accounting.NOT_INCLUDED);
        assertThat(absent.count()).isEqualTo(Accounting.NOT_INCLUDED);

        tracker.run(() -> {
            sample.set(new GcSample(2_000L, 2_000L, 1L, Map.of("G1 Old Generation", 1L)));
            event.set(own);
            var pending = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
            assertThat(pending.time()).isEqualTo(Accounting.UNKNOWN);
            assertThat(pending.count()).isEqualTo(Accounting.UNKNOWN);
        });

        var included = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(included.time()).isEqualTo(Accounting.INCLUDED);
        assertThat(included.count()).isEqualTo(Accounting.INCLUDED);
    }

    @Test
    void diagnosticAccountingRejectsEvictedWindowProvenanceEvenWithAFreshSnapshot() {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        GcEvent own = new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation");
        tracker.recordWindow(
                new GcSample(1_000L, 0L, 0L, Map.of("G1 Old Generation", 0L)),
                new GcSample(2_000L, 2_000L, 1L, Map.of("G1 Old Generation", 1L)),
                GcEvent.unavailable(),
                own);
        var included = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(included.time()).isEqualTo(Accounting.INCLUDED);
        assertThat(included.count()).isEqualTo(Accounting.INCLUDED);
        for (int i = 0; i < 129; i++) {
            GcSample idle = new GcSample(3_000L + i, 2_000L, 1L, Map.of("G1 Old Generation", 1L));
            tracker.recordWindow(idle, idle, GcEvent.unavailable(), GcEvent.unavailable());
        }

        var lost = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(lost.time()).isEqualTo(Accounting.UNKNOWN);
        assertThat(lost.count()).isEqualTo(Accounting.UNKNOWN);
        assertThat(tracker.snapshot().gcTimeMillis()).isEqualTo(2_000L);
        assertThat(tracker.snapshot().gcCount()).isEqualTo(1L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(
            strings = {"epoch", "gcTimeMillis", "gcCount", "perCollectorCounts", "latestEvent", "maxEndTimeMillis"})
    void diagnosticAccountingRejectsEachIndependentlyStaleSnapshotComponent(String changedField) {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        GcEvent own = new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation");
        GcEvent earlier = new GcEvent(10L, 6_000L, 0L, "G1 Old Generation");
        if (changedField.equals("latestEvent") || changedField.equals("maxEndTimeMillis")) {
            tracker.recordWindow(
                    new GcSample(5_000L, 0L, 0L), new GcSample(6_000L, 0L, 0L), GcEvent.unavailable(), earlier);
        }
        var stale = tracker.snapshot();
        GcSample before = new GcSample(3_000L, 0L, 0L);
        GcSample after = new GcSample(4_000L, 0L, 0L);
        switch (changedField) {
            case "epoch" -> tracker.reset();
            case "gcTimeMillis" ->
                tracker.recordWindow(
                        before, new GcSample(4_000L, 2_000L, 0L), GcEvent.unavailable(), GcEvent.unavailable());
            case "gcCount" ->
                tracker.recordWindow(
                        before, new GcSample(4_000L, 0L, 1L), GcEvent.unavailable(), GcEvent.unavailable());
            case "perCollectorCounts" ->
                tracker.recordWindow(
                        new GcSample(3_000L, 0L, 0L, Map.of("ZGC Cycles", 0L)),
                        new GcSample(4_000L, 0L, 0L, Map.of("ZGC Cycles", 1L)),
                        GcEvent.unavailable(),
                        GcEvent.unavailable());
            case "latestEvent" ->
                tracker.recordWindow(
                        before, after, GcEvent.unavailable(), new GcEvent(2L, 4_000L, 0L, "G1 Old Generation"));
            case "maxEndTimeMillis" -> {
                tracker.recordWindow(
                        new GcSample(9_000L, 0L, 0L),
                        new GcSample(10_000L, 0L, 0L),
                        GcEvent.unavailable(),
                        new GcEvent(11L, 10_000L, 0L, "G1 Old Generation"));
                tracker.recordWindow(
                        new GcSample(5_000L, 0L, 0L), new GcSample(6_000L, 0L, 0L), GcEvent.unavailable(), earlier);
            }
            default -> throw new IllegalArgumentException(changedField);
        }
        var fresh = tracker.snapshot();
        assertThat(fresh).isNotEqualTo(stale);
        assertThat(fresh)
                .usingRecursiveComparison()
                .ignoringFields(changedField)
                .isEqualTo(stale);
        var current = tracker.diagnosticAccounting(fresh, own, 2_000L);
        assertThat(current.time()).isEqualTo(Accounting.NOT_INCLUDED);
        assertThat(current.count()).isEqualTo(Accounting.NOT_INCLUDED);
        var inconsistent = tracker.diagnosticAccounting(stale, own, 2_000L);
        assertThat(inconsistent.time()).isEqualTo(Accounting.UNKNOWN);
        assertThat(inconsistent.count()).isEqualTo(Accounting.UNKNOWN);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void diagnosticAccountingKeepsInsufficientOrUnknownTimerSeparateFromIncludedCount(boolean unknownWindowTimer) {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        GcEvent own = new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation");
        tracker.recordWindow(
                new GcSample(1_000L, unknownWindowTimer ? -1L : 0L, 0L, Map.of("G1 Old Generation", 0L)),
                new GcSample(2_000L, 1_000L, 1L, Map.of("G1 Old Generation", 1L)),
                GcEvent.unavailable(),
                own);
        var accounting = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(accounting.time()).isEqualTo(Accounting.UNKNOWN);
        assertThat(accounting.count()).isEqualTo(Accounting.INCLUDED);
    }

    @Test
    void diagnosticAccountingUnknownOwnTimeDoesNotEraseKnownCountAbsence() {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        var accounting = tracker.diagnosticAccounting(
                tracker.snapshot(), new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation"), -1L);
        assertThat(accounting.time()).isEqualTo(Accounting.UNKNOWN);
        assertThat(accounting.count()).isEqualTo(Accounting.NOT_INCLUDED);
    }

    @Test
    void diagnosticAccountingKnownTimeDoesNotEraseUnknownWindowCount() {
        BootUiDiagnosticGcTracker tracker = new BootUiDiagnosticGcTracker(() -> null, GcEvent::unavailable);
        GcEvent own = new GcEvent(1L, 2_000L, 2_000L, "G1 Old Generation");
        tracker.recordWindow(
                new GcSample(1_000L, 0L, -1L, Map.of("G1 Old Generation", 0L)),
                new GcSample(2_000L, 2_000L, -1L, Map.of("G1 Old Generation", 1L)),
                GcEvent.unavailable(),
                own);
        var accounting = tracker.diagnosticAccounting(tracker.snapshot(), own, 2_000L);
        assertThat(accounting.time()).isEqualTo(Accounting.INCLUDED);
        assertThat(accounting.count()).isEqualTo(Accounting.UNKNOWN);
    }

    @Test
    void combinedDynamicClassLoadersReportUncappedLoaderClassCountAndCacheHeavyCgroupHighFiresMedium() {
        List<HeapClassHistogramEntryDto> manySmallLoaders = java.util.stream.IntStream.rangeClosed(1, 15)
                .mapToObj(i -> new HeapClassHistogramEntryDto(i, "com.example.Plugin" + i + "ClassLoader", 4, 400))
                .toList();
        HeapContentData heap = new HeapContentData(true, manySmallLoaders, 60, 6_000);
        MemoryRuleResultDto loaderResult = find(
                scan(context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                        ThreadData.empty(),
                        heap,
                        healthyRuntime())),
                "MEM-CONTENT-005");
        assertThat(loaderResult).isNotNull();
        assertThat(loaderResult.sampleViolations().get(0)).contains("across 15 loader classes");

        // Cache-heavy container where current >= 90% of memory.high while workingSet < 90% still flags MEDIUM
        MemoryData cacheHeavy = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                730 * MB,
                500 * MB,
                List.of(),
                768 * MB,
                new MemoryContext.CgroupMemoryEvents(0, 0, 0, 0));
        MemoryRuleResultDto cacheHeavyResult = find(
                scan(context(cacheHeavy, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime())),
                "MEM-FOOTPRINT-005");
        assertThat(cacheHeavyResult).isNotNull();
        assertThat(cacheHeavyResult.severity()).isEqualTo("MEDIUM");
        assertThat(cacheHeavyResult.sampleViolations().get(0)).contains("excluding inactive file cache");
    }

    @Test
    void codeCacheWarmupUptimeFormattingAndCgroupPartialEventsAndLeafFallbackAreHandledAccurately() {
        assertThat(MemoryFormat.uptime(450)).isEqualTo("450 ms");
        assertThat(MemoryFormat.uptime(45_000)).isEqualTo("45s");
        assertThat(MemoryFormat.uptime(300_000)).isEqualTo("5m");
        assertThat(MemoryFormat.uptime(3_905_000)).isEqualTo("1h 5m 5s");
        assertThat(MemoryFormat.uptime(90_000_000)).isEqualTo("1d 1h");

        MemoryPoolSnapshot fullCache = new MemoryPoolSnapshot("CodeCache", 95 * MB, 100 * MB, 100 * MB);
        MemoryData codeCacheMem = memory(256 * MB, 2 * GB, List.of(fullCache), null, List.of());
        MemoryContext earlyWarmup = context(
                codeCacheMem,
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                new RuntimeData(45_000, 500, 5, 0, -1, MB, 4, -1, -1, null));
        assertThat(new CodeCacheSaturationRule().evaluate(earlyWarmup).sampleViolations())
                .singleElement()
                .asString()
                .contains("JVM uptime 45s");

        // Partial memory.events with all present keys zero skips instead of falsely passing
        MemoryData partialEventsNoBreach = new MemoryData(
                256 * MB,
                512 * MB,
                512 * MB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of("-Xmx512m"),
                List.of("G1 Young Generation"),
                1 * GB,
                400 * MB,
                380 * MB,
                List.of(),
                null,
                new MemoryContext.CgroupMemoryEvents(0L, 0L, null, null));
        MemoryEvaluation partialSkip = new ContainerCgroupThrottlingAndOomRule()
                .evaluateWithEvidence(context(
                        partialEventsNoBreach, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime()));
        assertThat(partialSkip.result().status()).isEqualTo("SKIPPED");
        assertThat(partialSkip.usable()).isFalse();
        assertThat(partialSkip.requiredUnknown()).isTrue();
        assertThat(partialSkip.result().sampleViolations().get(0)).contains("oom, oom_kill");

        // Ancestor limit with leaf-only fallback: below threshold skips; above threshold qualifies scope;
        // and MEM-FOOTPRINT-001 does not downgrade to LOW on leaf-only working-set readings.
        MemoryData leafBelowLimit = memoryWithWorkingSet(256 * MB, 512 * MB, 1 * GB, 500 * MB, 400 * MB)
                .withContainerLeafUsageFallback(true, false);
        MemoryEvaluation footprint003Skip = new ContainerMemoryPressureRule()
                .evaluateWithEvidence(
                        context(leafBelowLimit, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime()));
        assertThat(footprint003Skip.result().status()).isEqualTo("SKIPPED");
        assertThat(footprint003Skip.requiredUnknown()).isTrue();

        MemoryData leafAboveLimit = memoryWithWorkingSet(256 * MB, 512 * MB, 1 * GB, 960 * MB, 940 * MB)
                .withContainerLeafUsageFallback(true, false);
        MemoryEvaluation footprint003Breach = new ContainerMemoryPressureRule()
                .evaluateWithEvidence(
                        context(leafAboveLimit, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime()));
        assertThat(footprint003Breach.result().status()).isEqualTo("VIOLATION");
        assertThat(footprint003Breach.usable()).isTrue();
        assertThat(footprint003Breach.requiredUnknown()).isTrue();
        assertThat(footprint003Breach.result().sampleViolations().get(0)).contains("shared ancestor memory.max");

        MemoryData footprint001LeafFallback = new MemoryData(
                        256 * MB,
                        512 * MB,
                        512 * MB,
                        100 * MB,
                        120 * MB,
                        -1,
                        List.of(),
                        0,
                        0,
                        0,
                        -1,
                        List.of("-Xmx512m"),
                        List.of("G1 Young Generation"),
                        1 * GB,
                        500 * MB,
                        400 * MB,
                        List.of())
                .withContainerLeafUsageFallback(true, false);
        assertThat(new CommittedFootprintNearContainerLimitRule()
                        .evaluate(context(
                                footprint001LeafFallback, threads(300), PostGcHeapData.unavailable(), healthyRuntime()))
                        .severity())
                .isEqualTo("MEDIUM");
    }

    // --- MEM-GC-010: ignored or obsolete JVM flags across JDK 21-27 -------------------------

    @Test
    void memGc010EvaluatesObsoleteAndIgnoredFlagsDeterministicallyAcrossJdkVersionsWithoutLeakingValues() {
        List<String> allLegacyFlags = List.of(
                "-XX:+ZGenerational",
                "-XX:MaxRAM=4g",
                "-XX:MaxRAMFraction=2",
                "-XX:MinRAMFraction=2",
                "-XX:InitialRAMFraction=64",
                "-Djdk.tracePinnedThreads=full");

        // JDK 21: all of these flags are active and honored
        MemoryContext jdk21 = context(
                        memory(256 * MB, 2 * GB, List.of(), null, allLegacyFlags),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(21);
        assertThat(new IgnoredOrObsoleteJvmFlagsRule().evaluate(jdk21).status()).isEqualTo("PASS");

        // JDK 23: -XX:+ZGenerational is a deprecated/redundant no-op that breaks JDK 26+, while -XX:-ZGenerational is
        // still active (covered by MEM-GC-008)
        MemoryRuleResultDto jdk23PlusZGen =
                new IgnoredOrObsoleteJvmFlagsRule().evaluate(jdk21.withJavaFeatureVersion(23));
        assertThat(jdk23PlusZGen.status()).isEqualTo("VIOLATION");
        assertThat(jdk23PlusZGen.severity()).isEqualTo("LOW");
        assertThat(jdk23PlusZGen.sampleViolations())
                .singleElement()
                .asString()
                .contains("-XX:+ZGenerational")
                .contains("JDK 26+");

        MemoryContext jdk23MinusZGen = context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of("-XX:-ZGenerational")),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(23);
        assertThat(new IgnoredOrObsoleteJvmFlagsRule().evaluate(jdk23MinusZGen).status())
                .isEqualTo("PASS");

        // JDK 24 & 25: -XX:-ZGenerational silently runs Generational ZGC anyway; RAMFraction & tracePinnedThreads are
        // ignored; -XX:MaxRAM is still active until JDK 26
        for (int jdk : List.of(24, 25)) {
            MemoryContext minusZGen = context(
                            memory(
                                    256 * MB,
                                    2 * GB,
                                    List.of(),
                                    null,
                                    List.of(
                                            "-XX:-ZGenerational",
                                            "-XX:MaxRAM=4g",
                                            "-XX:MaxRAMFraction=2",
                                            "-XX:MinRAMFraction=2",
                                            "-XX:InitialRAMFraction=64",
                                            "-Djdk.tracePinnedThreads")),
                            ThreadData.empty(),
                            PostGcHeapData.unavailable(),
                            healthyRuntime())
                    .withJavaFeatureVersion(jdk);
            MemoryRuleResultDto result = new IgnoredOrObsoleteJvmFlagsRule().evaluate(minusZGen);
            assertThat(result.status()).as("JDK %d", jdk).isEqualTo("VIOLATION");
            assertThat(result.severity()).isEqualTo("LOW");
            assertThat(result.violationCount()).isEqualTo(5);
            assertThat(result.sampleViolations())
                    .anyMatch(d -> d.contains("-XX:-ZGenerational") && d.contains("Generational ZGC anyway"))
                    .anyMatch(d -> d.contains("-XX:MaxRAMFraction"))
                    .anyMatch(d -> d.contains("-XX:MinRAMFraction"))
                    .anyMatch(d -> d.contains("-XX:InitialRAMFraction"))
                    .anyMatch(d -> d.contains("-Djdk.tracePinnedThreads") && d.contains("jdk.VirtualThreadPinned"))
                    .noneMatch(d -> d.contains("-XX:MaxRAM "));
        }

        // JDK 26: -XX:MaxRAM is deprecated
        MemoryContext jdk26MaxRam = context(
                        memory(256 * MB, 2 * GB, List.of(), null, List.of("-XX:MaxRAM=4g")),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(26);
        assertThat(new IgnoredOrObsoleteJvmFlagsRule().evaluate(jdk26MaxRam).sampleViolations())
                .singleElement()
                .asString()
                .contains("-XX:MaxRAM is deprecated on JDK 26 and removed in JDK 27");

        // JDK 27: -XX:MaxRAM is removed & ignored; secret-like raw values and lookalike property prefixes never leak
        MemoryContext jdk27Secrets = context(
                        memory(
                                256 * MB,
                                2 * GB,
                                List.of(),
                                null,
                                List.of(
                                        "-XX:MaxRAM=secret-ram-token",
                                        "-XX:MaxRAMFraction=secret-fraction-token",
                                        "-Djdk.tracePinnedThreads=eyJhbGciOiJIUzI1NiJ9.secret.payload",
                                        "-Djdk.tracePinnedThreadsCustom=keep-quiet")),
                        ThreadData.empty(),
                        PostGcHeapData.unavailable(),
                        healthyRuntime())
                .withJavaFeatureVersion(27);
        MemoryScanner scanner = new MemoryScanner(() -> jdk27Secrets, CLOCK);
        MemoryReport report = scanner.scan();
        AdvisorRuleRefusals.assertKnownAndUnknownRulesAreToldApart(
                AdvisorScanState.ruleIds(
                        MemoryRuleRegistry.activeRules(),
                        rule -> rule.definition().id()),
                report.results().stream().map(MemoryRuleResultDto::id).toList(),
                report.violationDetails().scanId(),
                (asked, scanId) -> scanner.ruleViolations(asked, scanId, 0, 10));
        var pagedViolations =
                scanner.ruleViolations("MEM-GC-010", report.violationDetails().scanId(), 0, 10);
        assertThat(pagedViolations.violations())
                .hasSize(3)
                .noneMatch(d -> d.contains("secret-ram-token")
                        || d.contains("secret-fraction-token")
                        || d.contains("eyJhbGciOiJIUzI1NiJ9"));
        MemoryRuleResultDto jdk27Result = find(report, "MEM-GC-010");
        assertThat(jdk27Result).isNotNull();
        assertThat(jdk27Result.violationCount()).isEqualTo(3);
        assertThat(jdk27Result.sampleViolations())
                .anyMatch(d -> d.contains("-XX:MaxRAM was removed in JDK 27"))
                .anyMatch(d -> d.contains("-XX:MaxRAMFraction"))
                .anyMatch(d -> d.contains("-Djdk.tracePinnedThreads"))
                .noneMatch(d -> d.contains("secret-ram-token")
                        || d.contains("secret-fraction-token")
                        || d.contains("eyJhbGciOiJIUzI1NiJ9")
                        || d.contains("tracePinnedThreadsCustom"));

        // Unknown Java feature version (e.g. MemoryData.empty()) skips as unknown evidence
        MemoryEvaluation unknownJdk = new IgnoredOrObsoleteJvmFlagsRule()
                .evaluateWithEvidence(context(
                        MemoryData.empty(), ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime()));
        assertThat(unknownJdk.result().status()).isEqualTo("SKIPPED");
        assertThat(unknownJdk.usable()).isFalse();
        assertThat(unknownJdk.requiredUnknown()).isTrue();
    }

    // --- helpers -----------------------------------------------------------------------------

    private MemoryReport scan(MemoryContext context) {
        return new MemoryScanner(() -> context, CLOCK).scan();
    }

    private static MemoryRuleResultDto find(MemoryReport report, String id) {
        return report.results().stream()
                .filter(result -> result.id().equals(id))
                .findFirst()
                .orElse(null);
    }

    private static Supplier<MemoryContext> sequence(MemoryContext... contexts) {
        AtomicInteger index = new AtomicInteger();
        return () -> contexts[Math.min(index.getAndIncrement(), contexts.length - 1)];
    }

    private static MemoryContext context(
            MemoryData memory, ThreadData threads, PostGcHeapData postGc, RuntimeData runtime) {
        return context(memory, threads, HeapContentData.unavailable(), postGc, runtime);
    }

    private static MemoryContext context(
            MemoryData memory, ThreadData threads, HeapContentData heap, RuntimeData runtime) {
        return context(memory, threads, heap, PostGcHeapData.unavailable(), runtime);
    }

    private static MemoryContext context(
            MemoryData memory, ThreadData threads, HeapContentData heap, PostGcHeapData postGc, RuntimeData runtime) {
        return new MemoryContext(
                memory, threads, heap, postGc, ClassLoadingData.empty(), runtime, null, GcTrend.unavailable());
    }

    private static MemoryContext histogramContext(long totalBytes, HeapClassHistogramEntryDto... entries) {
        return context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of("-Xms2g", "-Xmx2g")),
                ThreadData.empty(),
                new HeapContentData(true, List.of(entries), 10_000_000, totalBytes),
                healthyRuntime());
    }

    private static MemoryContext gcContext(long uptimeMillis, long gcTimeMillis, long gcCount) {
        return context(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                PostGcHeapData.unavailable(),
                new RuntimeData(uptimeMillis, gcTimeMillis, gcCount, 0, -1, MB, 4, -1, -1, null));
    }

    private static MemoryContext gcContextWithCollectors(
            long uptimeMillis, long gcTimeMillis, Map<String, Long> collectorCounts) {
        long gcCount =
                collectorCounts.values().stream().mapToLong(Long::longValue).sum();
        GcSample sample = new GcSample(uptimeMillis, gcTimeMillis, gcCount, collectorCounts);
        return new MemoryContext(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                HeapContentData.unavailable(),
                PostGcHeapData.unavailable(),
                ClassLoadingData.empty(),
                new RuntimeData(uptimeMillis, gcTimeMillis, gcCount, 0, -1, MB, 4, -1, -1, null),
                sample,
                sample,
                null,
                null,
                GcTrend.unavailable());
    }

    private static MemoryContext gcEventContext(GcEvent latestGcEvent, GcEvent postHistogramGcEvent) {
        GcSample sample = new GcSample(300_000, 1_500, 50);
        return new MemoryContext(
                memory(256 * MB, 2 * GB, List.of(), null, List.of()),
                ThreadData.empty(),
                HeapContentData.unavailable(),
                PostGcHeapData.unavailable(),
                ClassLoadingData.empty(),
                healthyRuntime(),
                sample,
                sample,
                latestGcEvent,
                postHistogramGcEvent,
                GcTrend.unavailable());
    }

    private static RuntimeData healthyRuntime() {
        return new RuntimeData(300_000, 1_500, 50, 0, -1, MB, 4, -1, -1, null);
    }

    private static RuntimeData runtimeWithCompressedOops(Boolean useCompressedOops) {
        return new RuntimeData(300_000, 1_500, 50, 0, -1, MB, 4, -1, -1, useCompressedOops);
    }

    private static RuntimeData runtimeWithOptions(
            Boolean useCompressedOops, long maxHeapSizeOption, long objectAlignment, Boolean zGenerational) {
        return new RuntimeData(
                300_000,
                1_500,
                50,
                0,
                -1,
                MB,
                4,
                -1,
                -1,
                useCompressedOops,
                -1,
                -1,
                null,
                -1,
                maxHeapSizeOption,
                objectAlignment,
                zGenerational);
    }

    private static MemoryContext directBufferContext(long capacity, List<String> inputArguments) {
        MemoryData memory = new MemoryData(
                256 * MB,
                256 * MB,
                2 * GB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                capacity,
                capacity,
                20,
                100 * MB,
                inputArguments,
                List.of("G1 Young Generation"),
                null,
                null);
        return context(memory, ThreadData.empty(), PostGcHeapData.unavailable(), healthyRuntime());
    }

    private static RuntimeData runtimeWithCpus(int cpus) {
        return new RuntimeData(300_000, 1_500, 50, 0, -1, MB, cpus, -1, -1, null);
    }

    private static RuntimeData runtimeWithLastGcPause(long millis, String collectorName) {
        return new RuntimeData(300_000, 1_500, 50, 0, -1, MB, 4, -1, -1, null, -1, millis, collectorName);
    }

    private static MemoryData healthyMemoryForSwap() {
        return memory(256 * MB, 2 * GB, List.of(), null, List.of());
    }

    private static MemoryContext classLoadingContext(int loadedClasses, long totalLoadedClasses, long unloadedClasses) {
        return new MemoryContext(
                healthyMemoryForSwap(),
                ThreadData.empty(),
                HeapContentData.unavailable(),
                PostGcHeapData.unavailable(),
                new ClassLoadingData(loadedClasses, totalLoadedClasses, unloadedClasses),
                healthyRuntime(),
                null,
                GcTrend.unavailable());
    }

    private static MemoryContext retiredSignalsContext(
            long directPoolUsed, long postGcOldGenUsedBytes, ThreadData threads, long unloadedClasses) {
        MemoryData memory = new MemoryData(
                256 * MB,
                256 * MB,
                2 * GB,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                10 * MB,
                10 * MB,
                10,
                1 * GB,
                List.of(),
                List.of("G1 Young Generation"),
                null,
                null,
                List.of(new MemoryContext.BufferPoolSnapshot("direct", directPoolUsed, directPoolUsed, 10)));
        return new MemoryContext(
                memory,
                threads,
                HeapContentData.unavailable(),
                new PostGcHeapData(true, postGcOldGenUsedBytes, true, postGcOldGenUsedBytes),
                new ClassLoadingData(9_000, 70_000, unloadedClasses),
                healthyRuntime(),
                null,
                GcTrend.unavailable());
    }

    private static ThreadData threads(int total) {
        return new ThreadData(
                total,
                total,
                0,
                false,
                false,
                List.of(),
                List.of(new ThreadStateCountDto("RUNNABLE", total)),
                List.of());
    }

    private static MemoryData memory(
            long heapUsed, long heapMax, List<MemoryPoolSnapshot> pools, Long containerLimit, List<String> args) {
        return memory(heapUsed, heapMax, pools, containerLimit, args, List.of("G1 Young Generation"));
    }

    private static MemoryData memory(
            long heapUsed,
            long heapMax,
            List<MemoryPoolSnapshot> pools,
            Long containerLimit,
            List<String> args,
            List<String> gcNames) {
        return new MemoryData(
                heapUsed,
                heapUsed,
                heapMax,
                64 * MB,
                80 * MB,
                256 * MB,
                pools,
                0,
                0,
                0,
                -1,
                args,
                gcNames,
                containerLimit,
                null);
    }

    private static MemoryData memoryWithCurrent(
            long heapUsed, long heapMax, Long containerLimit, Long containerCurrent) {
        return memoryWithWorkingSet(heapUsed, heapMax, containerLimit, containerCurrent, null);
    }

    private static MemoryData memoryWithWorkingSet(
            long heapUsed, long heapMax, Long containerLimit, Long containerCurrent, Long containerWorkingSet) {
        return new MemoryData(
                heapUsed,
                heapUsed,
                heapMax,
                64 * MB,
                80 * MB,
                256 * MB,
                List.of(),
                0,
                0,
                0,
                -1,
                List.of(),
                List.of("G1 Young Generation"),
                containerLimit,
                containerCurrent,
                containerWorkingSet,
                List.of());
    }
}
