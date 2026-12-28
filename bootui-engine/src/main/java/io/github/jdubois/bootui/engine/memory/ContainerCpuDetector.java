package io.github.jdubois.bootui.engine.memory;

import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import java.util.OptionalLong;

/**
 * Passive Linux cgroup v2 CPU quota and throttling detector ({@code cpu.max} and {@code cpu.stat}).
 *
 * <p>Walks the process leaf cgroup and its ancestor slices so an ancestor pod/slice quota is honored even when the
 * leaf cgroup reports {@code max}. On macOS, Windows, cgroup v1-only hosts, or unreadable procfs paths, every field
 * returns empty rather than {@code 0}.</p>
 */
public final class ContainerCpuDetector {

    private static final Path SELF_CGROUP_FILE = Path.of("/proc/self/cgroup");
    private static final Path SELF_MOUNTINFO_FILE = Path.of("/proc/self/mountinfo");
    private static final Path ROOT_CGROUP_DIR = Path.of("/sys/fs/cgroup");

    private final List<Path> hierarchyDirectories;

    ContainerCpuDetector(List<Path> hierarchyDirectories) {
        this.hierarchyDirectories = List.copyOf(hierarchyDirectories);
    }

    public static ContainerCpuDetector standard() {
        List<Path> dirs = new ArrayList<>(resolveV2Hierarchy(SELF_CGROUP_FILE, SELF_MOUNTINFO_FILE));
        if (!dirs.contains(ROOT_CGROUP_DIR)) {
            dirs.add(ROOT_CGROUP_DIR);
        }
        return new ContainerCpuDetector(dirs);
    }

    public static ContainerCpuDetector fromProcFiles(Path selfCgroupFile, Path selfMountinfoFile) {
        return new ContainerCpuDetector(resolveV2Hierarchy(selfCgroupFile, selfMountinfoFile));
    }

    public static ContainerCpuDetector fromDirectories(List<Path> directories) {
        return new ContainerCpuDetector(directories);
    }

    public static ContainerCpuDetector disabled() {
        return new ContainerCpuDetector(List.of());
    }

    public CgroupCpuSample detect() {
        if (hierarchyDirectories.isEmpty()) {
            return CgroupCpuSample.unavailable();
        }
        Path leaf = hierarchyDirectories.get(0);
        Path effectiveDir = null;
        double effectiveCores = Double.POSITIVE_INFINITY;
        long effectiveMillicores = -1L;

        for (Path dir : hierarchyDirectories) {
            OptionalDouble cores = readCpuQuotaCores(dir.resolve("cpu.max"));
            if (cores.isPresent() && cores.getAsDouble() < effectiveCores) {
                effectiveCores = cores.getAsDouble();
                effectiveMillicores = Math.max(1L, Math.round(effectiveCores * 1000.0));
                effectiveDir = dir;
            }
        }

        Path statSource = effectiveDir != null ? effectiveDir : leaf;
        CpuStat stat = readCpuStat(statSource.resolve("cpu.stat"));
        if (!stat.present() && !statSource.equals(leaf)) {
            stat = readCpuStat(leaf.resolve("cpu.stat"));
        }

        return new CgroupCpuSample(
                effectiveDir != null ? OptionalDouble.of(effectiveCores) : OptionalDouble.empty(),
                effectiveDir != null ? OptionalLong.of(effectiveMillicores) : OptionalLong.empty(),
                stat.periods(),
                stat.throttledPeriods(),
                stat.throttledMicros());
    }

    static OptionalDouble readCpuQuotaCores(Path cpuMaxFile) {
        if (cpuMaxFile == null || !Files.isRegularFile(cpuMaxFile)) {
            return OptionalDouble.empty();
        }
        try {
            return parseCpuMax(Files.readString(cpuMaxFile));
        } catch (IOException ex) {
            System.getLogger(ContainerCpuDetector.class.getName())
                    .log(Level.DEBUG, "Could not read cgroup cpu.max from " + cpuMaxFile, ex);
            return OptionalDouble.empty();
        }
    }

    static OptionalDouble parseCpuMax(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("max")) {
            return OptionalDouble.empty();
        }
        String[] parts = trimmed.split("\\s+");
        try {
            long quota = Long.parseLong(parts[0]);
            long period = parts.length > 1 ? Long.parseLong(parts[1]) : 100_000L;
            if (quota <= 0 || period <= 0) {
                return OptionalDouble.empty();
            }
            double cores = (double) quota / (double) period;
            return Double.isFinite(cores) && cores > 0.0 ? OptionalDouble.of(cores) : OptionalDouble.empty();
        } catch (NumberFormatException ex) {
            System.getLogger(ContainerCpuDetector.class.getName())
                    .log(Level.DEBUG, "Could not parse cgroup cpu.max '" + trimmed + "'", ex);
            return OptionalDouble.empty();
        }
    }

    private static CpuStat readCpuStat(Path cpuStatFile) {
        if (cpuStatFile == null || !Files.isRegularFile(cpuStatFile)) {
            return CpuStat.EMPTY;
        }
        OptionalLong periods = OptionalLong.empty();
        OptionalLong throttled = OptionalLong.empty();
        OptionalLong throttledUsec = OptionalLong.empty();
        try {
            for (String line : Files.readAllLines(cpuStatFile)) {
                String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                String[] parts = trimmed.split("\\s+", 2);
                if (parts.length != 2) {
                    continue;
                }
                OptionalLong parsed = parseNonNegative(parts[1]);
                switch (parts[0]) {
                    case "nr_periods" -> periods = parsed;
                    case "nr_throttled" -> throttled = parsed;
                    case "throttled_usec" -> throttledUsec = parsed;
                    default -> {}
                }
            }
        } catch (IOException ex) {
            System.getLogger(ContainerCpuDetector.class.getName())
                    .log(Level.DEBUG, "Could not read cgroup cpu.stat from " + cpuStatFile, ex);
            return CpuStat.EMPTY;
        }
        return new CpuStat(periods, throttled, throttledUsec);
    }

    private static OptionalLong parseNonNegative(String raw) {
        try {
            long value = Long.parseLong(raw.trim());
            return value >= 0 ? OptionalLong.of(value) : OptionalLong.empty();
        } catch (NumberFormatException ex) {
            return OptionalLong.empty();
        }
    }

    private static List<Path> resolveV2Hierarchy(Path selfCgroupFile, Path selfMountinfoFile) {
        if (!Files.isRegularFile(selfCgroupFile) || !Files.isRegularFile(selfMountinfoFile)) {
            return List.of();
        }
        try {
            String relPath = null;
            for (String line : Files.readAllLines(selfCgroupFile)) {
                String[] fields = line.split(":", 3);
                if (fields.length == 3 && fields[1].isEmpty()) {
                    relPath = unescapeProcPath(fields[2]);
                    break;
                }
            }
            if (relPath == null) {
                return List.of();
            }
            List<Path> collected = new ArrayList<>();
            for (String line : Files.readAllLines(selfMountinfoFile)) {
                int sep = line.indexOf(" - ");
                if (sep < 0) {
                    continue;
                }
                String[] before = line.substring(0, sep).split("\\s+");
                String[] after = line.substring(sep + 3).split("\\s+");
                if (before.length < 5 || after.length < 1 || !"cgroup2".equals(after[0])) {
                    continue;
                }
                Path root = Path.of(unescapeProcPath(before[3])).normalize();
                Path mountPoint = Path.of(unescapeProcPath(before[4])).normalize();
                Path procPath = Path.of(relPath).normalize();
                Path leaf = procPath.startsWith(root)
                        ? mountPoint.resolve(root.relativize(procPath)).normalize()
                        : mountPoint;
                if (!leaf.startsWith(mountPoint) || !Files.isDirectory(leaf)) {
                    continue;
                }
                Path current = leaf;
                while (current != null && current.startsWith(mountPoint)) {
                    if (!collected.contains(current)) {
                        collected.add(current);
                    }
                    if (current.equals(mountPoint)) {
                        break;
                    }
                    current = current.getParent();
                }
            }
            return List.copyOf(collected);
        } catch (NoSuchFileException ex) {
            return List.of();
        } catch (IOException ex) {
            System.getLogger(ContainerCpuDetector.class.getName())
                    .log(Level.DEBUG, "Could not resolve cgroup v2 CPU paths", ex);
        }
        return List.of();
    }

    private static String unescapeProcPath(String path) {
        return path.replace("\\040", " ")
                .replace("\\011", "\t")
                .replace("\\012", "\n")
                .replace("\\134", "\\");
    }

    private record CpuStat(OptionalLong periods, OptionalLong throttledPeriods, OptionalLong throttledMicros) {
        static final CpuStat EMPTY = new CpuStat(OptionalLong.empty(), OptionalLong.empty(), OptionalLong.empty());

        boolean present() {
            return periods.isPresent() || throttledPeriods.isPresent() || throttledMicros.isPresent();
        }
    }

    /** Sampled cgroup v2 CPU quota and throttling statistics. */
    public record CgroupCpuSample(
            OptionalDouble quotaCores,
            OptionalLong quotaMillicores,
            OptionalLong periods,
            OptionalLong throttledPeriods,
            OptionalLong throttledMicros) {

        public CgroupCpuSample {
            quotaCores = quotaCores == null ? OptionalDouble.empty() : quotaCores;
            quotaMillicores = quotaMillicores == null ? OptionalLong.empty() : quotaMillicores;
            periods = periods == null ? OptionalLong.empty() : periods;
            throttledPeriods = throttledPeriods == null ? OptionalLong.empty() : throttledPeriods;
            throttledMicros = throttledMicros == null ? OptionalLong.empty() : throttledMicros;
        }

        public static CgroupCpuSample unavailable() {
            return new CgroupCpuSample(
                    OptionalDouble.empty(),
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    OptionalLong.empty(),
                    OptionalLong.empty());
        }
    }
}
