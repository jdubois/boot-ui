package io.github.jdubois.bootui.engine.build;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.MavenBuildReport;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Build;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Cache;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Download;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.DownloadSummary;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Execution;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Module;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Tests;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads only bounded, structured observations. Maven logs, command lines and report XML are never served. */
final class MavenBuildHistory {
    private static final int MAX_BYTES = 1_050_000;
    private static final Pattern FILE = Pattern.compile("[0-9]{13}-[0-9a-f-]{36}\\.events");
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:+-]{1,120}");
    private static final SecretMasker MASKER = new SecretMasker();
    private final Map<String, String> aliases = new HashMap<>();
    private static final Set<String> STATES = Set.of("RUNNING", "SUCCESS", "FAILED", "SKIPPED", "INTERRUPTED");

    private MavenBuildHistory() {}

    static MavenBuildReport read(Path directory) {
        if (directory == null) {
            return new MavenBuildReport(false, "No local Maven project was detected.", List.of());
        }
        List<Build> builds = new ArrayList<>();
        int ignored = 0;
        try {
            if (!Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    return new MavenBuildReport(false, "The build history directory is unavailable.", List.of());
                }
                List<Path> paths;
                try (var files = Files.list(directory)) {
                    paths = files.limit(128)
                            .filter(path ->
                                    FILE.matcher(path.getFileName().toString()).matches())
                            .sorted(Comparator.reverseOrder())
                            .limit(10)
                            .toList();
                }
                for (Path path : paths) {
                    try {
                        builds.add(new MavenBuildHistory().readBuild(path));
                    } catch (IOException | IllegalArgumentException malformed) {
                        ignored++;
                    }
                }
            }
        } catch (IOException | java.io.UncheckedIOException failure) {
            return new MavenBuildReport(false, "Cannot read local Maven build history.", List.of());
        }
        String message = ignored > 0
                ? "Some build records were incomplete or unreadable. Check file permissions and record a fresh build."
                : null;
        return new MavenBuildReport(true, message, builds);
    }

    private Build readBuild(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_BYTES) {
            throw new IOException("Invalid observation file");
        }
        String text;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("Observation too large");
            text = new String(bytes, StandardCharsets.UTF_8);
        }
        // Ignore an append still in progress, not a malformed completed event.
        int end = text.lastIndexOf('\n');
        if (end < 0) throw new IOException("Missing build header");
        var lines = text.substring(0, end + 1).lines().iterator();
        String[] header = fields(lines.next(), 5);
        if (!header[0].equals("START")) throw new IOException("Missing build header");
        long started = number(header[1]);
        long pid = number(header[2]);
        long processStart = number(header[3]);
        List<String> goals = identifiers(header[4]);
        long duration = Math.max(0, System.currentTimeMillis() - started);
        String status = "RUNNING";
        String maven = null;
        String java = null;
        Map<String, Module> modules = new LinkedHashMap<>();
        List<Execution> executions = new ArrayList<>();
        Map<List<String>, Integer> pending = new HashMap<>();
        List<Download> downloads = new ArrayList<>();
        int attempts = 0;
        int failed = 0;
        int mirrored = 0;
        int rateLimited = 0;
        boolean hasDownloadEvidence = false;
        Map<String, Cache> cache = new LinkedHashMap<>();
        Set<String> notes = new LinkedHashSet<>();
        Tests tests = null;
        Integer workers = null;
        int projects = 0;
        int capacity = 0;
        boolean incompleteGraph = false;
        boolean cacheReportUnavailable = false;
        int read = 0;
        while (lines.hasNext()) {
            String line = lines.next();
            if (++read > 20000 || line.length() > 16_384) throw new IOException("Observation exceeds limits");
            if (line.isBlank()) continue;
            String[] f = line.split("\t", -1);
            switch (f[0]) {
                case "ENV" -> {
                    require(f, 3);
                    maven = identifier(f[1]);
                    java = identifier(f[2]);
                }
                case "REACTOR" -> {
                    require(f, 4);
                    if (workers != null) throw new IOException("Duplicate reactor metadata");
                    workers = (int) count(f[1]);
                    projects = (int) count(f[2]);
                    if (workers == 0 || projects == 0) throw new IOException("Invalid reactor size");
                    capacity = switch (f[3]) {
                        case "MULTI" -> Math.min(workers, projects);
                        case "SINGLE" -> 1;
                        case "OTHER" -> 0;
                        default -> throw new IOException("Unknown reactor mode");
                    };
                }
                case "MODULE" -> {
                    require(f, 6);
                    String name = identifier(f[1]);
                    if (modules.size() < 256 || modules.containsKey(name)) {
                        var module = new Module(name, number(f[2]), number(f[3]), state(f[4]), identifiers(f[5]));
                        var previous = modules.put(name, module);
                        if (previous != null
                                && (!previous.status().equals("RUNNING")
                                        || module.status().equals("RUNNING")
                                        || module.startMs() != previous.startMs())) {
                            incompleteGraph = true;
                            notes.add("Repeated module identifiers make the reactor timeline ambiguous.");
                        }
                    } else {
                        incompleteGraph = true;
                        notes.add("Only the first 256 modules are shown.");
                    }
                }
                case "GOAL" -> {
                    require(f, 7);
                    List<String> key = List.of(identifier(f[1]), identifier(f[2]), identifier(f[3]), f[4]);
                    var execution =
                            new Execution(key.get(0), key.get(1), key.get(2), number(f[4]), number(f[5]), state(f[6]));
                    boolean running = "RUNNING".equals(execution.status());
                    Integer index = running ? null : pending.remove(key);
                    if (index != null) {
                        executions.set(index, execution);
                    } else if (executions.size() < 1000) {
                        if (running) pending.put(key, executions.size());
                        executions.add(execution);
                    } else notes.add("Only the first 1,000 goal executions are shown.");
                }
                case "DOWNLOAD" -> {
                    Download download = download(f);
                    hasDownloadEvidence |= f.length == 7;
                    attempts++;
                    if ("FAILED".equals(download.status())) failed++;
                    if (Boolean.TRUE.equals(download.mirrorObserved())) mirrored++;
                    if ("HTTP_429".equals(download.failureReason())) rateLimited++;
                    if (downloads.size() < 250) downloads.add(download);
                    else notes.add("Only the first 250 dependency downloads are shown.");
                }
                case "TESTS" -> {
                    require(f, 5);
                    Tests previous = tests == null ? new Tests(0, 0, 0, 0) : tests;
                    tests = new Tests(
                            previous.run() + count(f[1]),
                            previous.failed() + count(f[2]),
                            previous.errors() + count(f[3]),
                            previous.skipped() + count(f[4]));
                }
                case "CACHE" -> {
                    require(f, 4);
                    if (!Set.of("HIT", "MISS", "PARTIAL").contains(f[2])) throw new IOException("Invalid cache state");
                    if (cache.size() < 256)
                        cache.put(identifier(f[1]), new Cache(identifier(f[1]), f[2], identifier(f[3])));
                }
                case "LIMIT" -> {
                    require(f, 2);
                    if (Set.of("UPSTREAM", "EVENTS", "FILE_SIZE", "OBSERVER_ERROR")
                            .contains(f[1])) incompleteGraph = true;
                    switch (f[1]) {
                        case "TEST_REPORTS" ->
                            notes.add("Some events could not be recorded; test totals may be incomplete.");
                        case "CACHE_REPORT" -> {
                            cacheReportUnavailable = true;
                            notes.add(
                                    "Some events could not be recorded; BootUI could not read Maven's final cache report.");
                        }
                        default -> notes.add("Some events could not be recorded; totals may be incomplete.");
                    }
                }
                case "END" -> {
                    require(f, 3);
                    status = state(f[1]);
                    duration = number(f[2]);
                }
                default -> throw new IOException("Unknown Maven event");
            }
        }
        if (status.equals("RUNNING") && !MavenWorkspace.sameProcess(pid, processStart)) {
            status = "INTERRUPTED";
            duration = Math.max(
                    0,
                    Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() - started);
        }
        if (maven == null)
            notes.add("No Maven session metadata was received. The build may have stopped before project discovery.");
        if (tests == null)
            notes.add("No fresh test totals were observed. This does not prove tests ran or were cached.");
        if (cache.isEmpty() && !cacheReportUnavailable && !status.equals("RUNNING"))
            notes.add("No cache decisions were reported. Skipped work is not a cache hit.");
        boolean launch = goals.stream().anyMatch(goal -> goal.equals("spring-boot:run") || goal.equals("quarkus:dev"));
        if (launch) {
            notes.add("This launch includes application uptime. Compare build-only goals separately.");
        }
        List<String> critical = status.equals("RUNNING") || status.equals("INTERRUPTED") || incompleteGraph
                ? List.of()
                : criticalPath(modules);
        if (!modules.isEmpty() && critical.isEmpty()) notes.add("A complete reactor dependency path is unavailable.");
        MavenBuildReport.Parallelism parallelism = null;
        if (workers != null && status.equals("SUCCESS") && !launch) {
            if (capacity == 0) {
                notes.add("Worker utilization requires lifecycle phases with a standard Maven builder.");
            } else if (modules.size() == projects && !critical.isEmpty()) {
                parallelism = MavenParallelism.measure(modules, capacity, duration, critical.size() == projects);
            }
            if (capacity > 0 && parallelism == null) {
                notes.add("Worker utilization needs complete, consistent module timings and dependencies.");
            }
        }
        return new Build(
                path.getFileName().toString().replace(".events", ""),
                started,
                duration,
                status,
                maven,
                java,
                goals,
                List.copyOf(modules.values()),
                executions,
                critical,
                downloads,
                new DownloadSummary(
                        attempts,
                        failed,
                        hasDownloadEvidence ? mirrored : null,
                        hasDownloadEvidence ? rateLimited : null),
                List.copyOf(cache.values()),
                tests,
                List.copyOf(notes),
                workers,
                parallelism);
    }

    private Download download(String[] fields) throws IOException {
        // Five-field recordings predate mirror and transport evidence.
        boolean legacy = fields.length == 5;
        if (!legacy) require(fields, 7);
        String status = fields[4];
        if (!"SUCCESS".equals(status) && !"FAILED".equals(status)) throw new IOException("Invalid download status");
        Boolean mirror =
                switch (legacy ? "UNKNOWN" : fields[5]) {
                    case "MIRROR" -> true;
                    case "NOT_REPORTED" -> false;
                    case "UNKNOWN" -> null;
                    default -> throw new IOException("Invalid mirror evidence");
                };
        String reason = null;
        if ("FAILED".equals(status)) {
            reason = legacy ? "UNKNOWN" : fields[6];
            if (!Set.of("HTTP_429", "NOT_FOUND", "UNKNOWN").contains(reason))
                throw new IOException("Invalid download failure");
        } else if (!legacy && !"NONE".equals(fields[6])) {
            throw new IOException("Unexpected download failure");
        }
        return new Download(identifier(fields[1]), number(fields[2]), number(fields[3]), status, mirror, reason);
    }

    private static String[] fields(String line, int size) throws IOException {
        String[] fields = line.split("\t", -1);
        require(fields, size);
        return fields;
    }

    private static void require(String[] fields, int size) throws IOException {
        if (fields.length != size) throw new IOException("Incorrect field count");
    }

    private static long number(String text) throws IOException {
        long value = Long.parseLong(text);
        if (value < 0 || value > 9_007_199_254_740_991L) throw new IOException("Invalid measurement");
        return value;
    }

    private static long count(String text) throws IOException {
        long value = number(text);
        if (value > Integer.MAX_VALUE) throw new IOException("Invalid test count");
        return value;
    }

    private static String state(String value) throws IOException {
        if (!STATES.contains(value)) throw new IOException("Unknown status");
        return value;
    }

    private String identifier(String value) throws IOException {
        if (!ID.matcher(value).matches()) throw new IOException("Invalid Maven identifier");
        return MASKER.shouldMask(value, value)
                ? aliases.computeIfAbsent(value, ignored -> "[redacted " + (aliases.size() + 1) + "]")
                : value;
    }

    private List<String> identifiers(String text) throws IOException {
        if (text.isEmpty()) return List.of();
        String[] parts = text.split(",", -1);
        if (parts.length > 256) throw new IOException("Too many identifiers");
        List<String> result = new ArrayList<>(parts.length);
        for (String part : parts) result.add(identifier(part));
        return List.copyOf(result);
    }

    private record Chain(long duration, List<String> path) {}

    // Longest observed dependency chain, not the sum of parallel reactor times.
    static List<String> criticalPath(Map<String, Module> modules) {
        Map<String, Chain> paths = new HashMap<>();
        Chain longest = new Chain(0, List.of());
        while (paths.size() < modules.size()) {
            int before = paths.size();
            for (Module module : modules.values()) {
                if (paths.containsKey(module.name()) || !paths.keySet().containsAll(module.dependencies())) continue;
                if (module.status().equals("RUNNING") || module.status().equals("SKIPPED")) return List.of();
                Chain upstream = module.dependencies().stream()
                        .map(paths::get)
                        .max(Comparator.comparingLong(Chain::duration))
                        .orElse(new Chain(0, List.of()));
                List<String> path = new ArrayList<>(upstream.path);
                path.add(module.name());
                Chain current = new Chain(upstream.duration + module.durationMs(), path);
                paths.put(module.name(), current);
                if (longest.path.isEmpty() || current.duration > longest.duration) longest = current;
            }
            if (paths.size() == before) return List.of();
        }
        return longest.path;
    }
}
