package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.GcCandidateDto;
import io.github.jdubois.bootui.core.dto.JvmMemoryPlanningNotesDto;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Version-, vendor-, constraint-, and objective-aware garbage-collector candidate advisor.
 *
 * <p>Keeps the running collector as the baseline when workload evidence is weak or healthy, gates every emitted flag
 * on the verified target runtime (never emitting invalid HotSpot flags on OpenJ9, GraalVM Native Image, or Oracle JDK
 * without Shenandoah), and accounts for concurrent-collector CPU and heap headroom rather than ranking on pause time
 * alone.</p>
 */
public final class JvmGcAdvisor {

    public static final String OBJECTIVE_LATENCY = "LATENCY";
    public static final String OBJECTIVE_THROUGHPUT = "THROUGHPUT";
    public static final String OBJECTIVE_FOOTPRINT = "FOOTPRINT";
    public static final String OBJECTIVE_BALANCED = "BALANCED";
    public static final String OBJECTIVE_DEVELOPMENT = "DEVELOPMENT";

    private static final Set<String> VALID_OBJECTIVES = Set.of(
            OBJECTIVE_LATENCY, OBJECTIVE_THROUGHPUT, OBJECTIVE_FOOTPRINT, OBJECTIVE_BALANCED, OBJECTIVE_DEVELOPMENT);

    private static final long MEBIBYTE = 1024L * 1024L;
    private static final long MIN_STEADY_REQUESTS_FOR_RECOMMENDATION = 20L;

    private static final Set<String> SHENANDOAH_VENDOR_TOKENS = Set.of(
            "adoptium",
            "temurin",
            "redhat",
            "ubi",
            "ubi8",
            "ubi9",
            "amazon",
            "corretto",
            "azul",
            "zulu",
            "bellsoft",
            "liberica",
            "microsoft",
            "sapmachine",
            "alibaba",
            "dragonwell",
            "debian",
            "ubuntu",
            "fedora",
            "alpine",
            "centos",
            "rocky",
            "almalinux",
            "suse");

    /** Probes whether a named VM option exists on the running JVM (e.g. {@code UseShenandoahGC}). */
    @FunctionalInterface
    public interface VmOptionProbe {
        VmOptionSupport probe(String optionName);
    }

    public enum VmOptionSupport {
        SUPPORTED,
        UNSUPPORTED,
        UNKNOWN
    }

    /** Optional user-supplied target runtime and optimization objective; {@code null} components remain unknown. */
    public record AdvisorInputs(
            Integer targetJavaVersion,
            String targetJvmVendor,
            Integer cpuCores,
            Long memoryBudgetMb,
            String objective,
            Long latencySloMs) {

        public static final AdvisorInputs NONE = new AdvisorInputs(null, null, null, null, null, null);

        public AdvisorInputs {
            if (targetJavaVersion != null && (targetJavaVersion < 8 || targetJavaVersion > 99)) {
                throw new IllegalArgumentException(
                        "targetJavaVersion must be between 8 and 99 (got " + targetJavaVersion + ").");
            }
            if (targetJvmVendor != null) {
                targetJvmVendor = targetJvmVendor.strip();
                if (targetJvmVendor.isEmpty()) {
                    targetJvmVendor = null;
                } else if (targetJvmVendor.length() > 64) {
                    throw new IllegalArgumentException("targetJvmVendor must be at most 64 characters.");
                }
            }
            if (cpuCores != null && (cpuCores < 1 || cpuCores > 4096)) {
                throw new IllegalArgumentException("cpuCores must be between 1 and 4096 (got " + cpuCores + ").");
            }
            if (memoryBudgetMb != null && (memoryBudgetMb < 1 || memoryBudgetMb > 1_048_576)) {
                throw new IllegalArgumentException(
                        "memoryBudgetMb must be between 1 and 1048576 MiB (got " + memoryBudgetMb + ").");
            }
            if (objective != null) {
                String normalized = objective.strip().toUpperCase(Locale.ROOT);
                if (normalized.isEmpty()) {
                    objective = null;
                } else if (!VALID_OBJECTIVES.contains(normalized)) {
                    throw new IllegalArgumentException("objective must be one of LATENCY, THROUGHPUT, FOOTPRINT,"
                            + " BALANCED, or DEVELOPMENT (got '"
                            + objective
                            + "').");
                } else {
                    objective = normalized;
                }
            }
            if (latencySloMs != null && (latencySloMs < 1 || latencySloMs > 3_600_000)) {
                throw new IllegalArgumentException(
                        "latencySloMs must be between 1 and 3600000 ms (got " + latencySloMs + ").");
            }
        }
    }

    /** Observed facts about the live JVM process. */
    public record LiveRuntimeFacts(
            int javaFeatureVersion,
            String jvmVendor,
            String vmName,
            String osArch,
            String nativeImageCode,
            int availableProcessors,
            List<String> rawInputArguments) {

        public LiveRuntimeFacts {
            jvmVendor = jvmVendor == null || jvmVendor.isBlank() ? "unknown" : jvmVendor.strip();
            vmName = vmName == null || vmName.isBlank() ? "unknown" : vmName.strip();
            osArch = osArch == null || osArch.isBlank() ? "unknown" : osArch.strip();
            rawInputArguments = rawInputArguments == null ? List.of() : List.copyOf(rawInputArguments);
        }

        public LiveRuntimeFacts(
                int javaFeatureVersion,
                String jvmVendor,
                String vmName,
                String nativeImageCode,
                int availableProcessors,
                List<String> rawInputArguments) {
            this(
                    javaFeatureVersion,
                    jvmVendor,
                    vmName,
                    "amd64",
                    nativeImageCode,
                    availableProcessors,
                    rawInputArguments);
        }

        public static LiveRuntimeFacts captureLive() {
            String vendor = System.getProperty("java.vm.vendor");
            if (vendor == null || vendor.isBlank()) {
                vendor = System.getProperty("java.vendor", "unknown");
            }
            List<String> rawArgs = List.of();
            try {
                List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
                if (args != null) {
                    rawArgs = args;
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Keep empty.
            }
            return new LiveRuntimeFacts(
                    Runtime.version().feature(),
                    vendor,
                    System.getProperty("java.vm.name", "unknown"),
                    System.getProperty("os.arch", "unknown"),
                    System.getProperty("org.graalvm.nativeimage.imagecode"),
                    Runtime.getRuntime().availableProcessors(),
                    rawArgs);
        }
    }

    private final VmOptionProbe vmOptionProbe;

    public JvmGcAdvisor() {
        this(JvmGcAdvisor::probeHotSpotVmOption);
    }

    public JvmGcAdvisor(VmOptionProbe vmOptionProbe) {
        this.vmOptionProbe = vmOptionProbe == null ? JvmGcAdvisor::probeHotSpotVmOption : vmOptionProbe;
    }

    static VmOptionSupport probeHotSpotVmOption(String optionName) {
        com.sun.management.HotSpotDiagnosticMXBean bean;
        try {
            bean = ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class);
        } catch (RuntimeException | LinkageError ex) {
            return VmOptionSupport.UNKNOWN;
        }
        if (bean == null) {
            return VmOptionSupport.UNKNOWN;
        }
        try {
            bean.getVMOption(optionName);
            return VmOptionSupport.SUPPORTED;
        } catch (IllegalArgumentException ex) {
            return VmOptionSupport.UNSUPPORTED;
        } catch (RuntimeException | LinkageError ex) {
            return VmOptionSupport.UNKNOWN;
        }
    }

    public List<GcCandidateDto> evaluateCandidates(
            LiveRuntimeFacts live,
            AdvisorInputs inputs,
            JvmMemoryPlanningNotesDto planning,
            JvmWorkloadEvidenceDto workload) {
        AdvisorInputs effectiveInputs = inputs == null ? AdvisorInputs.NONE : inputs;
        String currentFamily = workload != null ? workload.collectorFamily() : "UNKNOWN";

        boolean targetIsNativeImage = isNativeImageTarget(live, effectiveInputs);
        if (targetIsNativeImage) {
            return List.of(new GcCandidateDto(
                    "native-image",
                    "GraalVM Native Image runtime",
                    "UNSUPPORTED",
                    "NATIVE_IMAGE".equals(currentFamily),
                    true,
                    "Low",
                    List.of(),
                    "GraalVM Native Image selects its garbage collector at native-image build time rather than through"
                            + " HotSpot -XX:+Use*GC startup flags.",
                    List.of("Serial GC is the default in Community and Oracle GraalVM native executables; G1 GC"
                            + " (--gc=G1) is a build-time option on supported Linux targets."),
                    List.of("Observed runtime is a GraalVM native executable."),
                    List.of("HotSpot -XX:+UseG1GC, -XX:+UseZGC, and -XX:+UseShenandoahGC flags are invalid at native"
                            + " executable launch.")));
        }

        boolean targetIsOpenJ9 = isOpenJ9Target(live, effectiveInputs);
        if (targetIsOpenJ9) {
            return List.of(new GcCandidateDto(
                    "openj9",
                    "Eclipse OpenJ9 / IBM Semeru GC policies",
                    "CONDITIONAL",
                    "OPENJ9".equals(currentFamily),
                    true,
                    "Low",
                    List.of(),
                    "Target runtime uses Eclipse OpenJ9 rather than HotSpot; HotSpot -XX:+Use*GC collector flags are"
                            + " intentionally omitted.",
                    List.of("OpenJ9 selects collectors via -Xgcpolicy:gencon (the default generational-concurrent"
                            + " policy), balanced, optthruput, or metronome rather than HotSpot -XX flags."),
                    List.of("Target or observed VM identifies as OpenJ9 / Semeru."),
                    List.of("Verify -Xgcpolicy options against your IBM Semeru / OpenJ9 release documentation.")));
        }

        int effectiveJava = effectiveInputs.targetJavaVersion() != null
                ? effectiveInputs.targetJavaVersion()
                : live.javaFeatureVersion();
        boolean javaExplicit = effectiveInputs.targetJavaVersion() != null;

        Double effectiveCores = resolveEffectiveCores(live, effectiveInputs, workload);
        Long feasibleMaxHeapBytes = planning != null ? planning.recommendedMaxHeapBytes() : null;
        if (feasibleMaxHeapBytes == null && planning != null && planning.observedHeapMaxBytes() != null) {
            feasibleMaxHeapBytes = planning.observedHeapMaxBytes();
        }
        boolean budgetInfeasible = planning != null && !planning.budgetFeasible();

        Long liveSetBytes = workload != null ? workload.liveSetEstimateBytes() : null;
        EvidenceSignals signals =
                analyzeEvidence(workload, effectiveInputs, effectiveCores, feasibleMaxHeapBytes, liveSetBytes);

        List<GcCandidateDto> candidates = new ArrayList<>(5);
        candidates.add(buildG1Candidate(
                effectiveJava, javaExplicit, currentFamily, effectiveInputs, signals, budgetInfeasible));
        candidates.add(buildZgcCandidate(
                live,
                effectiveJava,
                javaExplicit,
                currentFamily,
                effectiveInputs,
                effectiveCores,
                feasibleMaxHeapBytes,
                signals,
                budgetInfeasible));
        candidates.add(buildShenandoahCandidate(
                live,
                effectiveJava,
                javaExplicit,
                currentFamily,
                effectiveInputs,
                effectiveCores,
                feasibleMaxHeapBytes,
                signals,
                budgetInfeasible));
        candidates.add(buildParallelCandidate(
                effectiveJava,
                javaExplicit,
                currentFamily,
                effectiveInputs,
                effectiveCores,
                signals,
                budgetInfeasible));
        candidates.add(buildSerialCandidate(
                effectiveJava,
                javaExplicit,
                currentFamily,
                effectiveInputs,
                effectiveCores,
                feasibleMaxHeapBytes,
                signals,
                budgetInfeasible));

        candidates.sort(Comparator.comparingInt((GcCandidateDto c) -> statusRank(c.status(), c.currentCollector()))
                .thenComparing(GcCandidateDto::id));
        return List.copyOf(candidates);
    }

    private GcCandidateDto buildG1Candidate(
            int effectiveJava,
            boolean javaExplicit,
            String currentFamily,
            AdvisorInputs inputs,
            EvidenceSignals signals,
            boolean budgetInfeasible) {
        boolean isCurrent = "G1".equals(currentFamily);
        List<String> flags = effectiveJava >= 17 && !budgetInfeasible ? List.of("-XX:+UseG1GC") : List.of();
        List<String> tradeoffs = List.of(
                "Balances throughput, footprint, and bounded pause targets without needing as much concurrent"
                        + " allocation headroom as ZGC or Shenandoah.",
                "Stop-the-world young/mixed evacuation pauses scale with live-object copying and can exceed sub-10 ms"
                        + " tail-latency SLOs on multi-GiB heaps.",
                "Avoid pinning -Xmn, -XX:NewSize, or -XX:MaxNewSize with G1 because fixed young-generation bounds"
                        + " disable G1's pause-time target ergonomics.");
        List<String> compatibility = new ArrayList<>();
        compatibility.add(versionTargetNote(effectiveJava, javaExplicit)
                + " G1 is HotSpot's default collector on multi-processor machines with >= ~1792 MiB RAM, but containers"
                + " with < 2 CPUs or small memory limits ergonomically select Serial GC unless -XX:+UseG1GC is passed"
                + " explicitly.");

        String status;
        String summary;
        if (effectiveJava < 17) {
            status = "CONDITIONAL";
            summary = "Target Java " + effectiveJava + " is below BootUI's Java 17+ verified compatibility baseline.";
            flags = List.of();
        } else if (budgetInfeasible) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Fix the target memory budget or thread/headroom reserves before selecting collector flags.";
        } else if (isCurrent && (!signals.strongEvidence() || !signals.pauseProblemEstablished())) {
            status = "BASELINE";
            summary = signals.strongEvidence()
                    ? "No reason to switch: steady-state STW pauses ("
                            + signals.describePauses()
                            + ") are within normal bounds for G1 GC."
                    : "No reason to switch yet: keep G1 GC unless representative traffic shows GC pauses or memory"
                            + " footprint missing your target.";
        } else if (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Fine for local development: HotSpot's default collector with modest background threads; Serial"
                    + " GC is lighter when the local heap stays small.";
        } else if (!isCurrent
                && signals.strongEvidence()
                && (signals.pauseProblemEstablished() || signals.zgcStruggling())
                && OBJECTIVE_BALANCED.equals(inputs.objective())) {
            status = "RECOMMENDED";
            summary = "Recommended to benchmark for balanced latency, throughput, and container footprint when"
                    + " sub-10 ms pause ceilings are not required.";
        } else if (signals.tinySingleCoreContainer() && OBJECTIVE_FOOTPRINT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Works in small containers, though Serial GC uses less collector metadata when a single core"
                    + " and minimal footprint dominate.";
        } else {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Use for balanced throughput, footprint, and bounded pauses when sub-10 ms tail-latency ceilings"
                    + " are not required.";
        }

        return new GcCandidateDto(
                "g1",
                "G1 GC",
                status,
                isCurrent,
                !isCurrent,
                signals.confidence(javaExplicit, true),
                flags,
                summary,
                tradeoffs,
                signals.evidenceSummary(),
                compatibility);
    }

    private GcCandidateDto buildZgcCandidate(
            LiveRuntimeFacts live,
            int effectiveJava,
            boolean javaExplicit,
            String currentFamily,
            AdvisorInputs inputs,
            Double effectiveCores,
            Long feasibleMaxHeapBytes,
            EvidenceSignals signals,
            boolean budgetInfeasible) {
        boolean isCurrent = "ZGC".equals(currentFamily);
        ZgcPlatformSupport platformSupport = checkZgcPlatformSupport(live, effectiveJava, javaExplicit, inputs);
        String name = effectiveJava >= 21 ? "Generational ZGC" : "ZGC (non-generational)";
        List<String> compatibility = new ArrayList<>();
        if (platformSupport.note() != null) {
            compatibility.add(platformSupport.note());
        }
        List<String> flags;

        if (effectiveJava < 17 || platformSupport.support() == VmOptionSupport.UNSUPPORTED) {
            flags = List.of();
            if (effectiveJava < 17) {
                compatibility.add("Target Java " + effectiveJava + " predates BootUI's Java 17+ ZGC baseline.");
            }
        } else if (effectiveJava <= 20) {
            flags = budgetInfeasible ? List.of() : List.of("-XX:+UseZGC");
            compatibility.add("Java " + effectiveJava + " provides single-generation ZGC (-XX:+UseZGC). Generational"
                    + " ZGC requires Java 21+ (JEP 439), so provision extra heap headroom to avoid allocation stalls.");
        } else if (effectiveJava <= 22) {
            flags = budgetInfeasible ? List.of() : List.of("-XX:+UseZGC", "-XX:+ZGenerational");
            compatibility.add("Java " + effectiveJava + " ships Generational ZGC alongside non-generational ZGC (JEP"
                    + " 439); pass both -XX:+UseZGC and -XX:+ZGenerational to select generational mode.");
        } else if (effectiveJava == 23) {
            flags = budgetInfeasible ? List.of() : List.of("-XX:+UseZGC");
            compatibility.add("Java 23 enables Generational ZGC by default (JEP 474); -XX:+UseZGC alone activates"
                    + " generational mode and -XX:-ZGenerational is deprecated.");
        } else {
            flags = budgetInfeasible ? List.of() : List.of("-XX:+UseZGC");
            compatibility.add("Java " + effectiveJava + " runs Generational ZGC exclusively (JEP 490 removed"
                    + " non-generational ZGC and obsoleted -XX:+/-ZGenerational).");
            if (hasZGenerationalFlag(live.rawInputArguments())) {
                compatibility.add("Active JVM arguments include -XX:+ZGenerational or -XX:-ZGenerational; on Java 24+"
                        + " (JEP 490) that flag is obsolete and prints an ignored VM warning at startup—remove it when"
                        + " targeting Java 24+.");
            }
        }

        List<String> tradeoffs = List.of(
                "Keeps stop-the-world pauses sub-millisecond independent of heap size by performing marking,"
                        + " relocation, and reference processing concurrently.",
                "Consumes concurrent GC CPU threads and read/write barrier overhead (~5-15% throughput cost vs"
                        + " Parallel/G1) and suffers allocation stalls if heap headroom or CPU quota is too tight.",
                "Avoid setting -Xms equal to -Xmx when elastic footprint matters, because ZGC cannot uncommit unused"
                        + " heap below -Xms.");

        boolean cpuConstrained = effectiveCores != null && effectiveCores < 2.0;
        boolean heapTooSmall = feasibleMaxHeapBytes != null && feasibleMaxHeapBytes < 384L * MEBIBYTE;
        boolean insufficientConcurrentHeadroom = signals.liveSetExceedsHeadroom(feasibleMaxHeapBytes, 2.0);

        String status;
        String summary;
        if (effectiveJava < 17) {
            status = "UNSUPPORTED";
            summary = "ZGC flags are not emitted below Java 17.";
        } else if (platformSupport.support() == VmOptionSupport.UNSUPPORTED) {
            status = "UNSUPPORTED";
            summary = platformSupport.note();
        } else if (budgetInfeasible) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Target memory budget is infeasible; ZGC requires generous heap headroom above the live set.";
        } else if (cpuConstrained || heapTooSmall || insufficientConcurrentHeadroom) {
            status = isCurrent ? "BASELINE" : "NOT_RECOMMENDED";
            if (!isCurrent) {
                flags = List.of();
            }
            summary = insufficientConcurrentHeadroom
                    ? "Not recommended for the available heap ceiling because ZGC needs at least ~2x the observed"
                            + " post-GC live set to avoid concurrent allocation stalls."
                    : "Not recommended under tight CPU (< 2 cores) or small heap (< 384 MiB) constraints, where"
                            + " concurrent GC threads contend with request workers and risk allocation stalls.";
        } else if (platformSupport.support() == VmOptionSupport.UNKNOWN) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Conditional on target CPU architecture and JVM build support: verify -XX:+UseZGC on the target"
                    + " deployment platform before adopting.";
        } else if (isCurrent && (!signals.strongEvidence() || !signals.zgcStruggling())) {
            status = "BASELINE";
            summary = "No reason to switch: " + name + " is active without observed allocation stalls.";
        } else if (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Works locally, but its concurrent GC threads and heap headroom compete with your IDE, browser,"
                    + " and containers; there is no pause target to meet on a laptop.";
        } else if (signals.strongEvidence()
                && signals.pauseProblemEstablished()
                && (OBJECTIVE_LATENCY.equals(inputs.objective()) || signals.subTenMsSlo())) {
            status = isCurrent ? "BASELINE" : "RECOMMENDED";
            summary = "Recommended to benchmark: observed STW pauses ("
                    + signals.describePauses()
                    + ") conflict with your latency target, and CPU/heap headroom supports concurrent GC.";
        } else if (OBJECTIVE_LATENCY.equals(inputs.objective()) || signals.subTenMsSlo()) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Use for strict tail-latency SLOs (sub-millisecond pauses); confirm a steady-state pause"
                    + " bottleneck under load and benchmark against the current collector.";
        } else if (OBJECTIVE_FOOTPRINT.equals(inputs.objective()) || OBJECTIVE_THROUGHPUT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Use only when sub-millisecond pauses outweigh pure "
                    + inputs.objective().toLowerCase(Locale.ROOT)
                    + "; G1 or Parallel GC typically uses less CPU and heap headroom.";
        } else {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Use for sub-millisecond pause ceilings; trades ~5-15% CPU throughput and requires >= 2 CPU"
                    + " cores plus >= 2x live-set heap headroom.";
        }

        return new GcCandidateDto(
                "zgc",
                name,
                status,
                isCurrent,
                !isCurrent || (effectiveJava >= 21 && !signals.currentGenerational()),
                signals.confidence(javaExplicit, platformSupport.support() == VmOptionSupport.SUPPORTED),
                flags,
                summary,
                tradeoffs,
                signals.evidenceSummary(),
                compatibility);
    }

    private record ZgcPlatformSupport(VmOptionSupport support, String note) {}

    private ZgcPlatformSupport checkZgcPlatformSupport(
            LiveRuntimeFacts live, int effectiveJava, boolean javaExplicit, AdvisorInputs inputs) {
        String arch = live.osArch().toLowerCase(Locale.ROOT);
        if ("s390x".equals(arch)
                || "s390".equals(arch)
                || "x86".equals(arch)
                || "i386".equals(arch)
                || "i686".equals(arch)
                || "arm".equals(arch)
                || "ppc".equals(arch)) {
            return new ZgcPlatformSupport(
                    VmOptionSupport.UNSUPPORTED, "ZGC is not supported on CPU architecture '" + live.osArch() + "'.");
        }
        if (("ppc64le".equals(arch) || "ppc64".equals(arch)) && effectiveJava < 18) {
            return new ZgcPlatformSupport(
                    VmOptionSupport.UNSUPPORTED,
                    "ZGC on PowerPC 64-bit (" + live.osArch() + ") requires Java 18+; target is Java "
                            + effectiveJava
                            + ".");
        }
        if ("riscv64".equals(arch) && effectiveJava < 19) {
            return new ZgcPlatformSupport(
                    VmOptionSupport.UNSUPPORTED,
                    "ZGC on RISC-V 64-bit (riscv64) requires Java 19+; target is Java " + effectiveJava + ".");
        }
        if (!javaExplicit && inputs.targetJvmVendor() == null) {
            VmOptionSupport liveProbe = vmOptionProbe.probe("UseZGC");
            if (liveProbe == VmOptionSupport.UNSUPPORTED) {
                return new ZgcPlatformSupport(
                        VmOptionSupport.UNSUPPORTED,
                        "Live HotSpot VM probe reports UseZGC is absent from this JVM build.");
            }
        }
        boolean knownSupportedArch = "amd64".equals(arch)
                || "x86_64".equals(arch)
                || "aarch64".equals(arch)
                || "arm64".equals(arch)
                || "ppc64le".equals(arch)
                || "ppc64".equals(arch)
                || "riscv64".equals(arch);
        if (!knownSupportedArch) {
            return new ZgcPlatformSupport(
                    VmOptionSupport.UNKNOWN,
                    "CPU architecture '" + live.osArch() + "' could not be verified against OpenJDK's ZGC matrix;"
                            + " confirm -XX:+UseZGC on the target host.");
        }
        if (javaExplicit) {
            return new ZgcPlatformSupport(
                    VmOptionSupport.SUPPORTED,
                    "Verify the target container CPU architecture (x86_64, aarch64, ppc64le on Java 18+, or riscv64 on"
                            + " Java 19+) supports ZGC.");
        }
        return new ZgcPlatformSupport(VmOptionSupport.SUPPORTED, null);
    }

    private GcCandidateDto buildShenandoahCandidate(
            LiveRuntimeFacts live,
            int effectiveJava,
            boolean javaExplicit,
            String currentFamily,
            AdvisorInputs inputs,
            Double effectiveCores,
            Long feasibleMaxHeapBytes,
            EvidenceSignals signals,
            boolean budgetInfeasible) {
        boolean isCurrent = "SHENANDOAH".equals(currentFamily);
        ShenandoahAvailability availability = checkShenandoahAvailability(live, inputs);
        String name = effectiveJava >= 24 ? "Generational Shenandoah GC" : "Shenandoah GC";

        List<String> compatibility = new ArrayList<>();
        compatibility.add(availability.note());

        List<String> flags;
        if (effectiveJava < 17 || availability.support() == VmOptionSupport.UNSUPPORTED || budgetInfeasible) {
            flags = List.of();
        } else if (effectiveJava <= 23) {
            flags = List.of("-XX:+UseShenandoahGC");
            compatibility.add("Java " + effectiveJava + " uses single-generation Shenandoah (-XX:+UseShenandoahGC).");
        } else if (effectiveJava == 24) {
            flags = List.of(
                    "-XX:+UnlockExperimentalVMOptions", "-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational");
            compatibility.add("Java 24 introduces Generational Shenandoah as an experimental mode (JEP 404), requiring"
                    + " -XX:+UnlockExperimentalVMOptions; omit -XX:ShenandoahGCMode=generational if experimental"
                    + " options are disallowed.");
        } else {
            flags = List.of("-XX:+UseShenandoahGC", "-XX:ShenandoahGCMode=generational");
            compatibility.add("Java " + effectiveJava + " promotes Generational Shenandoah to a product feature (JEP"
                    + " 521) without -XX:+UnlockExperimentalVMOptions.");
        }

        List<String> tradeoffs = List.of(
                "Performs concurrent evacuation to keep pause times low even on moderate heaps (often operating"
                        + " comfortably in slightly tighter heaps than single-generation ZGC).",
                "Incurs concurrent barrier throughput cost and requires concurrent CPU capacity to pace allocation"
                        + " without degenerated/full STW fallback collections.",
                "Not included in Oracle commercial/Oracle-built JDK distributions; availability depends on the"
                        + " OpenJDK vendor build.");

        boolean cpuConstrained = effectiveCores != null && effectiveCores < 2.0;
        boolean heapTooSmall = feasibleMaxHeapBytes != null && feasibleMaxHeapBytes < 256L * MEBIBYTE;
        boolean insufficientConcurrentHeadroom = signals.liveSetExceedsHeadroom(feasibleMaxHeapBytes, 1.8);

        String status;
        String summary;
        if (effectiveJava < 17) {
            status = "UNSUPPORTED";
            summary = "Shenandoah GC flags are not emitted below Java 17.";
            flags = List.of();
        } else if (availability.support() == VmOptionSupport.UNSUPPORTED) {
            status = "UNSUPPORTED";
            summary = availability.note();
            flags = List.of();
        } else if (budgetInfeasible) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Resolve the infeasible target memory budget before evaluating Shenandoah GC.";
        } else if (cpuConstrained || heapTooSmall || insufficientConcurrentHeadroom) {
            status = isCurrent ? "BASELINE" : "NOT_RECOMMENDED";
            if (!isCurrent) {
                flags = List.of();
            }
            summary = insufficientConcurrentHeadroom
                    ? "Not recommended for the available heap ceiling because concurrent evacuation needs at least"
                            + " ~1.8x the observed post-GC live set to avoid degenerated/full STW fallback pauses."
                    : "Not recommended under < 2 CPU cores or < 256 MiB heap ceilings due to concurrent pacing"
                            + " contention.";
        } else if (availability.support() == VmOptionSupport.UNKNOWN) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Conditional on target OpenJDK distribution support: verify UseShenandoahGC exists in the target"
                    + " container image before deploying.";
        } else if (isCurrent) {
            status = "BASELINE";
            summary =
                    "No reason to switch: " + name + " is active; keep it unless a run comparison shows a regression.";
        } else if (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            status = effectiveJava == 24 ? "CONDITIONAL" : "VIABLE";
            summary = "Works locally, but its concurrent GC threads and heap headroom compete with other developer"
                    + " tools; there is no pause target to meet on a laptop.";
        } else if (signals.strongEvidence()
                && signals.pauseProblemEstablished()
                && (OBJECTIVE_LATENCY.equals(inputs.objective()) || signals.subTenMsSlo())) {
            status = effectiveJava == 24 ? "CONDITIONAL" : "RECOMMENDED";
            summary = "Recommended to benchmark alongside ZGC for low-pause latency targets on Shenandoah-enabled"
                    + " OpenJDK builds.";
        } else {
            status = effectiveJava == 24 ? "CONDITIONAL" : "VIABLE";
            summary = "Use as a low-pause concurrent alternative on OpenJDK vendors that ship Shenandoah GC.";
        }

        return new GcCandidateDto(
                "shenandoah",
                name,
                status,
                isCurrent,
                !isCurrent || (effectiveJava >= 24 && !signals.currentGenerational()),
                signals.confidence(javaExplicit, availability.support() == VmOptionSupport.SUPPORTED),
                flags,
                summary,
                tradeoffs,
                signals.evidenceSummary(),
                compatibility);
    }

    private GcCandidateDto buildParallelCandidate(
            int effectiveJava,
            boolean javaExplicit,
            String currentFamily,
            AdvisorInputs inputs,
            Double effectiveCores,
            EvidenceSignals signals,
            boolean budgetInfeasible) {
        boolean isCurrent = "PARALLEL".equals(currentFamily);
        List<String> flags = effectiveJava >= 17 && !budgetInfeasible ? List.of("-XX:+UseParallelGC") : List.of();
        List<String> tradeoffs = List.of(
                "Maximizes raw batch/compute CPU throughput and avoids concurrent read/write barrier overhead.",
                "Performs stop-the-world young and full old-generation collections whose pause duration grows with"
                        + " live heap size, causing tail-latency spikes on interactive HTTP services.");
        List<String> compatibility = List.of(versionTargetNote(effectiveJava, javaExplicit)
                + " Supported across all standard HotSpot builds on Java 17+.");

        boolean latencySensitive = OBJECTIVE_LATENCY.equals(inputs.objective())
                || (inputs.latencySloMs() != null && inputs.latencySloMs() <= 100L);
        boolean singleCore = effectiveCores != null && effectiveCores <= 1.0;

        String status;
        String summary;
        if (effectiveJava < 17) {
            status = "CONDITIONAL";
            summary = "Target Java " + effectiveJava + " is below BootUI's Java 17+ baseline.";
            flags = List.of();
        } else if (budgetInfeasible) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Resolve the infeasible target memory budget first.";
        } else if (latencySensitive && !isCurrent) {
            status = "NOT_RECOMMENDED";
            flags = List.of();
            summary = "Not recommended for latency-sensitive HTTP objectives because full stop-the-world old-gen"
                    + " compactions violate tight p99/SLO targets.";
        } else if (isCurrent && (!signals.strongEvidence() || !signals.pauseProblemEstablished())) {
            status = "BASELINE";
            summary = "No reason to switch: Parallel GC pause durations remain acceptable for this workload.";
        } else if (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Works locally, but offers no development-loop benefit over G1 or Serial GC: local runs have"
                    + " no throughput target.";
        } else if (signals.strongEvidence()
                && OBJECTIVE_THROUGHPUT.equals(inputs.objective())
                && !singleCore
                && !latencySensitive
                && (signals.pauseProblemEstablished()
                        || signals.zgcStruggling()
                        || "ZGC".equals(currentFamily)
                        || "SHENANDOAH".equals(currentFamily)
                        || "SERIAL".equals(currentFamily))) {
            status = isCurrent ? "BASELINE" : "RECOMMENDED";
            summary = "Recommended to benchmark for batch, worker, or compute-bound throughput without strict"
                    + " tail-latency SLOs.";
        } else {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Use for batch or compute-bound workloads when maximum throughput matters more than"
                    + " stop-the-world tail-latency pauses.";
        }

        return new GcCandidateDto(
                "parallel",
                "Parallel GC",
                status,
                isCurrent,
                !isCurrent,
                signals.confidence(javaExplicit, true),
                flags,
                summary,
                tradeoffs,
                signals.evidenceSummary(),
                compatibility);
    }

    private GcCandidateDto buildSerialCandidate(
            int effectiveJava,
            boolean javaExplicit,
            String currentFamily,
            AdvisorInputs inputs,
            Double effectiveCores,
            Long feasibleMaxHeapBytes,
            EvidenceSignals signals,
            boolean budgetInfeasible) {
        boolean isCurrent = "SERIAL".equals(currentFamily);
        List<String> flags = effectiveJava >= 17 && !budgetInfeasible ? List.of("-XX:+UseSerialGC") : List.of();
        List<String> tradeoffs = List.of(
                "Lowest collector native-memory footprint and zero background GC threads.",
                "Single-threaded stop-the-world young and old collections do not scale across multiple CPU cores or"
                        + " heaps above a few hundred MiB.");
        List<String> compatibility = List.of(versionTargetNote(effectiveJava, javaExplicit)
                + " HotSpot ergonomically selects Serial GC in containers with < 2 processors or < ~1792 MiB RAM when"
                + " no collector flag is specified.");

        boolean tinyFootprintFit = (effectiveCores != null && effectiveCores <= 1.0)
                && (feasibleMaxHeapBytes == null || feasibleMaxHeapBytes <= 256L * MEBIBYTE);
        boolean latencyOrMultiCore = OBJECTIVE_LATENCY.equals(inputs.objective())
                || OBJECTIVE_THROUGHPUT.equals(inputs.objective())
                || (effectiveCores != null
                        && effectiveCores >= 2.0
                        && (feasibleMaxHeapBytes == null || feasibleMaxHeapBytes > 256L * MEBIBYTE));

        String status;
        String summary;
        if (effectiveJava < 17) {
            status = "CONDITIONAL";
            summary = "Target Java " + effectiveJava + " is below BootUI's Java 17+ baseline.";
            flags = List.of();
        } else if (budgetInfeasible) {
            status = isCurrent ? "BASELINE" : "CONDITIONAL";
            summary = "Resolve the infeasible target memory budget first.";
        } else if (isCurrent && tinyFootprintFit && !signals.pauseProblemEstablished()) {
            status = "BASELINE";
            summary = "No reason to switch: Serial GC fits this single-core, small-heap footprint.";
        } else if (signals.strongEvidence()
                && tinyFootprintFit
                && OBJECTIVE_FOOTPRINT.equals(inputs.objective())
                && !"SERIAL".equals(currentFamily)) {
            status = "RECOMMENDED";
            summary = "Recommended to benchmark for <= 1 vCPU micro-containers with <= 256 MiB heap budgets and"
                    + " modest request concurrency.";
        } else if (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = "Lightest choice for local development: no background GC threads and the smallest collector"
                    + " footprint, with short pauses while the local heap stays below a few hundred MiB.";
        } else if (latencyOrMultiCore && !isCurrent) {
            status = "NOT_RECOMMENDED";
            flags = List.of();
            summary = "Not recommended on multi-core or latency/throughput services because single-threaded STW"
                    + " collections underutilize CPUs and stall concurrent requests.";
        } else {
            status = isCurrent ? "BASELINE" : "VIABLE";
            summary = isCurrent && effectiveCores != null && effectiveCores >= 2.0
                    ? "Serial GC is currently active (often via small-container ergonomics); switch to G1 GC if"
                            + " multi-core request concurrency or pause times grow."
                    : "Use only in <= 1 vCPU micro-containers with <= 256 MiB heaps and low request concurrency.";
        }

        return new GcCandidateDto(
                "serial",
                "Serial GC",
                status,
                isCurrent,
                !isCurrent,
                signals.confidence(javaExplicit, true),
                flags,
                summary,
                tradeoffs,
                signals.evidenceSummary(),
                compatibility);
    }

    private ShenandoahAvailability checkShenandoahAvailability(LiveRuntimeFacts live, AdvisorInputs inputs) {
        if (inputs.targetJvmVendor() == null) {
            if (live.nativeImageCode() != null && !live.nativeImageCode().isBlank()) {
                return new ShenandoahAvailability(
                        VmOptionSupport.UNKNOWN,
                        "Running inside GraalVM Native Image without targetJvmVendor; specify targetJvmVendor (such as"
                                + " temurin or oracle) to verify Shenandoah GC availability for the target JVM.");
            }
            VmOptionSupport probed = vmOptionProbe.probe("UseShenandoahGC");
            if (probed == VmOptionSupport.SUPPORTED) {
                return new ShenandoahAvailability(
                        VmOptionSupport.SUPPORTED,
                        inputs.targetJavaVersion() == null
                                ? "Verified on the running JVM via HotSpotDiagnosticMXBean (UseShenandoahGC is"
                                        + " present)."
                                : "UseShenandoahGC is present on the running JVM ("
                                        + live.jvmVendor()
                                        + "); verify the target Java "
                                        + inputs.targetJavaVersion()
                                        + " image uses a Shenandoah-enabled OpenJDK distribution.");
            }
            if (probed == VmOptionSupport.UNSUPPORTED) {
                return new ShenandoahAvailability(
                        VmOptionSupport.UNSUPPORTED,
                        "Unsupported on the running JVM ("
                                + live.jvmVendor()
                                + " / "
                                + live.vmName()
                                + "): HotSpotDiagnosticMXBean reports UseShenandoahGC is absent (for example Oracle JDK"
                                + " builds omit Shenandoah). Specify targetJvmVendor (such as temurin or redhat) if"
                                + " deploying to a different OpenJDK distribution.");
            }
            return classifyVendorForShenandoah(live.jvmVendor(), false);
        }
        return classifyVendorForShenandoah(inputs.targetJvmVendor(), true);
    }

    private static ShenandoahAvailability classifyVendorForShenandoah(String vendor, boolean userSpecified) {
        Set<String> tokens = vendorTokens(vendor);
        String collapsed = collapseAlnum(vendor);
        if (tokens.contains("oracle")
                || tokens.contains("graal")
                || tokens.contains("graalvm")
                || collapsed.contains("oracle")
                || collapsed.contains("graal")) {
            return new ShenandoahAvailability(
                    VmOptionSupport.UNSUPPORTED,
                    "Target vendor '"
                            + vendor
                            + "' does not ship Shenandoah GC in standard Oracle JDK / GraalVM distributions; flags are"
                            + " omitted.");
        }
        boolean matched =
                collapsed.contains("redhat") || collapsed.contains("sapmachine") || collapsed.contains("dragonwell");
        if (!matched) {
            for (String token : tokens) {
                if (SHENANDOAH_VENDOR_TOKENS.contains(token)) {
                    matched = true;
                    break;
                }
            }
        }
        if (matched) {
            return new ShenandoahAvailability(
                    VmOptionSupport.SUPPORTED,
                    (userSpecified ? "Target vendor '" : "Observed vendor '")
                            + vendor
                            + "' ships Shenandoah GC in its standard 64-bit OpenJDK builds.");
        }
        return new ShenandoahAvailability(
                VmOptionSupport.UNKNOWN,
                "Shenandoah GC availability for vendor '"
                        + vendor
                        + "' cannot be verified from the vendor name alone; check `java -XX:+PrintFlagsFinal -version`"
                        + " for UseShenandoahGC on the target image.");
    }

    static boolean isNativeImageTarget(LiveRuntimeFacts live, AdvisorInputs inputs) {
        if (inputs.targetJvmVendor() != null) {
            String collapsed = collapseAlnum(inputs.targetJvmVendor());
            return collapsed.contains("nativeimage")
                    || collapsed.contains("graalvmnative")
                    || collapsed.contains("substratevm");
        }
        return live.nativeImageCode() != null
                && !live.nativeImageCode().isBlank()
                && inputs.targetJavaVersion() == null;
    }

    static boolean isOpenJ9Target(LiveRuntimeFacts live, AdvisorInputs inputs) {
        if (inputs.targetJvmVendor() != null) {
            Set<String> tokens = vendorTokens(inputs.targetJvmVendor());
            String collapsed = collapseAlnum(inputs.targetJvmVendor());
            return collapsed.contains("openj9")
                    || collapsed.contains("semeru")
                    || tokens.contains("j9")
                    || tokens.contains("ibm")
                    || collapsed.startsWith("ibm");
        }
        String vmLower = live.vmName().toLowerCase(Locale.ROOT);
        return vmLower.contains("openj9") || vmLower.contains("ibm j9");
    }

    private static Set<String> vendorTokens(String value) {
        if (value == null || value.isBlank()) {
            return Set.of();
        }
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String part : value.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    private static String collapseAlnum(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "");
    }

    private static Double resolveEffectiveCores(
            LiveRuntimeFacts live, AdvisorInputs inputs, JvmWorkloadEvidenceDto workload) {
        if (inputs.cpuCores() != null) {
            return inputs.cpuCores().doubleValue();
        }
        if (workload != null && workload.cgroupCpuQuotaCores() != null) {
            return Math.min(live.availableProcessors(), workload.cgroupCpuQuotaCores());
        }
        return live.availableProcessors() > 0 ? (double) live.availableProcessors() : null;
    }

    private static boolean hasZGenerationalFlag(List<String> rawArgs) {
        for (String arg : rawArgs) {
            if ("-XX:+ZGenerational".equals(arg) || "-XX:-ZGenerational".equals(arg)) {
                return true;
            }
        }
        return false;
    }

    private static String versionTargetNote(int effectiveJava, boolean explicit) {
        return explicit
                ? "Flags target user-specified Java " + effectiveJava + "."
                : "Flags target the running JVM's Java " + effectiveJava + " (targetJavaVersion was not specified).";
    }

    private static int statusRank(String status, boolean currentCollector) {
        return switch (status) {
            case "RECOMMENDED" -> 0;
            case "BASELINE" -> 1;
            case "VIABLE" -> currentCollector ? 1 : 2;
            case "CONDITIONAL" -> 3;
            case "NOT_RECOMMENDED" -> 4;
            case "UNSUPPORTED" -> 5;
            default -> 6;
        };
    }

    private record ShenandoahAvailability(VmOptionSupport support, String note) {}

    private record EvidenceSignals(
            boolean strongEvidence,
            boolean pauseProblemEstablished,
            boolean subTenMsSlo,
            boolean zgcStruggling,
            boolean tinySingleCoreContainer,
            boolean currentGenerational,
            Long liveSetBytes,
            String describePauses,
            List<String> evidenceSummary) {

        boolean liveSetExceedsHeadroom(Long feasibleMaxHeapBytes, double factor) {
            if (liveSetBytes == null
                    || liveSetBytes <= 0
                    || feasibleMaxHeapBytes == null
                    || feasibleMaxHeapBytes <= 0) {
                return false;
            }
            return liveSetBytes * factor > feasibleMaxHeapBytes;
        }

        String confidence(boolean targetJavaExplicit, boolean vendorVerified) {
            if (!vendorVerified) {
                return "Low";
            }
            if (strongEvidence && targetJavaExplicit) {
                return "Medium";
            }
            return "Low";
        }
    }

    private static EvidenceSignals analyzeEvidence(
            JvmWorkloadEvidenceDto workload,
            AdvisorInputs inputs,
            Double effectiveCores,
            Long feasibleMaxHeapBytes,
            Long liveSetBytes) {
        boolean steady = workload != null && workload.steadyStateReached();
        long requests = workload != null ? workload.steadyStateRequestCount() : 0L;
        boolean strong = steady && requests >= MIN_STEADY_REQUESTS_FOR_RECOMMENDATION;
        Long maxPause = workload != null ? workload.organicStwGcMaxMillis() : null;
        Long p95Pause = workload != null ? workload.organicStwGcP95Millis() : null;
        long stalls = workload != null ? workload.allocationStallCount() : 0L;
        Long throttledPeriods = workload != null ? workload.cgroupCpuThrottledPeriods() : null;
        Long totalPeriods = workload != null ? workload.cgroupCpuPeriods() : null;

        boolean subTenMsSlo = inputs.latencySloMs() != null && inputs.latencySloMs() <= 25L;
        long pauseThresholdMs = inputs.latencySloMs() != null ? Math.max(5L, inputs.latencySloMs() / 2L) : 50L;
        boolean pauseProblem = (maxPause != null && maxPause > pauseThresholdMs)
                || (p95Pause != null && p95Pause > Math.max(5L, pauseThresholdMs / 2L))
                || (inputs.latencySloMs() != null
                        && workload != null
                        && workload.requestLatencyP99Micros() != null
                        && workload.requestLatencyP99Micros() > inputs.latencySloMs() * 1_000L
                        && workload.gcOverlappingRequestCount() > 0);
        boolean zgcStruggling = stalls > 0
                || (throttledPeriods != null
                        && totalPeriods != null
                        && totalPeriods > 20
                        && throttledPeriods * 10L >= totalPeriods);
        boolean tinySingleCore = effectiveCores != null
                && effectiveCores <= 1.0
                && (feasibleMaxHeapBytes == null || feasibleMaxHeapBytes <= 256L * MEBIBYTE);

        List<String> summary = new ArrayList<>();
        if (!steady) {
            summary.add("Warmup window active ("
                    + requests
                    + "/"
                    + MIN_STEADY_REQUESTS_FOR_RECOMMENDATION
                    + " post-warmup HTTP requests); collector changes are not recommended until steady-state load is"
                    + " observed.");
        } else if (requests < MIN_STEADY_REQUESTS_FOR_RECOMMENDATION) {
            summary.add("Observed "
                    + requests
                    + "/"
                    + MIN_STEADY_REQUESTS_FOR_RECOMMENDATION
                    + " post-warmup HTTP requests and "
                    + workload.organicStwGcCount()
                    + " organic STW GC pause(s); run at least "
                    + MIN_STEADY_REQUESTS_FOR_RECOMMENDATION
                    + " requests for steady-state evidence.");
        } else {
            summary.add("Observed " + requests + " steady-state HTTP request(s) and " + workload.organicStwGcCount()
                    + " organic STW GC pause(s).");
        }
        if (maxPause != null) {
            summary.add("Max organic STW GC pause: " + maxPause + " ms"
                    + (p95Pause != null ? " (p95: " + p95Pause + " ms)." : "."));
        }
        if (stalls > 0) {
            summary.add("Observed " + stalls + " allocation-stall / evacuation-failure GC event(s).");
        }
        if (effectiveCores != null) {
            summary.add(String.format(Locale.ROOT, "Effective CPU budget: %.1f core(s).", effectiveCores));
        }
        if (inputs.objective() != null) {
            summary.add("Stated objective: " + inputs.objective()
                    + (inputs.latencySloMs() != null ? " (latency SLO " + inputs.latencySloMs() + " ms)" : "")
                    + (OBJECTIVE_DEVELOPMENT.equals(inputs.objective())
                            ? "; local development only, do not ship these flags."
                            : "."));
        } else {
            summary.add("Optimization objective was not specified (kept unknown rather than assumed).");
        }

        String pauseText = maxPause != null ? "max " + maxPause + " ms" : "none observed";
        boolean currentGen = workload != null && workload.generationalCollector();
        return new EvidenceSignals(
                strong,
                pauseProblem,
                subTenMsSlo,
                zgcStruggling,
                tinySingleCore,
                currentGen,
                liveSetBytes,
                pauseText,
                List.copyOf(summary));
    }
}
