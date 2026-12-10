package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.dto.OracleChangeDto;
import io.github.jdubois.bootui.core.dto.OracleMetricDto;
import io.github.jdubois.bootui.core.dto.OracleWaitEventDto;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bounded counter baselines per datasource and RAC instance number.
 *
 * <p>Gauges, unknown values, missing restart/PDB-open identities, and negative counter transitions never
 * produce deltas. Keying by {@code datasource + instanceNumber} preserves per-instance baselines when a RAC
 * SCAN pool alternates across cluster nodes.</p>
 */
final class OracleComparisons {

    private static final int MAX_INSTANCES_PER_SOURCE = 8;

    private static final Set<String> CUMULATIVE_METRICS = Set.of(
            "session logical reads",
            "physical reads",
            "db block changes",
            "consistent gets",
            "db block gets",
            "parse count (total)",
            "parse count (hard)",
            "parse count (failures)",
            "execute count",
            "session cursor cache hits",
            "user commits",
            "user rollbacks",
            "redo size",
            "sorts (memory)",
            "sorts (disk)",
            "logons cumulative",
            "enqueue waits",
            "enqueue timeouts",
            "enqueue deadlocks",
            "DB time",
            "DB CPU",
            "sql execute elapsed time",
            "parse time elapsed",
            "hard parse elapsed time",
            "PL/SQL execution elapsed time",
            "connection management call elapsed time",
            "failed parse elapsed time");

    private final Map<String, Map<String, Baseline>> byDatasource = new HashMap<>();

    ComparisonResult observe(String datasourceName, OracleCounterSample sample, int maxWaits) {
        if (datasourceName == null || sample == null || sample.observedAt() < sample.startedAt()) {
            return ComparisonResult.unchanged(sample == null ? List.of() : capWaits(sample.waitEvents(), maxWaits));
        }
        if (!sample.hasBaselineIdentity()) {
            return ComparisonResult.unchanged(capWaits(sample.waitEvents(), maxWaits));
        }

        Map<String, Baseline> instanceSlots =
                byDatasource.computeIfAbsent(datasourceName, ignored -> new LinkedHashMap<>());
        if (!instanceSlots.containsKey(sample.instanceNumber()) && instanceSlots.size() >= MAX_INSTANCES_PER_SOURCE) {
            String oldestKey = instanceSlots.keySet().iterator().next();
            instanceSlots.remove(oldestKey);
        }

        String identity = sample.serverIdentity();
        Baseline baseline = instanceSlots.get(sample.instanceNumber());
        long now = sample.observedAt();

        List<OracleMetricDto> allMetrics =
                new ArrayList<>(sample.vitalSigns().size() + sample.timeModel().size());
        allMetrics.addAll(sample.vitalSigns());
        allMetrics.addAll(sample.timeModel());

        boolean reset = baseline == null || !identity.equals(baseline.identity) || now <= baseline.lastObservedAt;
        if (!reset) {
            for (OracleMetricDto metric : allMetrics) {
                if (!CUMULATIVE_METRICS.contains(metric.id()) || metric.value() == null) {
                    continue;
                }
                String key = metric.scope() + "\u0000" + metric.id();
                Observation previous = baseline.metrics.get(key);
                if (previous != null && new BigInteger(metric.value()).compareTo(previous.value) < 0) {
                    reset = true;
                    break;
                }
            }
        }
        if (!reset) {
            for (OracleWaitEventDto wait : sample.waitEvents()) {
                if (wait.totalWaits() == null) {
                    continue;
                }
                WaitObservation previous = baseline.waits.get(wait.scope() + "\u0000" + wait.event());
                if (previous != null && new BigInteger(wait.totalWaits()).compareTo(previous.waits) < 0) {
                    reset = true;
                    break;
                }
            }
        }

        if (reset) {
            baseline = new Baseline(identity, now);
            instanceSlots.put(sample.instanceNumber(), baseline);
        }

        List<OracleChangeDto> changes = new ArrayList<>();
        for (OracleMetricDto metric : allMetrics) {
            if (!CUMULATIVE_METRICS.contains(metric.id()) || metric.value() == null) {
                continue;
            }
            BigInteger current = new BigInteger(metric.value());
            String key = metric.scope() + "\u0000" + metric.id();
            Observation previous = baseline.metrics.get(key);
            if (previous != null && now > previous.observedAt) {
                changes.add(new OracleChangeDto(
                        metric.id(),
                        metric.scope(),
                        metric.unit(),
                        current.subtract(previous.value).toString(),
                        previous.observedAt,
                        now,
                        "Same instance, startup time, and container open time with non-decreasing counters."));
            }
            baseline.metrics.put(key, new Observation(current, now));
        }

        List<OracleWaitEventDto> enrichedWaits =
                new ArrayList<>(sample.waitEvents().size());
        for (OracleWaitEventDto wait : sample.waitEvents()) {
            String deltaWaits = null;
            Double deltaMs = null;
            if (wait.totalWaits() != null) {
                BigInteger currentWaits = new BigInteger(wait.totalWaits());
                BigDecimal currentMs = wait.timeWaitedMs() == null ? null : BigDecimal.valueOf(wait.timeWaitedMs());
                String key = wait.scope() + "\u0000" + wait.event();
                WaitObservation previous = baseline.waits.get(key);
                if (previous != null && now > previous.observedAt) {
                    deltaWaits = currentWaits.subtract(previous.waits).toString();
                    if (currentMs != null && previous.timeWaitedMs != null) {
                        BigDecimal diff = currentMs.subtract(previous.timeWaitedMs);
                        if (diff.signum() >= 0) {
                            deltaMs = diff.doubleValue();
                        }
                    }
                }
                baseline.waits.put(key, new WaitObservation(currentWaits, currentMs, now));
            }
            enrichedWaits.add(new OracleWaitEventDto(
                    wait.waitClass(),
                    wait.event(),
                    wait.scope(),
                    wait.totalWaits(),
                    wait.totalTimeouts(),
                    wait.timeWaitedMs(),
                    wait.averageWaitMs(),
                    deltaWaits,
                    deltaMs));
        }
        baseline.lastObservedAt = now;
        return new ComparisonResult(List.copyOf(changes), capWaits(enrichedWaits, maxWaits));
    }

    private static List<OracleWaitEventDto> capWaits(List<OracleWaitEventDto> waits, int maxWaits) {
        return waits.size() <= maxWaits ? List.copyOf(waits) : List.copyOf(waits.subList(0, maxWaits));
    }

    void retain(Set<String> datasourceNames) {
        byDatasource.keySet().retainAll(datasourceNames);
    }

    void clear() {
        byDatasource.clear();
    }

    record ComparisonResult(List<OracleChangeDto> changes, List<OracleWaitEventDto> waitEvents) {
        static ComparisonResult unchanged(List<OracleWaitEventDto> waitEvents) {
            return new ComparisonResult(List.of(), waitEvents);
        }
    }

    private static final class Baseline {
        final String identity;
        long lastObservedAt;
        final Map<String, Observation> metrics = new HashMap<>();
        final Map<String, WaitObservation> waits = new HashMap<>();

        Baseline(String identity, long lastObservedAt) {
            this.identity = identity;
            this.lastObservedAt = lastObservedAt;
        }
    }

    private record Observation(BigInteger value, long observedAt) {}

    private record WaitObservation(BigInteger waits, BigDecimal timeWaitedMs, long observedAt) {}
}
