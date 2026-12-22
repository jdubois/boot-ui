package io.github.jdubois.bootui.core.dto;

import java.util.List;

public record MavenBuildReport(boolean available, String message, List<Build> builds, MavenWorkspaceDto workspace) {
    public MavenBuildReport(boolean available, String message, List<Build> builds) {
        this(available, message, builds, null);
    }

    public MavenBuildReport {
        builds = DtoCollections.immutableCopy(builds);
    }

    public record Build(
            String id,
            long startedAt,
            long durationMs,
            String status,
            String mavenVersion,
            String javaVersion,
            List<String> goals,
            List<Module> modules,
            List<Execution> executions,
            List<String> criticalPath,
            List<Download> downloads,
            DownloadSummary downloadSummary,
            List<Cache> cache,
            Tests tests,
            List<String> limitations,
            Integer requestedWorkers,
            Parallelism parallelism) {
        public Build {
            goals = DtoCollections.immutableCopy(goals);
            modules = DtoCollections.immutableCopy(modules);
            executions = DtoCollections.immutableCopy(executions);
            criticalPath = DtoCollections.immutableCopy(criticalPath);
            downloads = DtoCollections.immutableCopy(downloads);
            cache = DtoCollections.immutableCopy(cache);
            limitations = DtoCollections.immutableCopy(limitations);
        }
    }

    public record Parallelism(
            int workerCapacity,
            int peakModules,
            double averageModules,
            double utilizationPercent,
            long readyWhileFullMs,
            long underfilledMs,
            int underfilledCount,
            List<Period> underfilledPeriods,
            String guidance) {
        public Parallelism {
            underfilledPeriods = DtoCollections.immutableCopy(underfilledPeriods);
        }
    }

    public record Period(long startMs, long durationMs) {}

    public record Module(String name, long startMs, long durationMs, String status, List<String> dependencies) {
        public Module {
            dependencies = DtoCollections.immutableCopy(dependencies);
        }
    }

    public record Execution(String module, String plugin, String goal, long startMs, long durationMs, String status) {}

    public record Download(
            String artifact,
            long durationMs,
            long bytes,
            String status,
            Boolean mirrorObserved,
            String failureReason) {}

    public record DownloadSummary(int attempts, int failed, Integer mirrored, Integer rateLimited) {}

    public record Cache(String module, String status, String reason) {}

    public record Tests(long run, long failed, long errors, long skipped) {}
}
