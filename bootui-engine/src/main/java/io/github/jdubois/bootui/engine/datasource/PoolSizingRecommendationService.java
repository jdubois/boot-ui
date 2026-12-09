package io.github.jdubois.bootui.engine.datasource;

import io.github.jdubois.bootui.core.dto.PoolSizingConfigurationDto;
import io.github.jdubois.bootui.core.dto.PoolSizingFittedDto;
import io.github.jdubois.bootui.core.dto.PoolSizingObservedDto;
import io.github.jdubois.bootui.core.dto.PoolSizingRecommendationDto;
import io.github.jdubois.bootui.core.dto.PoolSizingReportDto;
import io.github.jdubois.bootui.core.dto.PoolSizingSimulatedDto;
import io.github.jdubois.bootui.engine.insights.InsightsSnapshot;
import io.github.jdubois.bootui.engine.insights.InsightsStack;
import io.github.jdubois.bootui.engine.insights.PoolDemand;
import io.github.jdubois.bootui.engine.insights.PoolFacts;
import io.github.jdubois.bootui.engine.insights.RuntimeInsightsService;
import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.JournalStatus;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.PoolConfigMapping;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Framework-neutral recommendation layer behind {@code GET /database-connection-pools/sizing}, MCP
 * {@code get_database_connection_pool_sizing}, and CLI {@code bootui db pool-sizing}.
 *
 * <p>Reuses {@link PoolDemand#measure(InsightsSnapshot)} directly so the browser and agent surfaces evaluate the exact
 * same sweep-line occupancy, {@code SQLState} failure classification, SQL-vs-non-SQL hold decomposition, USL fit, and
 * FIFO arrival replay without duplicating sizing math, while keeping {@link PoolDemand}'s {@code Observation} output
 * strictly factual and non-prescriptive.</p>
 */
public final class PoolSizingRecommendationService {

    public static final String STATUS_INSUFFICIENT_EVIDENCE = "INSUFFICIENT_EVIDENCE";
    public static final String STATUS_NO_RESIZE_NEEDED = "NO_RESIZE_NEEDED";
    public static final String STATUS_SHORTEN_HOLD_TIME_FIRST = "SHORTEN_HOLD_TIME_FIRST";
    public static final String STATUS_CANDIDATE_EXPERIMENT = "CANDIDATE_EXPERIMENT";

    public static final String FRAMEWORK_SPRING_BOOT = "spring-boot";
    public static final String FRAMEWORK_QUARKUS = "quarkus";

    private static final int MIN_SAMPLE_CHECKOUTS = 20;
    private static final String REPLAY_MODEL = "FIFO arrival trace replay";
    private static final String USL_MODEL = "Response-time Universal Scalability Law (USL)";
    private static final Pattern SAFE_PROPERTY_KEY = Pattern.compile("^[A-Za-z0-9_.\"\\[\\]-]+$");

    private final ConnectionPoolProvider provider;
    private final String framework;
    private final InsightsStack stack;
    private final RuntimeJournal journal;
    private final SqlTraceRecorder sqlTraceRecorder;
    private final Supplier<RouteTemplateResolver> routes;
    private final Predicate<String> panelEnabled;

    public PoolSizingRecommendationService(
            ConnectionPoolProvider provider,
            String framework,
            InsightsStack stack,
            RuntimeJournal journal,
            SqlTraceRecorder sqlTraceRecorder,
            Supplier<RouteTemplateResolver> routes,
            Predicate<String> panelEnabled) {
        this.provider = provider;
        this.framework = framework == null ? FRAMEWORK_SPRING_BOOT : framework;
        this.stack = stack;
        this.journal = journal;
        this.sqlTraceRecorder = sqlTraceRecorder;
        this.routes = routes;
        this.panelEnabled = panelEnabled == null ? panel -> true : panelEnabled;
    }

    /** Produces the passive, secret-free pool-sizing report across all configured pools. */
    public PoolSizingReportDto report() {
        boolean insightsAvailable =
                journal != null && journal.status().enabled() && safePanelEnabled(BootUiPanels.RUNTIME_INSIGHTS);
        if (provider == null) {
            return new PoolSizingReportDto(false, framework, insightsAvailable, 0, List.of());
        }
        List<ConnectionPoolInfo> rawPools;
        try {
            rawPools = provider.existingPools();
        } catch (RuntimeException ex) {
            rawPools = List.of();
        }
        if (rawPools == null || rawPools.isEmpty()) {
            return new PoolSizingReportDto(true, framework, insightsAvailable, 0, List.of());
        }

        List<ConnectionPoolInfo> sortedPools = rawPools.stream()
                .sorted(Comparator.comparing(ConnectionPoolInfo::poolName, Comparator.nullsLast(String::compareTo)))
                .toList();

        CaptureContext capture = evaluateCapture(sortedPools);
        PoolNameIndex nameIndex = PoolNameIndex.of(sortedPools);
        List<PoolSizingRecommendationDto> recommendations = new ArrayList<>(sortedPools.size());
        for (ConnectionPoolInfo pool : sortedPools) {
            recommendations.add(evaluatePool(pool, nameIndex, capture, insightsAvailable));
        }
        return new PoolSizingReportDto(
                true, framework, insightsAvailable, recommendations.size(), List.copyOf(recommendations));
    }

    private CaptureContext evaluateCapture(List<ConnectionPoolInfo> pools) {
        if (!safePanelEnabled(BootUiPanels.SQL_TRACE)) {
            return CaptureContext.inactive(
                    "Connection checkout evidence is hidden because bootui.panels.sql-trace.enabled=false.");
        }
        if (journal == null || !journal.status().enabled()) {
            return CaptureContext.inactive(
                    "The runtime journal is disabled (bootui.runtime-journal.enabled=false), so no connection checkouts"
                            + " are retained.");
        }
        if (!journal.records(JournalSource.CONNECTION)) {
            return CaptureContext.inactive("The runtime journal is not configured to retain the CONNECTION source.");
        }
        if (sqlTraceRecorder != null && !sqlTraceRecorder.isEnabled()) {
            return CaptureContext.inactive(
                    "SQL Trace DataSource wrapping is disabled (bootui.sql-trace.enabled=false), so JDBC checkouts are"
                            + " not observed.");
        }

        boolean pausedByLowFootprint = journal.paused();
        OpenConnectionLease.Snapshot openSnap =
                sqlTraceRecorder == null ? OpenConnectionLease.Snapshot.EMPTY : safeOpenSnapshot();
        Map<String, PoolFacts> factsByCanonical = indexPoolFacts(pools);
        InsightsSnapshot snapshot = RuntimeInsightsService.projectHotForPoolSizing(
                journal, routes, this::safePanelEnabled, stack, name -> lookupFacts(factsByCanonical, name), openSnap);
        JournalStatus status = snapshot.status();

        Map<String, PoolDemand.Measurement> measurements = PoolDemand.measure(snapshot);
        long evicted = status.evictedByCount() + status.evictedByBytes();
        boolean staleOrIncomplete =
                pausedByLowFootprint || evicted > 0L || status.droppedTotal() > 0L || openSnap.overflowed();

        List<String> captureDisclosures = new ArrayList<>();
        if (pausedByLowFootprint) {
            captureDisclosures.add(
                    "Low-footprint mode is currently holding runtime journal recording; figures reflect only events"
                            + " retained before suspension.");
        }
        if (evicted > 0L || status.droppedTotal() > 0L) {
            captureDisclosures.add("The runtime journal evicted "
                    + evicted
                    + " routine events and dropped "
                    + status.droppedTotal()
                    + " at admission; reserved timeout events survive longer than routine checkouts.");
        }
        if (openSnap.overflowed()) {
            captureDisclosures.add(
                    "In-flight open-connection tracking reached its 4,096-lease cap; active concurrency is a lower"
                            + " bound.");
        }
        var sqlScope = journal.sqlCaptureScope();
        boolean preparationOnlySql = sqlScope != null
                && !sqlScope.preparations().isEmpty()
                && sqlScope.executions().isEmpty();

        return new CaptureContext(
                !pausedByLowFootprint,
                pausedByLowFootprint ? "Low-footprint mode is currently pausing runtime journal capture." : null,
                pausedByLowFootprint,
                preparationOnlySql,
                openSnap.collectedUnclosed(),
                openSnap.collectedUnclosedByDataSource(),
                staleOrIncomplete,
                measurements,
                factsByCanonical,
                List.copyOf(captureDisclosures));
    }

    private PoolSizingRecommendationDto evaluatePool(
            ConnectionPoolInfo pool, PoolNameIndex nameIndex, CaptureContext capture, boolean insightsAvailable) {
        String beanName = pool.beanName();
        String poolName = pool.poolName();
        String canonical = nameIndex.resolveCanonical(pool, capture.measurements);
        Integer currentMax = pool.maximumPoolSize() > 0 ? pool.maximumPoolSize() : null;
        Integer currentMin = pool.minimumIdle() >= 0 ? pool.minimumIdle() : null;
        Long timeoutMs = pool.connectionTimeoutMs() != null && pool.connectionTimeoutMs() > 0L
                ? pool.connectionTimeoutMs()
                : null;
        boolean jdbcUrlKnown = pool.jdbcUrl() != null && !pool.jdbcUrl().isBlank();
        boolean coLocated = jdbcUrlKnown && ComparabilityFacts.isCoLocatedUrl(pool.jdbcUrl());

        PoolConfigMapping rawMapping = safeConfigMapping(pool);
        PoolDemand.Measurement m = canonical == null ? null : capture.measurements.get(canonical);
        boolean poolCaptureSupported = safeCheckoutCaptureSupported(pool);
        long poolUnclosed = resolvePoolUnclosed(canonical, nameIndex, capture);

        PoolSizingObservedDto observed = toObservedDto(capture, poolCaptureSupported, poolUnclosed, m);
        PoolSizingSimulatedDto simulated = toSimulatedDto(m);
        PoolSizingFittedDto fitted = toFittedDto(m, coLocated || !jdbcUrlKnown);
        String observationId = (insightsAvailable && m != null && m.observationPresent())
                ? RuntimeInsightsService.idOf(PoolDemand.KIND, m.canonicalDataSource())
                : null;

        List<String> limitations = buildLimitations(
                pool, currentMax, jdbcUrlKnown, coLocated, capture, poolCaptureSupported, poolUnclosed, m);
        Decision decision = decide(currentMax, jdbcUrlKnown, coLocated, capture, poolCaptureSupported, poolUnclosed, m);

        PoolSizingConfigurationDto configDto =
                buildConfigurationDto(rawMapping, decision, currentMin, pool.implementation());
        List<String> validationSteps =
                buildValidationSteps(decision, configDto, currentMin, pool.implementation(), capture);

        return new PoolSizingRecommendationDto(
                beanName,
                poolName,
                canonical != null
                        ? canonical
                        : PoolFacts.canonicalizeDataSourceName(beanName != null ? beanName : poolName),
                pool.implementation(),
                currentMax,
                currentMin,
                timeoutMs,
                decision.status,
                decision.candidateMax,
                decision.rangeMin,
                decision.rangeMax,
                decision.lowerBound,
                decision.headline,
                decision.explanation,
                observationId,
                observed,
                simulated,
                fitted,
                configDto,
                limitations,
                validationSteps);
    }

    private Decision decide(
            Integer currentMax,
            boolean jdbcUrlKnown,
            boolean coLocated,
            CaptureContext capture,
            boolean poolCaptureSupported,
            long poolUnclosed,
            PoolDemand.Measurement m) {
        String maxLabel = currentMax == null ? "unknown" : Integer.toString(currentMax);

        if (capture.pausedByLowFootprint) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + maxLabel + " · Insufficient live evidence (capture paused).",
                    "Low-footprint mode is currently holding runtime journal recording, so retained checkout counts may"
                            + " be stale; resume recording and exercise representative traffic before evaluating pool"
                            + " size.");
        }

        if (!capture.captureActive) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + maxLabel + " · Insufficient evidence (capture inactive).",
                    capture.inactiveReason != null
                            ? capture.inactiveReason
                            : "JDBC checkout capture is not active, so BootUI cannot evaluate pool demand.");
        }

        if (!poolCaptureSupported && m == null) {
            String uninstrumentedReason = FRAMEWORK_QUARKUS.equals(framework)
                    ? "BootUI's Quarkus JDBC checkout instrumentation wraps only the unnamed default Agroal DataSource"
                            + " bean; checkouts on named @DataSource pools are not recorded."
                    : "BootUI's JDBC checkout instrumentation does not wrap this datasource, so connection checkouts"
                            + " are not recorded.";
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + maxLabel + " · Insufficient evidence (capture inactive).",
                    uninstrumentedReason);
        }

        if (currentMax == null) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: unknown · Insufficient evidence.",
                    "The pool's configured maximum size could not be read, so recorded checkouts cannot be compared"
                            + " against pool capacity.");
        }

        if (m == null) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + currentMax + " · Insufficient evidence (no checkouts recorded).",
                    "No JDBC checkouts were recorded for this datasource in the retained window; exercise"
                            + " representative traffic before evaluating pool size.");
        }

        long cleanAttempts = m.completedCheckouts() + m.inFlightCheckouts();
        long totalAttempts = cleanAttempts + m.poolTimeoutFailures() + m.connectionErrors() + m.unclassifiedFailures();
        long p99WaitMs = nanosToMillisCeil(m.p99QueueWaitNanos());
        Integer nonSqlPct = m.decomposedHeldNanos() > 0L
                ? (int) Math.round(100.0 * m.nonSqlHeldNanos() / m.decomposedHeldNanos())
                : null;
        boolean nonSqlDominant = m.decomposedHeldNanos() > 0L && m.nonSqlHeldNanos() > m.sqlHeldNanos();
        boolean provenNestedOverlap = m.sameThreadNestedOverlap();
        boolean unclosedLeak = poolUnclosed > 0L;
        boolean pressureObserved = m.poolTimeoutFailures() > 0
                || (m.sustainedQueuePressure() && m.sufficient() && cleanAttempts >= MIN_SAMPLE_CHECKOUTS);

        if (m.sustainedQueuePressure() && m.poolTimeoutFailures() == 0 && !pressureObserved) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: "
                            + currentMax
                            + " · Insufficient traffic sample ("
                            + cleanAttempts
                            + " of "
                            + MIN_SAMPLE_CHECKOUTS
                            + " checkouts).",
                    "Full-pool queueing wait reached "
                            + p99WaitMs
                            + " ms, but only "
                            + cleanAttempts
                            + " checkouts were recorded; collect at least "
                            + MIN_SAMPLE_CHECKOUTS
                            + " checkouts under steady load before proposing a pool-size change.");
        }

        PoolDemand.FittedUsl usl = m.fittedUsl();
        PoolDemand.SimulatedReplay replay = m.simulatedReplay();
        boolean conflictingRetrograde = pressureObserved
                && usl != null
                && usl.peakThroughputConnections() != null
                && (m.retrogradeDetected()
                        || (usl.kappaSignificantAt95()
                                && (usl.peakThroughputConnections() <= currentMax
                                        || (replay != null
                                                && (!replay.targetMet()
                                                        || replay.targetConnections()
                                                                > usl.peakThroughputConnections())))));

        if (pressureObserved && (nonSqlDominant || provenNestedOverlap || conflictingRetrograde || unclosedLeak)) {
            StringBuilder reason = new StringBuilder();
            if (m.poolTimeoutFailures() > 0) {
                reason.append("Measured ")
                        .append(m.poolTimeoutFailures())
                        .append(" acquisition ")
                        .append(m.poolTimeoutFailures() == 1 ? "timeout" : "timeouts")
                        .append(" at full capacity (")
                        .append(currentMax)
                        .append(")");
            } else {
                reason.append("Measured 99th-percentile full-pool queueing wait of ")
                        .append(p99WaitMs)
                        .append(" ms across ")
                        .append(totalAttempts)
                        .append(" checkouts");
            }
            if (unclosedLeak) {
                reason.append(", while ")
                        .append(poolUnclosed)
                        .append(" borrowed connections on this datasource were garbage-collected without close() — fix"
                                + " unclosed connection leaks before raising maximumPoolSize.");
            } else if (conflictingRetrograde && usl != null && usl.peakThroughputConnections() != null) {
                reason.append(", while the fitted USL curve (R²=")
                        .append(String.format(Locale.ROOT, "%.2f", usl.rSquared()))
                        .append(") estimates database contention peaks near ")
                        .append(usl.peakThroughputConnections())
                        .append(" connections — raising maximumPoolSize risks worsening server-side lease stretch.");
            } else if (nonSqlDominant && nonSqlPct != null) {
                String routeNote = m.topNonSqlHoldRoute() != null ? " (led by `" + m.topNonSqlHoldRoute() + "`)" : "";
                reason.append(", while connections spent ")
                        .append(nonSqlPct)
                        .append("% of SQL-qualified hold time outside SQL execution")
                        .append(routeNote)
                        .append(" — shorten transaction or remote-call hold time before raising maximumPoolSize.");
            } else {
                reason.append(", while at least one request acquired or awaited a second connection on the same worker"
                        + " thread while still holding an open connection — eliminate nested checkouts"
                        + " (`connections-per-request`) before growing the pool.");
            }
            return Decision.noCandidate(
                    STATUS_SHORTEN_HOLD_TIME_FIRST,
                    "Current maximum: " + currentMax + " · Shorten connection hold time before increasing capacity.",
                    reason.toString());
        }

        if (pressureObserved) {
            if (replay == null || !replay.targetMet()) {
                return Decision.noCandidate(
                        STATUS_INSUFFICIENT_EVIDENCE,
                        "Current maximum: " + currentMax + " · Insufficient evidence for a bounded candidate.",
                        "Checkout pressure occurred at capacity "
                                + currentMax
                                + ", and counterfactual FIFO arrival replay did not reach the 50 ms 99th-percentile"
                                + " queueing-wait target within its search ceiling"
                                + (replay == null ? "" : " (" + replay.targetConnections() + " connections)")
                                + "; inspect slow queries and hold times in Runtime Insights before raising pool"
                                + " capacity.");
            }
            if (replay.targetConnections() <= currentMax) {
                return Decision.noCandidate(
                        STATUS_INSUFFICIENT_EVIDENCE,
                        "Current maximum: " + currentMax + " · Insufficient evidence for a larger size.",
                        "Checkout pressure occurred at full capacity ("
                                + currentMax
                                + "), but counterfactual FIFO arrival replay at "
                                + currentMax
                                + " connections already kept 99% of queueing waits within "
                                + replay.targetQueueWaitP99Ms()
                                + " ms; inspect transient burst concurrency and hold times in Runtime Insights rather"
                                + " than manufacturing a larger pool size.");
            }
            int candidate = replay.targetConnections();
            boolean lowerBound = replay.lowerBound();
            Integer rangeMax = (usl != null
                            && usl.plateau99Connections() > candidate
                            && (!usl.kappaSignificantAt95()
                                    || usl.peakThroughputConnections() == null
                                    || usl.plateau99Connections() <= usl.peakThroughputConnections()))
                    ? usl.plateau99Connections()
                    : null;
            String candidatePhrase = (lowerBound ? "at least " : "") + candidate + " connections";
            StringBuilder exp = new StringBuilder();
            if (m.poolTimeoutFailures() > 0) {
                exp.append("Measured ")
                        .append(m.poolTimeoutFailures())
                        .append(" of ")
                        .append(totalAttempts)
                        .append(" checkouts timing out while all ")
                        .append(currentMax)
                        .append(" connections were in use; ");
            } else {
                exp.append("Measured 99th-percentile full-pool queueing wait of ")
                        .append(p99WaitMs)
                        .append(" ms at capacity ")
                        .append(currentMax)
                        .append("; ");
            }
            exp.append("simulated FIFO arrival replay estimated ")
                    .append(candidatePhrase)
                    .append(" to keep 99% of queueing waits under ")
                    .append(replay.targetQueueWaitP99Ms())
                    .append(" ms for this recorded workload.");
            return new Decision(
                    STATUS_CANDIDATE_EXPERIMENT,
                    candidate,
                    candidate,
                    rangeMax,
                    lowerBound,
                    "Current maximum: "
                            + currentMax
                            + " · Candidate experiment: "
                            + candidatePhrase
                            + " for this recorded workload.",
                    exp.toString());
        }

        if (m.retrogradeDetected() && usl != null && usl.peakThroughputConnections() != null) {
            int nStar = usl.peakThroughputConnections();
            if (coLocated || !jdbcUrlKnown) {
                String why = !jdbcUrlKnown
                        ? "the JDBC URL is unavailable so co-location with the JVM host could not be ruled out"
                        : "the JDBC URL targets loopback or a local container where shared host CPUs confound database"
                                + " coherency";
                return Decision.noCandidate(
                        STATUS_INSUFFICIENT_EVIDENCE,
                        "Current maximum: " + currentMax + " · Insufficient isolated database evidence.",
                        String.format(
                                Locale.ROOT,
                                "Mean lease time stretched from %.1f ms to %.1f ms (fitted USL peak at %d"
                                        + " connections, R²=%.2f), but %s; re-verify against an isolated database host"
                                        + " before shrinking maximumPoolSize.",
                                usl.leaseAtMinConcurrencyMs(),
                                usl.leaseAtMaxConcurrencyMs(),
                                nStar,
                                usl.rSquared(),
                                why));
            }
            if (nStar < currentMax) {
                int rangeMin = Math.min(nStar, Math.max(1, usl.diminishingReturnsConnections()));
                String rangePhrase =
                        rangeMin < nStar ? rangeMin + "–" + nStar + " connections" : nStar + " connections";
                String exp = String.format(
                        Locale.ROOT,
                        "Measured active connections reached %d of %d while mean lease time stretched from %.1f ms"
                                + " (concurrency %.1f) to %.1f ms (concurrency %.1f); the fitted USL curve (R²=%.2f)"
                                + " estimates throughput peaks near %d connections (diminishing returns from %d).",
                        m.peakActiveConnections(),
                        currentMax,
                        usl.leaseAtMinConcurrencyMs(),
                        usl.minConcurrency(),
                        usl.leaseAtMaxConcurrencyMs(),
                        usl.maxConcurrency(),
                        usl.rSquared(),
                        nStar,
                        rangeMin);
                return new Decision(
                        STATUS_CANDIDATE_EXPERIMENT,
                        nStar,
                        rangeMin,
                        nStar,
                        false,
                        "Current maximum: "
                                + currentMax
                                + " · Candidate experiment: "
                                + rangePhrase
                                + " for this recorded workload.",
                        exp);
            }
            return Decision.noCandidate(
                    STATUS_NO_RESIZE_NEEDED,
                    "Current maximum: " + currentMax + " · No resize needed under observed traffic.",
                    String.format(
                            Locale.ROOT,
                            "Lease time stretched across concurrency windows, and the fitted USL peak (%d"
                                    + " connections, R²=%.2f) is already at or above the current maximum (%d); no"
                                    + " pool resize is needed for this window.",
                            nStar,
                            usl.rSquared(),
                            currentMax));
        }

        if (m.unclassifiedFailures() > 0) {
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + currentMax + " · Insufficient evidence (unclassified checkout failures).",
                    "Recorded "
                            + m.unclassifiedFailures()
                            + " checkout "
                            + (m.unclassifiedFailures() == 1 ? "failure" : "failures")
                            + " that could not be attributed cleanly to pool exhaustion or a database connection"
                            + " SQLState; inspect Runtime Insights and Exceptions before changing pool size.");
        }

        if (cleanAttempts < MIN_SAMPLE_CHECKOUTS) {
            String extra = m.connectionErrors() > 0
                    ? " (" + m.connectionErrors()
                            + " database/network connection errors were excluded from pool-capacity sizing.)"
                    : "";
            return Decision.noCandidate(
                    STATUS_INSUFFICIENT_EVIDENCE,
                    "Current maximum: " + currentMax + " · Insufficient traffic sample (" + cleanAttempts + " of "
                            + MIN_SAMPLE_CHECKOUTS + " checkouts).",
                    "Only "
                            + cleanAttempts
                            + " successful or in-flight checkouts were recorded (peak "
                            + m.peakActiveConnections()
                            + " of "
                            + currentMax
                            + " active); record at least "
                            + MIN_SAMPLE_CHECKOUTS
                            + " checkouts under representative concurrency before drawing a sizing conclusion."
                            + extra);
        }

        String excludedConnErrors = m.connectionErrors() > 0
                ? " (" + m.connectionErrors() + " database/network connection errors were excluded from sizing.)"
                : "";
        return Decision.noCandidate(
                STATUS_NO_RESIZE_NEEDED,
                "Current maximum: " + currentMax + " · No resize needed under observed traffic.",
                "Across "
                        + cleanAttempts
                        + " recorded checkouts (peak "
                        + m.peakActiveConnections()
                        + " of "
                        + currentMax
                        + " active, 99th-percentile full-pool queueing wait "
                        + p99WaitMs
                        + " ms), no pool-exhaustion timeouts, sustained queueing, or retrograde lease stretch occurred."
                        + excludedConnErrors
                        + " Absence of contention in this local window does not prove the pool is sized for production"
                        + " peak load or justify shrinking unused capacity.");
    }

    private PoolSizingConfigurationDto buildConfigurationDto(
            PoolConfigMapping raw, Decision decision, Integer currentMin, String implementation) {
        PoolConfigMapping effective = raw != null
                ? raw
                : new PoolConfigMapping(
                        framework,
                        false,
                        null,
                        null,
                        "External configuration property mapping could not be verified for this datasource bean.",
                        defaultReloadRequirement());

        String rawKey =
                effective.propertyKey() == null ? null : effective.propertyKey().strip();
        boolean validKey = effective.mappingVerified()
                && rawKey != null
                && !rawKey.isEmpty()
                && SAFE_PROPERTY_KEY.matcher(rawKey).matches();
        String safeNote = sanitizeFreeText(effective.mappingNote());
        String safeReload = effective.reloadRequirement() != null
                ? sanitizeFreeText(effective.reloadRequirement())
                : defaultReloadRequirement();

        boolean belowMinimumIdle = STATUS_CANDIDATE_EXPERIMENT.equals(decision.status)
                && decision.candidateMax != null
                && currentMin != null
                && decision.candidateMax < currentMin;
        boolean agroalMinSizeBlocksSnippet = belowMinimumIdle && ConnectionPoolInfo.AGROAL.equals(implementation);

        if (agroalMinSizeBlocksSnippet) {
            String minNote = "Candidate maximum ("
                    + decision.candidateMax
                    + ") is below the pool's current minimum idle size ("
                    + currentMin
                    + "); BootUI omits a single-property snippet because Agroal requires `min-size <= max-size`.";
            safeNote = safeNote == null || safeNote.isBlank() ? minNote : safeNote + " " + minNote;
        } else if (belowMinimumIdle) {
            String minNote = "HikariCP clamps an unset `minimumIdle` to `maximumPoolSize` automatically; if"
                    + " `minimum-idle` was configured explicitly above "
                    + decision.candidateMax
                    + ", lower it alongside `maximum-pool-size`.";
            safeNote = safeNote == null || safeNote.isBlank() ? minNote : safeNote + " " + minNote;
        } else if (effective.mappingVerified() && !validKey) {
            safeNote = "External configuration property key could not be validated safely, so the snippet was omitted.";
        }

        String snippet = null;
        if (STATUS_CANDIDATE_EXPERIMENT.equals(decision.status)
                && decision.candidateMax != null
                && validKey
                && !agroalMinSizeBlocksSnippet) {
            String header = sanitizeHeaderComment(effective.headerComment());
            snippet = header + "\n" + rawKey + "=" + decision.candidateMax;
        }
        return new PoolSizingConfigurationDto(
                effective.framework() != null ? effective.framework() : framework,
                validKey,
                validKey ? rawKey : null,
                snippet,
                safeNote,
                safeReload);
    }

    private String sanitizeHeaderComment(String rawHeader) {
        if (rawHeader == null || rawHeader.isBlank()) {
            return "# " + framework + ": JDBC connection pool";
        }
        String singleLine = CredentialRedaction.redactMessage(rawHeader)
                .replace('\r', ' ')
                .replace('\n', ' ')
                .strip();
        if (singleLine.isEmpty()) {
            return "# " + framework + ": JDBC connection pool";
        }
        return singleLine.startsWith("#") ? singleLine : "# " + singleLine;
    }

    private static String sanitizeFreeText(String text) {
        if (text == null) {
            return null;
        }
        return CredentialRedaction.redactMessage(text);
    }

    private List<String> buildLimitations(
            ConnectionPoolInfo pool,
            Integer currentMax,
            boolean jdbcUrlKnown,
            boolean coLocated,
            CaptureContext capture,
            boolean poolCaptureSupported,
            long poolUnclosed,
            PoolDemand.Measurement m) {
        List<String> list = new ArrayList<>();
        list.add("Local development traffic may not match production concurrency, query mix, or network latency;"
                + " treat any candidate as a bounded experiment, not an unconditional production setting.");
        list.add("Check total connection budget across all application replicas, external poolers (such as PgBouncer),"
                + " and untraced borrowers against the database server's connection limit (`DB-POOL-002`).");
        list.addAll(capture.disclosures);
        if (poolUnclosed > 0L) {
            list.add(poolUnclosed
                    + " borrowed connections on this datasource were garbage-collected without close(), so physical"
                    + " pool occupancy may exceed logical leases.");
        } else if (capture.collectedUnclosed > 0L) {
            list.add(capture.collectedUnclosed
                    + " borrowed connections across another or unattributed datasource were garbage-collected without"
                    + " close().");
        }
        if (!poolCaptureSupported && m == null) {
            list.add("This datasource is not wrapped by BootUI's JDBC checkout proxy, so connection checkouts are not"
                    + " recorded for it.");
        } else if (FRAMEWORK_QUARKUS.equals(framework) && capture.preparationOnlySql && m == null) {
            list.add("Hibernate ORM on Quarkus acquires connections directly from Agroal outside the CDI DataSource"
                    + " proxy, so ORM-only workloads may record SQL preparation without JDBC checkout spans.");
        }
        if (!jdbcUrlKnown) {
            list.add("The pool's JDBC URL is unavailable, so database host co-location could not be checked.");
        } else if (coLocated) {
            list.add("The JDBC URL targets loopback or a local container, so the JVM and database share host CPUs.");
        }
        if (m != null) {
            if (m.maxConcurrentConnectionsPerRequest() >= 2 && !m.sameThreadNestedOverlap()) {
                list.add("Requests held up to "
                        + m.maxConcurrentConnectionsPerRequest()
                        + " connections simultaneously across concurrent threads (`connections-per-request`); verify"
                        + " whether that overlap is intentional parallel fan-out or cross-thread nesting before"
                        + " raising maximumPoolSize.");
            }
            if (m.connectionErrors() > 0 || m.unclassifiedFailures() > 0) {
                list.add("Excluded "
                        + m.connectionErrors()
                        + " database/network connection errors and "
                        + m.unclassifiedFailures()
                        + " unclassified checkout failures from pool-capacity sizing.");
            }
            if (m.gcPausedLeases() > 0L) {
                list.add(m.gcPausedLeases()
                        + " checkouts overlapped a stop-the-world GC pause and were excluded from USL fitting.");
            }
            if (m.simulatedReplay() != null) {
                list.add("FIFO arrival replay approximates "
                        + (pool.implementation() != null ? pool.implementation() : "pool")
                        + " handoff and treats timed-out or still-open checkouts as lower-bound demand.");
            }
        }
        if (currentMax != null && !pool.available() && pool.unavailableReason() != null) {
            list.add("Live pool MXBean/metrics snapshot is currently unavailable: "
                    + sanitizeFreeText(pool.unavailableReason()));
        }
        return List.copyOf(list);
    }

    private List<String> buildValidationSteps(
            Decision decision,
            PoolSizingConfigurationDto config,
            Integer currentMin,
            String implementation,
            CaptureContext capture) {
        List<String> steps = new ArrayList<>();
        if (capture.pausedByLowFootprint) {
            steps.add("Resume recording from low-footprint mode (`bootui low-footprint disable`) and exercise"
                    + " representative traffic before acting on retained figures.");
        }
        if (STATUS_SHORTEN_HOLD_TIME_FIRST.equals(decision.status)) {
            steps.add("Inspect `pool-demand`, `transaction-across-remote-call`, and `connections-per-request` in"
                    + " Runtime Insights to shorten transaction scope, fix unclosed leaks, or eliminate nested"
                    + " checkouts first.");
            steps.add("Re-run the same steady-state workload and re-check pool sizing before raising maximum pool"
                    + " capacity.");
            return List.copyOf(steps);
        }
        if (STATUS_CANDIDATE_EXPERIMENT.equals(decision.status) && decision.candidateMax != null) {
            steps.add("Verify `replicas * "
                    + decision.candidateMax
                    + "` stays safely below the database server's `max_connections` (`DB-POOL-002` in Database"
                    + " Advisor).");
            if (currentMin != null && decision.candidateMax < currentMin) {
                if (ConnectionPoolInfo.AGROAL.equals(implementation)) {
                    steps.add("Review `min-size` ("
                            + currentMin
                            + ") alongside the candidate maximum ("
                            + decision.candidateMax
                            + ") so `min-size` never exceeds `max-size`, and obtain user authorization before editing"
                            + " configuration.");
                } else {
                    steps.add("Propose updating maximum pool size"
                            + (config.propertyKey() != null
                                    ? " (`" + config.propertyKey() + "=" + decision.candidateMax + "`)"
                                    : "")
                            + ", lower any explicitly configured `minimum-idle` above "
                            + decision.candidateMax
                            + ", and obtain explicit user authorization before editing configuration files.");
                }
            } else {
                steps.add("Propose updating only maximum pool size"
                        + (config.propertyKey() != null
                                ? " (`" + config.propertyKey() + "=" + decision.candidateMax + "`)"
                                : "")
                        + " and obtain explicit user authorization before editing configuration files.");
            }
            steps.add(config.reloadRequirement());
            steps.add("Replay an equivalent steady-state workload and compare p99 checkout wait, SQL latency, and"
                    + " error rate against this baseline.");
            return List.copyOf(steps);
        }
        steps.add("Drive representative concurrent traffic against the application, then refresh Pool sizing or inspect"
                + " Runtime Insights.");
        steps.add("Keep maximum pool size unchanged unless qualified contention or server-side stretch evidence"
                + " justifies a controlled experiment.");
        return List.copyOf(steps);
    }

    private PoolSizingObservedDto toObservedDto(
            CaptureContext capture, boolean poolCaptureSupported, long poolUnclosed, PoolDemand.Measurement m) {
        boolean poolStale = capture.staleOrIncomplete || poolUnclosed > 0L;
        if (m == null) {
            return new PoolSizingObservedDto(
                    capture.captureActive && poolCaptureSupported,
                    poolStale,
                    0L,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0.0,
                    0,
                    0L,
                    null,
                    null,
                    null,
                    0);
        }
        Integer nonSqlPct = m.decomposedHeldNanos() > 0L
                ? (int) Math.round(100.0 * m.nonSqlHeldNanos() / m.decomposedHeldNanos())
                : null;
        Integer outPct = m.decomposedHeldNanos() > 0L
                ? (int) Math.round(100.0 * m.outboundHeldNanos() / m.decomposedHeldNanos())
                : null;
        Long maxTimeoutMs = m.maxTimeoutWaitNanos() != null ? nanosToMillisCeil(m.maxTimeoutWaitNanos()) : null;
        return new PoolSizingObservedDto(
                capture.captureActive,
                poolStale,
                m.completedCheckouts(),
                m.inFlightCheckouts(),
                m.poolTimeoutFailures(),
                m.connectionErrors(),
                m.unclassifiedFailures(),
                m.peakActiveConnections(),
                m.p99ActiveConnections(),
                Math.round(m.meanActiveConnections() * 100.0) / 100.0,
                m.peakQueuedWaiters(),
                nanosToMillisCeil(m.p99QueueWaitNanos()),
                maxTimeoutMs,
                nonSqlPct,
                outPct,
                m.maxConcurrentConnectionsPerRequest());
    }

    private static PoolSizingSimulatedDto toSimulatedDto(PoolDemand.Measurement m) {
        if (m == null || m.simulatedReplay() == null) {
            return null;
        }
        PoolDemand.SimulatedReplay r = m.simulatedReplay();
        return new PoolSizingSimulatedDto(
                REPLAY_MODEL, r.targetQueueWaitP99Ms(), r.targetConnections(), r.targetMet(), r.lowerBound());
    }

    private static PoolSizingFittedDto toFittedDto(PoolDemand.Measurement m, boolean coLocatedOrUnknown) {
        if (m == null || m.fittedUsl() == null) {
            return null;
        }
        PoolDemand.FittedUsl u = m.fittedUsl();
        return new PoolSizingFittedDto(
                USL_MODEL,
                u.steadyWindows(),
                Math.round(u.rSquared() * 1_000.0) / 1_000.0,
                Math.round(u.sigma() * 10_000.0) / 10_000.0,
                Math.round(u.kappa() * 10_000.0) / 10_000.0,
                u.kappaSignificantAt95(),
                u.littleFloor(),
                u.diminishingReturnsConnections(),
                u.plateau99Connections(),
                u.peakThroughputConnections(),
                u.retrogradeObserved(),
                coLocatedOrUnknown || u.coLocatedHostCpuConfounded());
    }

    private static Map<String, PoolFacts> indexPoolFacts(List<ConnectionPoolInfo> pools) {
        Map<String, PoolFacts> map = new LinkedHashMap<>();
        PoolNameIndex nameIndex = PoolNameIndex.of(pools);
        for (ConnectionPoolInfo pool : pools) {
            String bean = PoolFacts.canonicalizeDataSourceName(pool.beanName());
            if (bean != null && nameIndex.isUniqueBean(bean)) {
                map.put(bean, toPoolFacts(bean, pool));
            }
        }
        for (ConnectionPoolInfo pool : pools) {
            String poolName = PoolFacts.canonicalizeDataSourceName(pool.poolName());
            if (poolName != null && nameIndex.isUnambiguousPoolAlias(poolName)) {
                map.putIfAbsent(poolName, toPoolFacts(poolName, pool));
            }
        }
        return map;
    }

    private static PoolFacts toPoolFacts(String canonicalName, ConnectionPoolInfo pool) {
        Integer max = pool.maximumPoolSize() > 0 ? pool.maximumPoolSize() : null;
        Long timeout = pool.connectionTimeoutMs() != null && pool.connectionTimeoutMs() > 0L
                ? pool.connectionTimeoutMs()
                : null;
        boolean coLocated = ComparabilityFacts.isCoLocatedUrl(pool.jdbcUrl());
        Integer liveActive =
                pool.available() && pool.snapshot() != null && pool.snapshot().active() >= 0
                        ? pool.snapshot().active()
                        : null;
        return new PoolFacts(canonicalName, max, timeout, coLocated, liveActive);
    }

    private static PoolFacts lookupFacts(Map<String, PoolFacts> map, String rawName) {
        String canonical = PoolFacts.canonicalizeDataSourceName(rawName);
        return canonical == null ? null : map.get(canonical);
    }

    private boolean safePanelEnabled(String panelId) {
        try {
            return panelEnabled.test(panelId);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private OpenConnectionLease.Snapshot safeOpenSnapshot() {
        try {
            OpenConnectionLease.Snapshot s = sqlTraceRecorder.openConnectionsSnapshot();
            return s == null ? OpenConnectionLease.Snapshot.EMPTY : s;
        } catch (RuntimeException ex) {
            return OpenConnectionLease.Snapshot.EMPTY;
        }
    }

    private PoolConfigMapping safeConfigMapping(ConnectionPoolInfo pool) {
        try {
            return provider.configMapping(pool);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private boolean safeCheckoutCaptureSupported(ConnectionPoolInfo pool) {
        try {
            return provider == null || provider.isCheckoutCaptureSupported(pool);
        } catch (RuntimeException ex) {
            return true;
        }
    }

    private String defaultReloadRequirement() {
        return FRAMEWORK_QUARKUS.equals(framework)
                ? "Requires a Quarkus live reload in dev mode or an application restart for packaged runs."
                : "Requires an application restart (or Spring DevTools restart) for the updated pool size to take"
                        + " effect.";
    }

    private static long nanosToMillisCeil(long nanos) {
        if (nanos <= 0L) {
            return 0L;
        }
        return (nanos + 999_999L) / 1_000_000L;
    }

    private record PoolNameIndex(Map<String, Integer> beanCounts, Map<String, Integer> poolCounts) {

        static PoolNameIndex of(List<ConnectionPoolInfo> pools) {
            Map<String, Integer> beans = new LinkedHashMap<>();
            Map<String, Integer> poolNames = new LinkedHashMap<>();
            for (ConnectionPoolInfo p : pools) {
                if (p == null) {
                    continue;
                }
                String b = PoolFacts.canonicalizeDataSourceName(p.beanName());
                if (b != null) {
                    beans.merge(b, 1, Integer::sum);
                }
                String pn = PoolFacts.canonicalizeDataSourceName(p.poolName());
                if (pn != null) {
                    poolNames.merge(pn, 1, Integer::sum);
                }
            }
            return new PoolNameIndex(beans, poolNames);
        }

        boolean isUniqueBean(String canonicalBean) {
            return beanCounts.getOrDefault(canonicalBean, 0) == 1;
        }

        boolean isUnambiguousPoolAlias(String canonicalPoolName) {
            return !beanCounts.containsKey(canonicalPoolName) && poolCounts.getOrDefault(canonicalPoolName, 0) == 1;
        }

        String resolveCanonical(ConnectionPoolInfo pool, Map<String, PoolDemand.Measurement> measurements) {
            String beanCanonical = PoolFacts.canonicalizeDataSourceName(pool.beanName());
            if (beanCanonical != null && isUniqueBean(beanCanonical) && measurements.containsKey(beanCanonical)) {
                return beanCanonical;
            }
            String poolCanonical = PoolFacts.canonicalizeDataSourceName(pool.poolName());
            if (poolCanonical != null
                    && isUnambiguousPoolAlias(poolCanonical)
                    && measurements.containsKey(poolCanonical)) {
                return poolCanonical;
            }
            if (beanCanonical != null && isUniqueBean(beanCanonical)) {
                return beanCanonical;
            }
            if (poolCanonical != null && isUnambiguousPoolAlias(poolCanonical)) {
                return poolCanonical;
            }
            return null;
        }
    }

    private static long resolvePoolUnclosed(String canonical, PoolNameIndex nameIndex, CaptureContext capture) {
        if (canonical != null && capture.collectedUnclosedByDataSource.containsKey(canonical)) {
            return capture.collectedUnclosedByDataSource.get(canonical);
        }
        if (capture.collectedUnclosed > 0L
                && capture.collectedUnclosedByDataSource.isEmpty()
                && nameIndex.beanCounts.size() <= 1) {
            return capture.collectedUnclosed;
        }
        return 0L;
    }

    private record CaptureContext(
            boolean captureActive,
            String inactiveReason,
            boolean pausedByLowFootprint,
            boolean preparationOnlySql,
            long collectedUnclosed,
            Map<String, Long> collectedUnclosedByDataSource,
            boolean staleOrIncomplete,
            Map<String, PoolDemand.Measurement> measurements,
            Map<String, PoolFacts> factsByCanonical,
            List<String> disclosures) {

        static CaptureContext inactive(String reason) {
            return new CaptureContext(false, reason, false, false, 0L, Map.of(), false, Map.of(), Map.of(), List.of());
        }
    }

    private record Decision(
            String status,
            Integer candidateMax,
            Integer rangeMin,
            Integer rangeMax,
            boolean lowerBound,
            String headline,
            String explanation) {

        static Decision noCandidate(String status, String headline, String explanation) {
            return new Decision(status, null, null, null, false, headline, explanation);
        }
    }
}
