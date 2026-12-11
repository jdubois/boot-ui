package io.github.jdubois.bootui.engine.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.GcCandidateDto;
import io.github.jdubois.bootui.core.dto.JvmDevelopmentAdviceDto;
import io.github.jdubois.bootui.core.dto.JvmMemoryPlanningNotesDto;
import io.github.jdubois.bootui.core.dto.JvmTuningAdvisorReport;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import io.github.jdubois.bootui.engine.resources.JfrProfiler;
import io.github.jdubois.bootui.engine.threads.ThreadDumpService;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.lang.management.ThreadMXBean;
import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JvmGcAdvisorTests {

    private static final long MB = 1024L * 1024L;

    @ParameterizedTest
    @CsvSource({
        "17, ZGC (non-generational), -XX:+UseZGC, false",
        "21, Generational ZGC, -XX:+UseZGC|-XX:+ZGenerational, false",
        "22, Generational ZGC, -XX:+UseZGC|-XX:+ZGenerational, false",
        "23, Generational ZGC, -XX:+UseZGC, false",
        "24, Generational ZGC, -XX:+UseZGC, true",
        "25, Generational ZGC, -XX:+UseZGC, true"
    })
    void gatesZgcFlagsAcrossJavaVersionsAndFlagsObsoleteZGenerationalOnJava24Plus(
            int targetJdk, String expectedName, String expectedFlagsPipe, boolean expectsObsoleteWarning) {
        JvmGcAdvisor advisor = new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.SUPPORTED);
        JvmGcAdvisor.LiveRuntimeFacts live = new JvmGcAdvisor.LiveRuntimeFacts(
                21, "Eclipse Adoptium", "OpenJDK 64-Bit Server VM", null, 4, List.of("-XX:+ZGenerational"));
        JvmGcAdvisor.AdvisorInputs inputs =
                new JvmGcAdvisor.AdvisorInputs(targetJdk, "temurin", 4, 2048L, "LATENCY", 20L);

        List<GcCandidateDto> candidates =
                advisor.evaluateCandidates(live, inputs, feasiblePlanning(1200 * MB), pauseStressedG1Workload());

        GcCandidateDto zgc = byId(candidates, "zgc");
        assertThat(zgc.name()).isEqualTo(expectedName);
        assertThat(zgc.status()).isEqualTo("RECOMMENDED");
        assertThat(zgc.jvmFlags()).containsExactly(expectedFlagsPipe.split("\\|"));
        if (expectsObsoleteWarning) {
            assertThat(zgc.compatibilityNotes())
                    .anyMatch(note -> note.contains("JEP 490") && note.contains("obsolete"));
        } else {
            assertThat(zgc.compatibilityNotes())
                    .noneMatch(note -> note.contains("Active JVM arguments include -XX:+ZGenerational"));
        }
    }

    @ParameterizedTest
    @CsvSource({
        "17, temurin, Shenandoah GC, RECOMMENDED, -XX:+UseShenandoahGC",
        "23, redhat, Shenandoah GC, RECOMMENDED, -XX:+UseShenandoahGC",
        "24, temurin, Generational Shenandoah GC, CONDITIONAL, -XX:+UnlockExperimentalVMOptions|-XX:+UseShenandoahGC|-XX:ShenandoahGCMode=generational",
        "25, corretto, Generational Shenandoah GC, RECOMMENDED, -XX:+UseShenandoahGC|-XX:ShenandoahGCMode=generational",
        "25, oracle, Generational Shenandoah GC, UNSUPPORTED, ''",
        "25, custom-vendor, Generational Shenandoah GC, CONDITIONAL, -XX:+UseShenandoahGC|-XX:ShenandoahGCMode=generational"
    })
    void gatesShenandoahAcrossVendorsAndJavaVersions(
            int targetJdk, String vendor, String expectedName, String expectedStatus, String expectedFlagsPipe) {
        JvmGcAdvisor advisor = new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.UNSUPPORTED);
        JvmGcAdvisor.LiveRuntimeFacts live = new JvmGcAdvisor.LiveRuntimeFacts(
                21, "Oracle Corporation", "Java HotSpot(TM) 64-Bit Server VM", null, 4, List.of());
        JvmGcAdvisor.AdvisorInputs inputs = new JvmGcAdvisor.AdvisorInputs(targetJdk, vendor, 4, 2048L, "LATENCY", 25L);

        List<GcCandidateDto> candidates =
                advisor.evaluateCandidates(live, inputs, feasiblePlanning(1200 * MB), pauseStressedG1Workload());

        GcCandidateDto shenandoah = byId(candidates, "shenandoah");
        assertThat(shenandoah.name()).isEqualTo(expectedName);
        assertThat(shenandoah.status()).isEqualTo(expectedStatus);
        if (expectedFlagsPipe.isEmpty()) {
            assertThat(shenandoah.jvmFlags()).isEmpty();
        } else {
            assertThat(shenandoah.jvmFlags()).containsExactly(expectedFlagsPipe.split("\\|"));
        }
    }

    @Test
    void probesLiveJvmWhenTargetVendorIsUnspecifiedToDistinguishOracleJdkFromOpenJdk() {
        JvmGcAdvisor unsupportedProbe = new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.UNSUPPORTED);
        JvmGcAdvisor supportedProbe = new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.SUPPORTED);
        JvmGcAdvisor.LiveRuntimeFacts oracleOpenJdk = new JvmGcAdvisor.LiveRuntimeFacts(
                25, "Oracle Corporation", "OpenJDK 64-Bit Server VM", null, 4, List.of());
        JvmGcAdvisor.AdvisorInputs unstatedVendor =
                new JvmGcAdvisor.AdvisorInputs(null, null, 4, 2048L, "LATENCY", 25L);

        GcCandidateDto absent = byId(
                unsupportedProbe.evaluateCandidates(
                        oracleOpenJdk, unstatedVendor, feasiblePlanning(1200 * MB), pauseStressedG1Workload()),
                "shenandoah");
        assertThat(absent.status()).isEqualTo("UNSUPPORTED");
        assertThat(absent.jvmFlags()).isEmpty();

        GcCandidateDto present = byId(
                supportedProbe.evaluateCandidates(
                        oracleOpenJdk, unstatedVendor, feasiblePlanning(1200 * MB), pauseStressedG1Workload()),
                "shenandoah");
        assertThat(present.status()).isEqualTo("RECOMMENDED");
        assertThat(present.jvmFlags()).containsExactly("-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational");
    }

    @Test
    void handlesOpenJ9NativeImageWeakEvidenceAndCpuConstrainedContainersHonestly() {
        JvmGcAdvisor advisor = new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.SUPPORTED);

        // 1. OpenJ9 / Semeru emits no HotSpot -XX:+Use*GC flags.
        JvmGcAdvisor.LiveRuntimeFacts openJ9 =
                new JvmGcAdvisor.LiveRuntimeFacts(21, "IBM Corporation", "Eclipse OpenJ9 VM", null, 4, List.of());
        List<GcCandidateDto> openJ9Candidates = advisor.evaluateCandidates(
                openJ9, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(1024 * MB), healthyG1Workload());
        assertThat(openJ9Candidates).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("openj9");
            assertThat(c.status()).isEqualTo("CONDITIONAL");
            assertThat(c.jvmFlags()).isEmpty();
        });

        // 2. GraalVM Native Image emits no HotSpot -XX:+Use*GC flags.
        JvmGcAdvisor.LiveRuntimeFacts nativeImg =
                new JvmGcAdvisor.LiveRuntimeFacts(21, "GraalVM Community", "Substrate VM", "runtime", 2, List.of());
        List<GcCandidateDto> nativeCandidates = advisor.evaluateCandidates(
                nativeImg, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(256 * MB), healthyG1Workload());
        assertThat(nativeCandidates).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("native-image");
            assertThat(c.status()).isEqualTo("UNSUPPORTED");
            assertThat(c.jvmFlags()).isEmpty();
        });

        // 3. Healthy workload keeps current collector as BASELINE without promoting alternatives to RECOMMENDED.
        JvmGcAdvisor.LiveRuntimeFacts temurin = new JvmGcAdvisor.LiveRuntimeFacts(
                21, "Eclipse Adoptium", "OpenJDK 64-Bit Server VM", null, 4, List.of());
        List<GcCandidateDto> healthy = advisor.evaluateCandidates(
                temurin, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(1024 * MB), healthyG1Workload());
        assertThat(byId(healthy, "g1").status()).isEqualTo("BASELINE");
        assertThat(byId(healthy, "g1").summary()).startsWith("No reason to switch:");
        assertThat(byId(healthy, "g1").jvmFlags())
                .containsExactly("-XX:+UseG1GC")
                .noneMatch(flag -> flag.startsWith("-Xmn") || flag.contains("NewSize"));

        // Post-warmup window with < 20 requests explains the 20-request steady-state threshold in evidence and summary.
        JvmWorkloadEvidenceDto lightPostWarmupG1 = new JvmWorkloadEvidenceDto(
                true,
                "run-light",
                10_000L,
                28_000L,
                15_000L,
                true,
                "Steady state.",
                "G1",
                List.of("G1 Young Generation", "G1 Old Generation"),
                true,
                1L,
                6L,
                6L,
                null,
                0L,
                0L,
                0L,
                0L,
                0L,
                false,
                null,
                "Young GC only.",
                4 * MB,
                3L,
                0L,
                0.2,
                2_000L,
                3_000L,
                4_000L,
                0L,
                24,
                28,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
        GcCandidateDto lightG1 = byId(
                advisor.evaluateCandidates(
                        temurin, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(1024 * MB), lightPostWarmupG1),
                "g1");
        assertThat(lightG1.status()).isEqualTo("BASELINE");
        assertThat(lightG1.confidence()).isEqualTo("Low");
        assertThat(lightG1.summary()).startsWith("No reason to switch yet: keep G1 GC");
        assertThat(lightG1.evidence()).anyMatch(item -> item.contains("3/20 post-warmup HTTP requests"));

        // 4. 1-core / 256 MiB FOOTPRINT container recommends Serial GC and rejects ZGC/Shenandoah.
        JvmGcAdvisor.AdvisorInputs microFootprint =
                new JvmGcAdvisor.AdvisorInputs(21, "temurin", 1, 512L, "FOOTPRINT", null);
        List<GcCandidateDto> micro = advisor.evaluateCandidates(
                temurin, microFootprint, feasiblePlanning(192 * MB), pauseStressedG1Workload());
        assertThat(byId(micro, "serial").status()).isEqualTo("RECOMMENDED");
        assertThat(byId(micro, "zgc").status()).isEqualTo("NOT_RECOMMENDED");
        assertThat(byId(micro, "zgc").jvmFlags()).isEmpty();
        assertThat(byId(micro, "shenandoah").status()).isEqualTo("NOT_RECOMMENDED");

        // 5. THROUGHPUT objective on 8 cores without tight latency SLO recommends Parallel GC.
        JvmGcAdvisor.AdvisorInputs batchThroughput =
                new JvmGcAdvisor.AdvisorInputs(21, "temurin", 8, 4096L, "THROUGHPUT", null);
        List<GcCandidateDto> throughput = advisor.evaluateCandidates(
                temurin, batchThroughput, feasiblePlanning(2800 * MB), pauseStressedG1Workload());
        assertThat(byId(throughput, "parallel").status()).isEqualTo("RECOMMENDED");

        // 6. Explicit "IBM Corporation" and "GraalVM Native Image" vendor strings never emit HotSpot flags,
        // and "Ubiquiti" does not substring-match "ubi" as a Shenandoah vendor.
        assertThat(advisor.evaluateCandidates(
                        temurin,
                        new JvmGcAdvisor.AdvisorInputs(21, "IBM Corporation", 4, 1024L, "LATENCY", 20L),
                        feasiblePlanning(512 * MB),
                        pauseStressedG1Workload()))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.id()).isEqualTo("openj9");
                    assertThat(c.jvmFlags()).isEmpty();
                });
        assertThat(advisor.evaluateCandidates(
                        temurin,
                        new JvmGcAdvisor.AdvisorInputs(21, "GraalVM Native Image", 4, 1024L, "LATENCY", 20L),
                        feasiblePlanning(512 * MB),
                        pauseStressedG1Workload()))
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.id()).isEqualTo("native-image");
                    assertThat(c.jvmFlags()).isEmpty();
                });
        GcCandidateDto ubiquitiShenandoah = byId(
                advisor.evaluateCandidates(
                        temurin,
                        new JvmGcAdvisor.AdvisorInputs(25, "Ubiquiti", 4, 2048L, "LATENCY", 20L),
                        feasiblePlanning(1200 * MB),
                        pauseStressedG1Workload()),
                "shenandoah");
        assertThat(ubiquitiShenandoah.status()).isEqualTo("CONDITIONAL");

        // 7. Healthy ZGC with unspecified objective keeps ZGC as BASELINE first and promotes no other collector to
        // RECOMMENDED; tight live-set headroom (800 MiB live set inside 1283 MiB max heap) marks ZGC NOT_RECOMMENDED.
        JvmWorkloadEvidenceDto healthyZgc = new JvmWorkloadEvidenceDto(
                true,
                "z-ok",
                10_000L,
                40_000L,
                15_000L,
                true,
                "Steady.",
                "ZGC",
                List.of("ZGC Major Cycles"),
                true,
                4L,
                2L,
                1L,
                null,
                4L,
                40L,
                0L,
                0L,
                0L,
                true,
                120 * MB,
                "Major cycle.",
                16 * MB,
                80L,
                0L,
                2.6,
                2_000L,
                5_000L,
                9_000L,
                0L,
                30,
                34,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
        List<GcCandidateDto> healthyZgcList = advisor.evaluateCandidates(
                temurin, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(1024 * MB), healthyZgc);
        assertThat(healthyZgcList.get(0).id()).isEqualTo("zgc");
        assertThat(healthyZgcList.get(0).status()).isEqualTo("BASELINE");
        assertThat(healthyZgcList).noneMatch(c -> "RECOMMENDED".equals(c.status()));

        JvmWorkloadEvidenceDto largeLiveSetG1 = new JvmWorkloadEvidenceDto(
                true,
                "g1-tight",
                10_000L,
                40_000L,
                15_000L,
                true,
                "Steady.",
                "G1",
                List.of("G1 Old Generation"),
                true,
                10L,
                400L,
                90L,
                80L,
                0L,
                0L,
                0L,
                0L,
                0L,
                false,
                800 * MB,
                "Old-gen GC.",
                64 * MB,
                100L,
                0L,
                3.3,
                4_000L,
                35_000L,
                110_000L,
                5L,
                40,
                48,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
        List<GcCandidateDto> tightHeadroom = advisor.evaluateCandidates(
                temurin,
                new JvmGcAdvisor.AdvisorInputs(25, "temurin", 4, 2048L, "LATENCY", 20L),
                feasiblePlanning(1283 * MB),
                largeLiveSetG1);
        assertThat(byId(tightHeadroom, "zgc").status()).isEqualTo("NOT_RECOMMENDED");
        assertThat(byId(tightHeadroom, "shenandoah").status()).isEqualTo("NOT_RECOMMENDED");

        // ZGC CPU architecture matrix: ppc64le requires Java 18+, and s390x is unsupported.
        JvmGcAdvisor.LiveRuntimeFacts ppc64leJdk17 = new JvmGcAdvisor.LiveRuntimeFacts(
                17, "Eclipse Adoptium", "OpenJDK 64-Bit Server VM", "ppc64le", null, 4, List.of());
        List<GcCandidateDto> ppc17Candidates = advisor.evaluateCandidates(
                ppc64leJdk17, JvmGcAdvisor.AdvisorInputs.NONE, feasiblePlanning(2048 * MB), healthyG1Workload());
        assertThat(byId(ppc17Candidates, "zgc").status()).isEqualTo("UNSUPPORTED");
        assertThat(byId(ppc17Candidates, "zgc").jvmFlags()).isEmpty();

        List<GcCandidateDto> ppc21Candidates = advisor.evaluateCandidates(
                ppc64leJdk17,
                new JvmGcAdvisor.AdvisorInputs(21, "temurin", 4, 2048L, null, null),
                feasiblePlanning(2048 * MB),
                healthyG1Workload());
        assertThat(byId(ppc21Candidates, "zgc").status()).isEqualTo("VIABLE");
        assertThat(byId(ppc21Candidates, "zgc").jvmFlags()).containsExactly("-XX:+UseZGC", "-XX:+ZGenerational");

        JvmGcAdvisor.LiveRuntimeFacts s390xHost = new JvmGcAdvisor.LiveRuntimeFacts(
                21, "Eclipse Adoptium", "OpenJDK 64-Bit Server VM", "s390x", null, 4, List.of());
        assertThat(byId(
                                advisor.evaluateCandidates(
                                        s390xHost,
                                        JvmGcAdvisor.AdvisorInputs.NONE,
                                        feasiblePlanning(2048 * MB),
                                        healthyG1Workload()),
                                "zgc")
                        .status())
                .isEqualTo("UNSUPPORTED");
    }

    @Test
    void advisorServiceParsesQueryPreservesUnknownsMasksSecretsAndStaysPassive() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importClasses(JvmGcAdvisor.class, JvmRunComparator.class, JvmTuningAdvisorService.class);
        classes.forEach(clazz -> clazz.getMethodCallsFromSelf().forEach(call -> {
            assertThat(call.getTargetOwner().getName())
                    .isNotIn(ThreadDumpService.class.getName(), MemoryCollector.class.getName());
            if (call.getTargetOwner().getName().equals(ThreadMXBean.class.getName())) {
                assertThat(call.getName()).isNotIn("dumpAllThreads", "findDeadlockedThreads");
            }
            if (call.getTargetOwner().getName().equals(JfrProfiler.class.getName())) {
                assertThat(call.getName()).isNotEqualTo("start");
            }
        }));

        ExposurePolicy maskedPolicy = new ExposurePolicy() {
            @Override
            public ValueExposure valueExposure() {
                return ValueExposure.MASKED;
            }

            @Override
            public boolean maskSecrets() {
                return true;
            }
        };

        JvmWorkloadEvidenceCollector evidenceCollector = new JvmWorkloadEvidenceCollector(
                null,
                null,
                new BootUiDiagnosticGcTracker(),
                ContainerMemoryLimitDetector.disabled(),
                ContainerCpuDetector.disabled(),
                null,
                () -> new JvmWorkloadEvidenceCollector.ThreadCounts(24, 30),
                () -> new JvmWorkloadEvidenceCollector.CollectorObservation("G1", List.of("G1 Young Generation"), true),
                () -> 10_000L,
                15_000L);
        JvmTuningAdvisorService service = new JvmTuningAdvisorService(
                evidenceCollector,
                new JvmMemoryPlanningEvaluator(),
                new JvmGcAdvisor(opt -> JvmGcAdvisor.VmOptionSupport.SUPPORTED),
                new JvmRunComparator(null, null, null),
                maskedPolicy,
                () -> new JvmGcAdvisor.LiveRuntimeFacts(
                        21,
                        "Eclipse Adoptium",
                        "OpenJDK 64-Bit Server VM",
                        null,
                        4,
                        List.of("-Dspring.datasource.password=super-secret", "-Xmx512m")),
                () -> new JvmMemoryPlanningEvaluator.PlanningInputs(
                        256 * MB,
                        120 * MB,
                        256 * MB,
                        512 * MB,
                        40 * MB,
                        48 * MB,
                        32 * MB,
                        OptionalLong.of(8 * MB),
                        6_000,
                        24,
                        OptionalLong.empty(),
                        OptionalLong.empty(),
                        null,
                        List.of("-Xmx512m")));

        // Blank query preserves null target/objective fields rather than inventing defaults.
        JvmTuningAdvisorReport unstated = service.adviseFromQuery(null);
        assertThat(unstated.status()).isEqualTo("AVAILABLE");
        assertThat(unstated.targetJavaVersion()).isNull();
        assertThat(unstated.targetJvmVendor()).isNull();
        assertThat(unstated.targetCpuCores()).isNull();
        assertThat(unstated.targetMemoryBudgetMb()).isNull();
        assertThat(unstated.objective()).isNull();
        assertThat(unstated.latencySloMs()).isNull();
        assertThat(unstated.maskedJvmInputArguments())
                .noneMatch(arg -> arg.contains("super-secret"))
                .anyMatch(arg -> arg.startsWith("-Dspring.datasource.password="));

        // Structured query parses all qualifiers cleanly.
        JvmTuningAdvisorReport parsed =
                service.adviseFromQuery("jdk:25 vendor:temurin cores:4 memory:2048 objective:latency slo:20");
        assertThat(parsed.targetJavaVersion()).isEqualTo(25);
        assertThat(parsed.targetJvmVendor()).isEqualTo("temurin");
        assertThat(parsed.targetCpuCores()).isEqualTo(4);
        assertThat(parsed.targetMemoryBudgetMb()).isEqualTo(2048L);
        assertThat(parsed.objective()).isEqualTo("LATENCY");
        assertThat(parsed.latencySloMs()).isEqualTo(20L);

        assertThat(parsed.developmentAdvice()).isEmpty();

        // The development objective adds local-only launch suggestions, kept apart from GC candidate flags.
        JvmTuningAdvisorReport development = service.adviseFromQuery("development");
        assertThat(development.objective()).isEqualTo("DEVELOPMENT");
        assertThat(development.developmentAdvice())
                .extracting(JvmDevelopmentAdviceDto::id)
                .contains(
                        JvmDevelopmentAdvisor.WARM_RESTART,
                        JvmDevelopmentAdvisor.TIERED_C1,
                        JvmDevelopmentAdvisor.CLASS_DATA_SHARING);
        assertThat(development.developmentAdvice())
                .filteredOn(advice -> JvmDevelopmentAdvisor.CLASS_DATA_SHARING.equals(advice.id()))
                .singleElement()
                .satisfies(advice -> assertThat(advice.jvmFlags()).contains("-XX:+AutoCreateSharedArchive"));
        assertThat(development.candidates())
                .allSatisfy(candidate -> assertThat(candidate.jvmFlags()).noneMatch(flag -> flag.contains("Tiered")));
        assertThat(development.candidates()).noneMatch(candidate -> "RECOMMENDED".equals(candidate.status()));
        assertThat(development.guidance()).anyMatch(step -> step.contains("local runs only"));

        assertThatThrownBy(() -> service.adviseFromQuery("objective:magic"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("objective");
        assertThatThrownBy(() -> service.adviseFromQuery("unknown:123"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown advisor query qualifier");
    }

    private static GcCandidateDto byId(List<GcCandidateDto> candidates, String id) {
        return candidates.stream()
                .filter(c -> id.equals(c.id()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing candidate " + id));
    }

    private static JvmMemoryPlanningNotesDto feasiblePlanning(long maxHeapBytes) {
        return new JvmMemoryPlanningNotesDto(
                true,
                null,
                2048 * MB,
                560 * MB,
                200 * MB,
                512 * MB,
                maxHeapBytes,
                50 * MB,
                60 * MB,
                40 * MB,
                10 * MB,
                null,
                null,
                300 * MB,
                maxHeapBytes,
                "Post-reclaiming-GC basis.",
                JvmMemoryPlanningEvaluator.INITIAL_MAX_HEAP_NOTE,
                JvmMemoryPlanningEvaluator.METASPACE_CAP_NOTE,
                JvmMemoryPlanningEvaluator.KUBERNETES_REQUESTS_VS_LIMITS_NOTE,
                List.of(),
                List.of());
    }

    private static JvmWorkloadEvidenceDto pauseStressedG1Workload() {
        return new JvmWorkloadEvidenceDto(
                true,
                "run-1",
                10_000L,
                40_000L,
                15_000L,
                true,
                "Steady state.",
                "G1",
                List.of("G1 Young Generation", "G1 Old Generation"),
                true,
                18L,
                420L,
                95L,
                75L,
                0L,
                0L,
                0L,
                0L,
                0L,
                false,
                180 * MB,
                "Post-old-gen GC.",
                64 * MB,
                150L,
                0L,
                5.0,
                4_000L,
                35_000L,
                110_000L,
                12L,
                40,
                48,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
    }

    private static JvmWorkloadEvidenceDto healthyG1Workload() {
        return new JvmWorkloadEvidenceDto(
                true,
                "run-healthy",
                10_000L,
                40_000L,
                15_000L,
                true,
                "Steady state.",
                "G1",
                List.of("G1 Young Generation", "G1 Old Generation"),
                true,
                4L,
                20L,
                8L,
                null,
                0L,
                0L,
                0L,
                0L,
                0L,
                false,
                120 * MB,
                "Post-old-gen GC.",
                16 * MB,
                80L,
                0L,
                2.6,
                2_000L,
                5_000L,
                9_000L,
                0L,
                30,
                34,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                List.of(),
                List.of());
    }
}
