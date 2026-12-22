package io.github.jdubois.bootui.engine.build;

import io.github.jdubois.bootui.core.dto.MavenBuildReport.Module;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Parallelism;
import io.github.jdubois.bootui.core.dto.MavenBuildReport.Period;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;
import java.util.TreeMap;

/** Module occupancy, not CPU use. The reactor graph must already be complete and acyclic. */
final class MavenParallelism {
    private MavenParallelism() {}

    private static final class Change {
        int active;
        int ready;
    }

    static Parallelism measure(Map<String, Module> modules, int capacity, long duration, boolean chain) {
        var changes = new TreeMap<Long, Change>();
        long first = modules.values().stream().mapToLong(Module::startMs).min().orElseThrow();
        for (Module module : modules.values()) {
            long start = module.startMs();
            long end = start + module.durationMs();
            if (!module.status().equals("SUCCESS")
                    || end > duration
                    || module.name().equals("unknown")) return null;
            long ready = first;
            for (String dependency : module.dependencies()) {
                Module upstream = modules.get(dependency);
                ready = Math.max(ready, upstream.startMs() + upstream.durationMs());
            }
            if (ready > start) return null;
            // Apply all changes at a timestamp together: adjacent intervals never overlap.
            Change beginning = changes.computeIfAbsent(start, ignored -> new Change());
            beginning.active++;
            changes.computeIfAbsent(end, ignored -> new Change()).active--;
            if (module.durationMs() > 0 && ready < start) {
                changes.computeIfAbsent(ready, ignored -> new Change()).ready++;
                beginning.ready--;
            }
        }
        long span = changes.lastKey() - first;
        if (span == 0) return null;
        var periods = new ArrayList<Period>();
        int active = 0;
        int ready = 0;
        int peak = 0;
        long busy = 0;
        long readyWhileFull = 0;
        long underfilled = 0;
        long previous = first;
        long lastFullEnd = first;
        for (var entry : changes.entrySet()) {
            long now = entry.getKey();
            long elapsed = now - previous;
            busy += active * elapsed;
            if (active == capacity) {
                if (ready > 0) readyWhileFull += elapsed;
                lastFullEnd = now;
            } else {
                underfilled += elapsed;
            }
            active += entry.getValue().active;
            ready += entry.getValue().ready;
            if (active > capacity) return null;
            peak = Math.max(peak, active);
            if ((active == capacity || now == changes.lastKey()) && lastFullEnd < now) {
                periods.add(new Period(lastFullEnd, now - lastFullEnd));
            }
            previous = now;
        }
        double average = (double) busy / span;
        var longest = periods.stream()
                .sorted(Comparator.comparingLong(Period::durationMs).reversed())
                .limit(10)
                .sorted(Comparator.comparingLong(Period::startMs))
                .toList();
        return new Parallelism(
                capacity,
                peak,
                average,
                average * 100 / capacity,
                readyWhileFull,
                underfilled,
                periods.size(),
                longest,
                guidance(modules.size(), chain, readyWhileFull));
    }

    private static String guidance(int projects, boolean chain, long readyWhileFull) {
        if (projects == 1) return "Only one module ran. More Maven workers cannot split its work.";
        if (chain) return "The modules form one dependency chain. More workers cannot run them in parallel.";
        if (readyWhileFull > 0) {
            return "Try more workers with the same goals and cache settings, then compare elapsed time and test counts.";
        }
        return "No independent work was waiting while all slots were occupied. Check the critical path before adding workers.";
    }
}
