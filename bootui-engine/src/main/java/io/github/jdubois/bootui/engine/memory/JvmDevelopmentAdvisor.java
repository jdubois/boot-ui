package io.github.jdubois.bootui.engine.memory;

import io.github.jdubois.bootui.core.dto.JvmDevelopmentAdviceDto;
import io.github.jdubois.bootui.core.dto.JvmWorkloadEvidenceDto;
import java.util.ArrayList;
import java.util.List;

/**
 * Local-development JVM suggestions for the {@code DEVELOPMENT} advisor objective.
 *
 * <p>Kept separate from {@link JvmGcAdvisor} candidates so these flags are never merged into production or Kubernetes
 * launch options. Reads only the advisor's already-captured runtime facts.</p>
 */
final class JvmDevelopmentAdvisor {

    static final String TIERED_C1 = "DEV-TIERED-C1";
    static final String CLASS_DATA_SHARING = "DEV-CDS";
    static final String HEAP_CAP = "DEV-HEAP-CAP";
    static final String WARM_RESTART = "DEV-WARM-RESTART";

    private static final long MEBIBYTE = 1024L * 1024L;
    private static final long MIN_HEAP_CAP_BYTES = 256L * MEBIBYTE;
    private static final long HEAP_CAP_STEP_BYTES = 64L * MEBIBYTE;

    private JvmDevelopmentAdvisor() {}

    static List<JvmDevelopmentAdviceDto> advise(
            JvmGcAdvisor.LiveRuntimeFacts live, JvmGcAdvisor.AdvisorInputs inputs, JvmWorkloadEvidenceDto workload) {
        if (inputs == null || !JvmGcAdvisor.OBJECTIVE_DEVELOPMENT.equals(inputs.objective())) {
            return List.of();
        }
        if (JvmGcAdvisor.isNativeImageTarget(live, inputs)) {
            return List.of();
        }
        List<String> arguments = live.rawInputArguments();
        boolean hotSpot = !JvmGcAdvisor.isOpenJ9Target(live, inputs);
        int javaVersion = inputs.targetJavaVersion() != null ? inputs.targetJavaVersion() : live.javaFeatureVersion();

        List<JvmDevelopmentAdviceDto> advice = new ArrayList<>();
        advice.add(new JvmDevelopmentAdviceDto(
                WARM_RESTART,
                "Restart the application, not the JVM",
                "Spring Boot DevTools restarts and Quarkus dev-mode live reloads keep the JVM, its compiled code, and"
                        + " loaded classes warm. Restart the JVM only to try or compare launch flags.",
                List.of(),
                false));
        if (hotSpot) {
            advice.add(new JvmDevelopmentAdviceDto(
                    TIERED_C1,
                    "Compile with the fast JIT tier only",
                    "Shortens start-up and lowers CPU use, at the cost of slower peak performance. IntelliJ IDEA"
                            + " adds it to Spring Boot run configurations. Never use it to measure production"
                            + " performance.",
                    List.of("-XX:TieredStopAtLevel=1"),
                    arguments.stream().anyMatch(arg -> arg.startsWith("-XX:TieredStopAtLevel="))));
            advice.add(classDataSharing(javaVersion, arguments));
        }
        JvmDevelopmentAdviceDto heapCap = heapCap(workload, arguments);
        if (heapCap != null) {
            advice.add(heapCap);
        }
        return List.copyOf(advice);
    }

    private static JvmDevelopmentAdviceDto classDataSharing(int javaVersion, List<String> arguments) {
        boolean applied = arguments.stream()
                .anyMatch(arg -> arg.equals("-XX:+AutoCreateSharedArchive")
                        || arg.startsWith("-XX:SharedArchiveFile=")
                        || arg.startsWith("-XX:AOTCache=")
                        || arg.startsWith("-XX:AOTCacheOutput="));
        if (javaVersion >= 19) {
            return new JvmDevelopmentAdviceDto(
                    CLASS_DATA_SHARING,
                    "Reuse loaded classes across JVM restarts",
                    "The JVM writes a class data archive on the first run and maps it on the next ones, regenerating"
                            + " it when the class path changes. It needs a class path of JAR files only: a class"
                            + " directory such as target/classes, as in IDE and mvn spring-boot:run launches, prevents"
                            + " the archive. "
                            + (javaVersion >= 25
                                    ? "A JDK AOT cache (-XX:AOTCacheOutput, then -XX:AOTCache) starts faster but must"
                                            + " be trained again after each dependency change."
                                    : "Keep the archive file out of version control."),
                    List.of("-XX:+AutoCreateSharedArchive", "-XX:SharedArchiveFile=target/app.jsa"),
                    applied);
        }
        return new JvmDevelopmentAdviceDto(
                CLASS_DATA_SHARING,
                "Reuse loaded classes across JVM restarts",
                "Run once with -XX:ArchiveClassesAtExit=target/app.jsa to create an archive, then start with the flag"
                        + " below. Recreate the archive when dependencies change. It needs a class path of JAR files"
                        + " only, not a class directory such as target/classes.",
                List.of("-XX:SharedArchiveFile=target/app.jsa"),
                applied);
    }

    private static JvmDevelopmentAdviceDto heapCap(JvmWorkloadEvidenceDto workload, List<String> arguments) {
        Long liveSet = workload != null ? workload.liveSetEstimateBytes() : null;
        if (liveSet == null || liveSet <= 0) {
            return null;
        }
        long target = Math.max(MIN_HEAP_CAP_BYTES, liveSet * 3);
        long rounded = ((target + HEAP_CAP_STEP_BYTES - 1) / HEAP_CAP_STEP_BYTES) * HEAP_CAP_STEP_BYTES;
        boolean applied = arguments.stream()
                .anyMatch(arg -> arg.startsWith("-Xmx")
                        || arg.startsWith("-XX:MaxHeapSize=")
                        || arg.startsWith("-XX:MaxRAMPercentage="));
        return new JvmDevelopmentAdviceDto(
                HEAP_CAP,
                "Cap the local heap",
                "Without a cap the JVM may grow up to a quarter of your machine's memory. About 3x the observed live"
                        + " set (" + (liveSet / MEBIBYTE) + " MiB) leaves the collector enough room.",
                List.of("-Xmx" + (rounded / MEBIBYTE) + "m"),
                applied);
    }
}
