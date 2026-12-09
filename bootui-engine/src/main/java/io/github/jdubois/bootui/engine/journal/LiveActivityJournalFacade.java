package io.github.jdubois.bootui.engine.journal;

import io.github.jdubois.bootui.core.dto.ActivityEntryDto;
import io.github.jdubois.bootui.core.dto.ActivityEntryOriginDto;
import io.github.jdubois.bootui.core.dto.ActivityPageInfo;
import io.github.jdubois.bootui.core.dto.ActivityPersistenceOptionDto;
import io.github.jdubois.bootui.core.dto.ActivitySwitchRequest;
import io.github.jdubois.bootui.core.dto.ActivitySwitchResult;
import io.github.jdubois.bootui.core.dto.LiveActivityReport;
import io.github.jdubois.bootui.core.dto.RequestJournalProfileDto;
import io.github.jdubois.bootui.engine.activity.ActivityCapture;
import io.github.jdubois.bootui.engine.activity.ActivityPage;
import io.github.jdubois.bootui.engine.activity.ActivityPersistenceSettings;
import io.github.jdubois.bootui.engine.activity.ActivityQuery;
import io.github.jdubois.bootui.engine.activity.ActivityStore;
import io.github.jdubois.bootui.engine.activity.ReadableActivityPages;
import io.github.jdubois.bootui.engine.activity.SwitchableActivityStore;
import io.github.jdubois.bootui.engine.exceptions.ExceptionStore;
import io.github.jdubois.bootui.engine.insights.InsightsStack;
import io.github.jdubois.bootui.engine.insights.PoolFacts;
import io.github.jdubois.bootui.engine.sqltrace.RouteTemplateResolver;
import io.github.jdubois.bootui.engine.web.ReservedActivityEntries;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * Shared durable-journal feed query, runtime datasource switch, capture wiring, and request-profile
 * lookup used across the Spring MVC, Spring WebFlux, Quarkus 3, and Quarkus 4 Live Activity
 * endpoints.
 *
 * <p>All live panel-visibility and value-exposure checks are passed per call so live property/panel
 * toggles and stack-specific request correlation remain owned by each adapter.</p>
 */
public final class LiveActivityJournalFacade {

    public static final class BadRequestException extends RuntimeException {
        public BadRequestException(String message) {
            super(message);
        }

        public BadRequestException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class HistoryUnavailableException extends RuntimeException {
        public HistoryUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public record SwitchOutcome(int status, ActivitySwitchResult body) {}

    private record DurableProfileRead(JournalEvidenceSnapshot snapshot, boolean historical) {}

    private LiveActivityJournalFacade() {}

    public static ActivityFeedSource parseFeedSource(String source, ActivityFeedSource configuredDefault) {
        try {
            return ActivityFeedSource.parse(source, configuredDefault);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage(), ex);
        }
    }

    public static DurableJournalCapture startDurablePersistence(
            RuntimeJournal journal,
            DurableJournalSettings durableJournalSettings,
            DurableJournalStore store,
            ExceptionStore exceptionStore,
            long slowThresholdMs,
            int nPlusOneThreshold,
            Supplier<RouteTemplateResolver> declaredRoutes,
            InsightsStack stack,
            Supplier<ConnectionPoolProvider> connectionPools) {
        store.verifySchema();
        List<DurableJournalDetailProvider> providers = new ArrayList<>();
        providers.add(new HttpPayloadDurableJournalDetailProvider());
        if (exceptionStore != null) {
            providers.add(new ExceptionStoreDurableJournalDetailProvider(exceptionStore));
        }
        return DurableJournalCapture.start(
                journal,
                durableJournalSettings,
                store,
                new JournalActivityFeed(slowThresholdMs, nPlusOneThreshold, declaredRoutes),
                DurableJournalCaptureSettings.of(durableJournalSettings),
                List.copyOf(providers),
                phase -> DurableJournalRunMetadata.snapshot(
                        phase,
                        journal,
                        durableJournalSettings.identity(),
                        stack,
                        PoolFacts.sizesMap(connectionPools == null ? null : connectionPools.get()),
                        null,
                        phase == DurableJournalRunMetadata.Phase.END
                                ? RunHistory.shared().summaries().stream()
                                        .filter(summary -> summary.header()
                                                .runId()
                                                .equals(journal.run().id()))
                                        .findFirst()
                                        .orElse(null)
                                : null));
    }

    public static ActivityCapture startCapture(
            ActivityStore target,
            ActivityPersistenceSettings settings,
            ReservedActivityEntries reservedEntries,
            RuntimeJournal journal,
            long slowThresholdMs,
            int nPlusOneThreshold,
            Supplier<RouteTemplateResolver> declaredRoutes,
            Predicate<String> panelReadable) {
        return JournalActivityCapture.start(
                target,
                settings,
                reservedEntries,
                journal,
                new JournalActivityFeed(slowThresholdMs, nPlusOneThreshold, declaredRoutes),
                panelReadable);
    }

    public static LiveActivityReport readActivity(
            LiveActivityReport live,
            ActivityFeedSource resolvedSource,
            boolean durableActive,
            DurableJournalSettings durableJournalSettings,
            DurableJournalRuntime durableJournalRuntime,
            SwitchableActivityStore activityStore,
            ActivityPersistenceSettings persistenceSettings,
            boolean dataSourceAvailable,
            ExposurePolicy exposure,
            Predicate<String> panelReadable,
            BiConsumer<String, Throwable> warnLogger,
            String type,
            String severity,
            Long since,
            Long until,
            String q,
            String cursor,
            Integer pageSize,
            String route,
            String namespace,
            String application,
            String instance,
            String run,
            String requestId,
            boolean noRequest,
            boolean filterFallbackText) {
        ActivityPersistenceOptionDto persistenceOption = new ActivityPersistenceOptionDto(
                durableActive || activityStore.persistent(),
                dataSourceAvailable,
                durableJournalSettings == null
                        ? persistenceSettings.tableName()
                        : durableJournalSettings.tablePrefix());
        if (durableActive && resolvedSource == ActivityFeedSource.JOURNAL) {
            return durableActivity(
                    live,
                    persistenceOption,
                    durableJournalSettings,
                    durableJournalRuntime,
                    exposure,
                    panelReadable,
                    warnLogger,
                    namespace,
                    application,
                    instance,
                    run,
                    type,
                    severity,
                    q,
                    since,
                    until,
                    cursor,
                    pageSize,
                    route,
                    requestId,
                    noRequest,
                    filterFallbackText);
        }
        if (!activityStore.persistent() || durableJournalSettings != null) {
            return new LiveActivityReport(
                    live.available(),
                    live.entries(),
                    live.typeCounts(),
                    live.kpis(),
                    live.sources(),
                    live.warnings(),
                    null,
                    persistenceOption);
        }

        ActivityQuery query = new ActivityQuery(
                persistenceSettings.instanceId(),
                type,
                severity,
                q,
                since != null && since > 0 ? since : null,
                until,
                cursor,
                pageSize == null ? 0 : pageSize);
        JournalTextExposure storedRule = JournalTextExposure.of(exposure);
        ActivityPage page = ReadableActivityPages.query(
                activityStore, query, row -> JournalSourcePanels.isReadable(row, panelReadable), storedRule::reapply);
        return new LiveActivityReport(
                live.available(),
                page.entryDtos(),
                live.typeCounts(),
                live.kpis(),
                live.sources(),
                live.warnings(),
                new ActivityPageInfo(true, page.nextCursor(), page.hasMore()),
                persistenceOption);
    }

    private static LiveActivityReport durableActivity(
            LiveActivityReport live,
            ActivityPersistenceOptionDto persistenceOption,
            DurableJournalSettings durableJournalSettings,
            DurableJournalRuntime durableJournalRuntime,
            ExposurePolicy exposure,
            Predicate<String> panelReadable,
            BiConsumer<String, Throwable> warnLogger,
            String namespace,
            String application,
            String instance,
            String run,
            String type,
            String severity,
            String q,
            Long since,
            Long until,
            String cursor,
            Integer pageSize,
            String route,
            String requestId,
            boolean noRequest,
            boolean filterFallbackText) {
        String selectedNamespace =
                blankToNull(namespace) == null ? durableJournalSettings.namespaceId() : namespace.strip();
        String selectedApplication =
                blankToNull(application) == null ? durableJournalSettings.applicationId() : application.strip();
        if (!selectedNamespace.equals(durableJournalSettings.namespaceId())
                && !durableJournalSettings.readerArchiveCrossNamespace()) {
            throw new BadRequestException("Durable journal namespace selection is disabled by configuration");
        }
        DurableJournalFeedQuery query;
        try {
            query = new DurableJournalFeedQuery(
                    selectedNamespace,
                    selectedApplication,
                    run,
                    instance,
                    null,
                    type,
                    severity,
                    q,
                    route,
                    requestId,
                    since != null && since > 0 ? since : null,
                    until,
                    noRequest,
                    DurableJournalGlobalCursor.decodeStrict(cursor),
                    pageSize == null ? 0 : pageSize);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(ex.getMessage(), ex);
        }
        try {
            DurableJournalFeedPage page = durableJournalRuntime.store().queryFeed(query);
            JournalTextExposure storedRule = JournalTextExposure.of(exposure);
            List<ActivityEntryDto> entries = new ArrayList<>();
            List<ActivityEntryOriginDto> origins = new ArrayList<>();
            for (DurableJournalFeedItem item : page.entries()) {
                if (item.projectionAvailable() && JournalSourcePanels.isReadable(item.activity(), panelReadable)) {
                    ActivityEntryDto entry = storedRule.reapply(item.activity());
                    entries.add(entry);
                    origins.add(new ActivityEntryOriginDto(
                            entry.id(),
                            item.origin().scope().namespace(),
                            item.origin().scope().application(),
                            item.origin().scope().run(),
                            item.origin().instanceId(),
                            item.source(),
                            item.journalSequence(),
                            item.globalSequence()));
                }
            }
            return new LiveActivityReport(
                    live.available(),
                    entries,
                    live.typeCounts(),
                    live.kpis(),
                    live.sources(),
                    live.warnings(),
                    new ActivityPageInfo(true, page.nextCursorToken(), page.hasMore()),
                    persistenceOption,
                    origins);
        } catch (DurableJournalStoreException ex) {
            if (cursor == null || cursor.isBlank()) {
                String selectedRun = blankToNull(run);
                String selectedInstance = blankToNull(instance);
                if (!selectedNamespace.equals(durableJournalSettings.namespaceId())
                        || !selectedApplication.equals(durableJournalSettings.applicationId())
                        || selectedInstance != null && !selectedInstance.equals(durableJournalSettings.instanceId())
                        || selectedRun != null && !selectedRun.equals(durableJournalSettings.runId())) {
                    throw new HistoryUnavailableException("Durable Live Activity history is unavailable", ex);
                }
                warnLogger.accept(
                        "Durable Live Activity read failed; serving the current run from the runtime journal", ex);
                return ReadableActivityPages.durableFallback(
                        live, persistenceOption, filterFallbackText ? query.text() : null, query.until());
            }
            throw new HistoryUnavailableException("Durable Live Activity history is unavailable", ex);
        }
    }

    public static SwitchOutcome useExistingDatasourceDurable(
            boolean alreadyActive,
            DataSource dataSource,
            ActivitySwitchRequest request,
            RuntimeJournal journal,
            DurableJournalSettings durableJournalSettings,
            Function<JdbcDurableJournalStore, DurableJournalCapture> startCapture,
            BiPredicate<JdbcDurableJournalStore, DurableJournalCapture> activateCapture,
            BiConsumer<String, Throwable> warnLogger) {
        String tablePrefix = durableJournalSettings.tablePrefix();
        if (alreadyActive) {
            return new SwitchOutcome(
                    200,
                    new ActivitySwitchResult(
                            "already-active", "Live Activity is already using durable persistence.", tablePrefix));
        }
        if (dataSource == null) {
            return new SwitchOutcome(
                    404,
                    new ActivitySwitchResult(
                            "unavailable",
                            "No DataSource is available to reuse; configure one, or set"
                                    + " bootui.activity.persistence.enabled=true with a dedicated JDBC URL instead.",
                            tablePrefix));
        }
        if (request == null || !Boolean.TRUE.equals(request.confirm())) {
            return new SwitchOutcome(
                    400,
                    new ActivitySwitchResult(
                            "blocked",
                            "Action requires confirm=true because it creates a database table and starts writing"
                                    + " to it.",
                            tablePrefix));
        }
        if (journal == null || !journal.settings().enabled() || !journal.isOpen()) {
            return new SwitchOutcome(
                    409,
                    new ActivitySwitchResult(
                            "unavailable",
                            "Live Activity cannot start durable history because the runtime journal is unavailable,"
                                    + " disabled, or closed. In-memory storage remains active.",
                            tablePrefix));
        }
        JdbcDurableJournalStore candidate = new JdbcDurableJournalStore(dataSource, tablePrefix);
        DurableJournalCapture capture = null;
        try {
            capture = startCapture.apply(candidate);
            DurableJournalCapture started = capture;
            boolean published = journal.commitWhileOpen(() -> activateCapture.test(candidate, started));
            if (!published) {
                capture.close();
                return new SwitchOutcome(
                        409,
                        new ActivitySwitchResult(
                                "unavailable",
                                "The runtime journal closed before durable capture could be published."
                                        + " In-memory storage remains active.",
                                tablePrefix));
            }
            return new SwitchOutcome(
                    200,
                    new ActivitySwitchResult(
                            "success",
                            "Live Activity is now saving durable journal history to \""
                                    + tablePrefix
                                    + "\" tables. This switch applies to this running instance only; configure"
                                    + " bootui.activity.persistence.enabled=true to persist it across restarts.",
                            tablePrefix));
        } catch (RuntimeException ex) {
            if (capture != null) {
                capture.close();
            }
            warnLogger.accept(
                    "Failed to switch to durable Live Activity history; the live in-memory endpoint remains active",
                    ex);
            return new SwitchOutcome(
                    500,
                    new ActivitySwitchResult(
                            "failed",
                            "Failed to switch to durable Live Activity history: " + ex.getMessage()
                                    + ". In-memory storage remains active.",
                            tablePrefix));
        }
    }

    public static RequestJournalProfileDto requestJournal(
            String id,
            String compareWith,
            String namespace,
            String application,
            String run,
            String instance,
            RuntimeJournal currentJournal,
            DurableJournalSettings durableJournalSettings,
            DurableJournalRuntime durableJournalRuntime,
            RequestJournalProfiles liveProfiles,
            Supplier<RequestJournalProfiles> historicalProfiles) {
        RequestJournalProfiles profiles = liveProfiles != null ? liveProfiles : historicalProfiles.get();
        try {
            DurableProfileRead evidence = durableProfileEvidence(
                    currentJournal,
                    durableJournalSettings,
                    durableJournalRuntime,
                    namespace,
                    application,
                    run,
                    instance);
            if (evidence == null) {
                return profiles.profile(id, compareWith);
            }
            RequestJournalProfiles selected = evidence.historical() ? historicalProfiles.get() : profiles;
            return selected.profileFrom(evidence.snapshot(), id, compareWith);
        } catch (DurableJournalUnavailableException ex) {
            return RequestJournalProfileDto.unavailable(id, ex.getMessage());
        } catch (DurableJournalStoreException ex) {
            throw new HistoryUnavailableException("Durable request profile evidence is unavailable", ex);
        }
    }

    private static DurableProfileRead durableProfileEvidence(
            RuntimeJournal currentJournal,
            DurableJournalSettings durableJournalSettings,
            DurableJournalRuntime durableJournalRuntime,
            String namespace,
            String application,
            String run,
            String instance) {
        boolean requested = hasText(namespace) || hasText(application) || hasText(run) || hasText(instance);
        if (durableJournalSettings == null) {
            if (requested) {
                throw new DurableJournalUnavailableException("Durable journal archive settings are unavailable");
            }
            return null;
        }
        DurableJournalScope selected = selectedProfileScope(durableJournalSettings, namespace, application, run);
        boolean historical = !selected.equals(durableJournalSettings.scope())
                || hasText(instance) && !instance.strip().equals(durableJournalSettings.instanceId());
        if (historical && (durableJournalRuntime == null || !durableJournalRuntime.active())) {
            throw new DurableJournalUnavailableException("Durable journal evidence is unavailable for " + selected);
        }
        JournalEvidenceSnapshot evidence = historical
                ? new DurableJournalEvidence(durableJournalRuntime.store()).read(selected)
                : durableJournalRuntime == null
                        ? null
                        : durableJournalRuntime.readCurrentEvidence(currentJournal, selected);
        if (evidence == null) {
            return null;
        }
        if (hasText(instance) && !instance.strip().equals(evidence.status().instanceId())) {
            throw new DurableJournalUnavailableException(
                    "Durable journal run " + selected + " is not from instance " + instance.strip());
        }
        return new DurableProfileRead(evidence, historical);
    }

    private static DurableJournalScope selectedProfileScope(
            DurableJournalSettings durableJournalSettings, String namespace, String application, String run) {
        String selectedNamespace = profileValueOr(namespace, durableJournalSettings.namespaceId());
        String selectedApplication = profileValueOr(application, durableJournalSettings.applicationId());
        String selectedRun = profileValueOr(run, durableJournalSettings.runId());
        if (!selectedNamespace.equals(durableJournalSettings.namespaceId())
                && !durableJournalSettings.readerArchiveCrossNamespace()) {
            throw new BadRequestException("Durable journal namespace selection is disabled by configuration");
        }
        try {
            return new DurableJournalScope(selectedNamespace, selectedApplication, selectedRun);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Invalid durable journal scope", ex);
        }
    }

    private static String profileValueOr(String value, String fallback) {
        return hasText(value) ? value.strip() : fallback;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
