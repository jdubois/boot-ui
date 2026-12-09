package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Launch-level JVM facts that affect start-up time, reported as derived values only: no JVM argument, command line,
 * or file path is included.
 *
 * <p>{@code launchKind} is {@code JAR}, {@code MAIN_CLASS}, or {@code UNKNOWN}. The last four fields are framework
 * facts and are {@code null} when the runtime does not know them.</p>
 */
public record StartupSignalsDto(
        int jdkFeatureVersion,
        String javaVendor,
        String launchKind,
        boolean nestedJarClassLoader,
        boolean aotCacheRequested,
        boolean sharedArchiveMapped,
        boolean bootUiAgentAttached,
        List<String> garbageCollectors,
        int availableProcessors,
        long maxHeapMb,
        long jvmStartTime,
        long uptimeMs,
        Boolean lazyInitialization,
        Boolean jspEngine,
        Boolean tldSkipPatternsConfigured,
        Long startupDurationMs) {

    public StartupSignalsDto {
        garbageCollectors = DtoCollections.immutableCopy(garbageCollectors);
    }
}
