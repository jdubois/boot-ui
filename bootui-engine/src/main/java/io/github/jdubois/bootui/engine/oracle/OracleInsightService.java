package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.dto.OracleDataSourceDto;
import io.github.jdubois.bootui.core.dto.OracleDiagnosticDto;
import io.github.jdubois.bootui.core.dto.OracleInsightReport;
import io.github.jdubois.bootui.core.dto.OracleSectionDto;
import io.github.jdubois.bootui.engine.action.ActionOperations;
import io.github.jdubois.bootui.engine.action.SingleFlightAction;
import io.github.jdubois.bootui.spi.DatabaseAdvisorDataSourceDiscovery;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.github.jdubois.bootui.spi.NamedDataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/**
 * Explicit, single-flight, pack-free observations of Oracle Database 19c+ through existing JDBC datasources.
 *
 * <p>All transports share one sanitized cache with zero SQL on construction, report reads, or policy
 * invalidation. AWR ({@code DBA_HIST_*}), ASH ({@code V$ACTIVE_SESSION_HISTORY}), SQL Monitor, and RAC
 * cross-instance {@code GV$} queries are never issued.</p>
 */
public final class OracleInsightService {

    static final String DISCLAIMER =
            "Explicit, bounded READ ONLY observations of pack-free Oracle dynamic performance and dictionary views,"
                    + " never application rows, AWR/ASH, or SQL Monitor. Collection is single-instance and not an"
                    + " atomic snapshot across V$ views. Pool checkout and network timeouts are separate from the"
                    + " cooperative 15-second read budget. No health score or drop-index verdict.";

    private static final int MAX_SOURCES = 32;
    private static final int MIN_SUPPORTED_MAJOR = 19;
    private static final Pattern VERSION_NUMBER = Pattern.compile("(\\d{2,})\\.(\\d+)");

    private final Supplier<DatabaseAdvisorDataSourceDiscovery> discovery;
    private final ExposurePolicy exposure;
    private final Clock clock;
    private final OracleRowLimits limits;
    private final LongSupplier ticker;
    private final Duration duration;
    private final SingleFlightAction admission = new SingleFlightAction();
    private final OracleComparisons comparisons = new OracleComparisons();

    private OracleValues.Policy cachePolicy;
    private OracleInsightReport cached;
    private long policyGeneration;
    private long baselineGeneration;
    // At most one quarantined handle if both session restore and JDBC abort fail.
    private Connection quarantined;

    public static OracleInsightService using(
            Supplier<DatabaseAdvisorDataSourceDiscovery> discovery,
            ExposurePolicy exposure,
            Clock clock,
            OracleRowLimits limits) {
        return new OracleInsightService(discovery, exposure, clock, limits, System::nanoTime, Duration.ofSeconds(15));
    }

    public static OracleInsightService using(
            Supplier<DatabaseAdvisorDataSourceDiscovery> discovery, ExposurePolicy exposure, Clock clock) {
        return using(discovery, exposure, clock, OracleRowLimits.defaults());
    }

    OracleInsightService(
            Supplier<DatabaseAdvisorDataSourceDiscovery> discovery,
            ExposurePolicy exposure,
            Clock clock,
            OracleRowLimits limits,
            LongSupplier ticker,
            Duration duration) {
        this.discovery = Objects.requireNonNull(discovery, "discovery");
        this.exposure = exposure;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.duration = Objects.requireNonNull(duration, "duration");
        this.cachePolicy = OracleValues.Policy.of(exposure);
        this.cached =
                initial("No Oracle read has run. Run Oracle read explicitly to contact existing JDBC datasources.");
    }

    public synchronized OracleInsightReport report() {
        invalidateChangedPolicy();
        return cached;
    }

    public OracleInsightReport initialReport() {
        return report();
    }

    public OracleInsightReport read() {
        return admission.run(ActionOperations.ORACLE_READ, this::readAndPublish);
    }

    private OracleInsightReport readAndPublish() {
        OracleValues.Policy policy;
        long generation;
        synchronized (this) {
            invalidateChangedPolicy();
            policy = cachePolicy;
            generation = policyGeneration;
            if (baselineGeneration != generation) {
                comparisons.clear();
                baselineGeneration = generation;
            }
        }
        OracleInsightReport result = collect(policy);
        synchronized (this) {
            invalidateChangedPolicy();
            if (!policy.equals(cachePolicy) || generation != policyGeneration) {
                comparisons.clear();
                cached =
                        initial("Exposure policy changed during collection; its result was discarded. Run a new read.");
            } else {
                cached = result;
            }
            return cached;
        }
    }

    private void invalidateChangedPolicy() {
        OracleValues.Policy current = OracleValues.Policy.of(exposure);
        if (!current.equals(cachePolicy)) {
            cachePolicy = current;
            policyGeneration++;
            cached = initial("Exposure policy changed; the cached report was invalidated without contacting Oracle.");
        }
    }

    private OracleInsightReport initial(String message) {
        return new OracleInsightReport(
                true, DISCLAIMER, "NOT_READ", message, null, null, 0, List.of(), List.of(), List.of(), false);
    }

    private OracleInsightReport collect(OracleValues.Policy policy) {
        long started = clock.millis();
        if (quarantined != null) {
            return new OracleInsightReport(
                    true,
                    DISCLAIMER,
                    "DISABLED",
                    "A connection could not be safely restored or aborted. Restart its pool and BootUI before"
                            + " retrying.",
                    started,
                    clock.millis(),
                    0,
                    List.of(),
                    List.of(),
                    List.of(),
                    false);
        }

        List<OracleDiagnosticDto> diagnostics = new ArrayList<>();
        List<String> limitations = new ArrayList<>();
        DatabaseAdvisorDataSourceDiscovery inventory;
        try {
            inventory = discovery.get();
            if (inventory == null) {
                inventory = new DatabaseAdvisorDataSourceDiscovery(
                        List.of(), List.of(new DatabaseAdvisorDataSourceDiscovery.Failure("datasources", null)));
            }
        } catch (RuntimeException ex) {
            inventory = new DatabaseAdvisorDataSourceDiscovery(
                    List.of(), List.of(new DatabaseAdvisorDataSourceDiscovery.Failure("datasources", null)));
        }

        for (DatabaseAdvisorDataSourceDiscovery.Failure failure :
                inventory.failures().stream().limit(MAX_SOURCES).toList()) {
            diagnostics.add(new OracleDiagnosticDto(
                    OracleValues.text(failure.name()),
                    "ERROR",
                    "Datasource discovery failed. Exception text is withheld because it may contain credentials."));
        }
        if (!inventory.failures().isEmpty()) {
            limitations.add("Some datasource declarations could not be discovered.");
        }
        if (inventory.dataSources().size() > MAX_SOURCES || inventory.failures().size() > MAX_SOURCES) {
            limitations.add("Datasource discovery/collection is limited to 32 targets and 32 failure summaries.");
        }

        OracleReadBudget budget = new OracleReadBudget(duration, ticker);
        List<OracleDataSourceDto> sources = new ArrayList<>();
        Set<DataSource> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> baselineKeys = new HashSet<>();

        for (NamedDataSource source :
                inventory.dataSources().stream().limit(MAX_SOURCES).toList()) {
            if (!seen.add(source.dataSource())) {
                continue;
            }
            String declaration = OracleDataSourceDetection.jdbcUrlOf(source.dataSource());
            if (declaration != null && !OracleDataSourceDetection.isOracleJdbcUrl(declaration)) {
                diagnostics.add(new OracleDiagnosticDto(
                        OracleValues.text(source.name()),
                        "INFO",
                        "A non-Oracle JDBC declaration was skipped without borrowing a connection."));
                continue;
            }
            if (budget.exhausted() || quarantined != null) {
                limitations.add(OracleValues.text(source.name()) + ": not reached because collection stopped.");
                continue;
            }
            baselineKeys.add(source.name());
            OracleDataSourceDto result = readSource(source, budget, policy, diagnostics);
            if (result != null) {
                sources.add(result);
            }
        }

        comparisons.retain(baselineKeys);
        boolean truncated = sources.stream().anyMatch(OracleDataSourceDto::truncated);
        int usable = (int) sources.stream()
                .filter(source -> !"ERROR".equals(source.status()))
                .count();
        boolean incomplete =
                !limitations.isEmpty() || sources.stream().anyMatch(source -> !"READ".equals(source.status()));

        for (OracleDataSourceDto source : sources) {
            for (OracleSectionDto section : source.sections()) {
                if (section.truncated()) {
                    limitations.add(source.name() + ": " + section.title() + " retained " + section.rowCount()
                            + " rows; additional rows were omitted by BootUI caps.");
                }
            }
        }

        String status = usable > 0
                ? incomplete || truncated ? "PARTIAL" : "READ"
                : !sources.isEmpty() || !limitations.isEmpty() ? "ERROR" : "DISABLED";
        String message =
                switch (status) {
                    case "DISABLED" -> "No supported Oracle JDBC datasource was found.";
                    case "ERROR" -> "No Oracle datasource produced usable observations.";
                    case "PARTIAL" -> "Some evidence is incomplete; inspect section reasons and collection limits.";
                    default -> null;
                };

        return new OracleInsightReport(
                true,
                DISCLAIMER,
                status,
                message,
                started,
                clock.millis(),
                usable,
                sources,
                diagnostics,
                limitations,
                truncated);
    }

    private OracleDataSourceDto readSource(
            NamedDataSource named,
            OracleReadBudget budget,
            OracleValues.Policy policy,
            List<OracleDiagnosticDto> diagnostics) {
        Connection connection = null;
        OracleReadContext context = null;
        OracleCollectors collector = null;
        OracleDataSourceDto result = null;
        String cleanupFailure = null;
        boolean unsupported = false;

        try {
            connection = named.dataSource().getConnection();
            context = new OracleReadContext(connection, budget);
            // Inspect JDBC metadata BEFORE switching autoCommit off so driver metadata queries do not open a
            // read-write transaction ahead of SET TRANSACTION READ ONLY.
            DatabaseMetaData metadata = connection.getMetaData();
            String product = metadata == null ? null : metadata.getDatabaseProductName();
            if (product == null || !product.toLowerCase(Locale.ROOT).contains("oracle")) {
                throw new SQLException("UNSUPPORTED_VENDOR", "BUI03");
            }
            int driverReportedMajor = safeMajorVersion(metadata);

            context.open();

            ServerIdentity server = confirmGenuineOracle(connection, budget, driverReportedMajor);
            if (!server.supported()) {
                throw new SQLException(server.reasonCode(), "BUI03");
            }
            if ("SYS".equalsIgnoreCase(server.sessionContext().get("session_user"))
                    || "TRUE".equalsIgnoreCase(server.sessionContext().get("is_dba"))) {
                diagnostics.add(new OracleDiagnosticDto(
                        OracleValues.text(named.name()),
                        "INFO",
                        "Datasource connects as SYS/SYSDBA; Oracle does not enforce read-only transaction isolation"
                                + " for SYS. Prefer a least-privilege application account."));
            }

            collector = new OracleCollectors(
                    connection,
                    budget,
                    limits,
                    policy,
                    clock,
                    OracleValues.text(named.name()),
                    server.sessionContext(),
                    server.version(),
                    server.banner(),
                    context.readOnlyQualification());
            result = collector.collect();
        } catch (SQLException ex) {
            unsupported = "BUI03".equals(ex.getSQLState());
            String reason =
                    switch (String.valueOf(ex.getSQLState())) {
                        case "BUI01" ->
                            "The borrowed connection is already in manual-commit mode. BootUI did not inspect,"
                                    + " commit, or roll back the application's transaction.";
                        case "BUI03" ->
                            "PRE_19C".equals(ex.getMessage())
                                    ? "Oracle Database before 19c is not supported by the Oracle panel; this"
                                            + " datasource was skipped."
                                    : "This datasource did not confirm a genuine Oracle Database 19c+ server (Oracle"
                                            + " compatibility modes and non-Oracle servers are skipped).";
                        default -> OracleQuery.reason(ex, "datasource metadata");
                    };
            result = failed(named.name(), reason);
        } catch (RuntimeException ex) {
            result = failed(named.name(), "Collection failed; driver/error text is withheld for safety.");
        } finally {
            if (context != null) {
                OracleReadContext.Cleanup cleanup = context.finish();
                cleanupFailure = cleanup.reason();
                if (cleanup.quarantined()) {
                    quarantined = connection;
                }
            } else if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ex) {
                    cleanupFailure = "The unmodified borrowed connection could not be closed.";
                }
            }
        }

        if (cleanupFailure != null) {
            diagnostics.add(new OracleDiagnosticDto(OracleValues.text(named.name()), "ERROR", cleanupFailure));
            result = collector == null ? failed(named.name(), cleanupFailure) : collector.report(cleanupFailure);
        }
        if (unsupported && cleanupFailure == null) {
            diagnostics.add(new OracleDiagnosticDto(OracleValues.text(named.name()), "INFO", result.message()));
            return null;
        }
        if (result == null) {
            result = failed(named.name(), "No observation was produced.");
        }
        if (!"ERROR".equals(result.status()) && collector != null) {
            OracleComparisons.ComparisonResult compared =
                    comparisons.observe(named.name(), collector.counterSample(), limits.maxWaits());
            result = withComparisons(result, compared);
        }
        return result;
    }

    private static int safeMajorVersion(DatabaseMetaData metadata) {
        try {
            return metadata.getDatabaseMajorVersion();
        } catch (SQLException ignored) {
            return 0;
        }
    }

    static boolean isGenuineOracleBanner(String banner) {
        if (banner == null || banner.isBlank()) {
            return false;
        }
        String lower = banner.toLowerCase(Locale.ROOT);
        int oracleIdx = lower.indexOf("oracle");
        int dbIdx = lower.indexOf("database");
        return oracleIdx >= 0 && dbIdx > oracleIdx;
    }

    static int parseMajorVersion(String text, int fallbackMajor) {
        if (text != null) {
            Matcher matcher = VERSION_NUMBER.matcher(text);
            if (matcher.find()) {
                try {
                    return Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException ignored) {
                    // Fall through to fallbackMajor.
                }
            }
        }
        return fallbackMajor;
    }

    private static ServerIdentity confirmGenuineOracle(
            Connection connection, OracleReadBudget budget, int fallbackMajor) throws SQLException {
        String matchedBanner = null;
        String detectedVersion = null;

        try {
            OracleQuery.Rows vRows = OracleQuery.read(connection, budget, OracleSql.VERSION_V_DOLLAR, 5);
            for (Map<String, String> row : vRows.values()) {
                String banner = OracleValues.text(row.get("banner"));
                if (isGenuineOracleBanner(banner)) {
                    matchedBanner = banner;
                    detectedVersion = extractVersionToken(banner);
                    break;
                }
            }
        } catch (SQLException ex) {
            if (OracleQuery.fatal(ex) || OracleQuery.timedOut(ex)) {
                throw ex;
            }
        }

        if (matchedBanner == null) {
            OracleQuery.Rows pcvRows = null;
            try {
                pcvRows = OracleQuery.read(connection, budget, OracleSql.VERSION_PRODUCT_COMPONENT, 5);
            } catch (SQLException ex) {
                if (OracleQuery.unsupportedColumnOrSyntax(ex)) {
                    pcvRows = OracleQuery.read(connection, budget, OracleSql.VERSION_PRODUCT_COMPONENT_LEGACY, 5);
                } else if (OracleQuery.fatal(ex) || OracleQuery.timedOut(ex)) {
                    throw ex;
                }
            }
            if (pcvRows != null) {
                for (Map<String, String> row : pcvRows.values()) {
                    String product = OracleValues.text(row.get("product"));
                    if (isGenuineOracleBanner(product)) {
                        String verFull = OracleValues.text(row.get("version_full"));
                        String ver = verFull != null ? verFull : OracleValues.text(row.get("version"));
                        matchedBanner = ver != null ? product + " " + ver : product;
                        detectedVersion = ver;
                        break;
                    }
                }
            }
        }

        if (matchedBanner == null) {
            return new ServerIdentity(false, "NOT_ORACLE", null, null, Map.of());
        }

        int major = parseMajorVersion(detectedVersion != null ? detectedVersion : matchedBanner, fallbackMajor);
        if (major < MIN_SUPPORTED_MAJOR) {
            return new ServerIdentity(false, "PRE_19C", detectedVersion, matchedBanner, Map.of());
        }

        Map<String, String> sessionContext = OracleQuery.requiredRow(connection, budget, OracleSql.SESSION_CONTEXT);
        return new ServerIdentity(
                true, null, detectedVersion != null ? detectedVersion : major + ".0", matchedBanner, sessionContext);
    }

    private static String extractVersionToken(String banner) {
        if (banner == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("(\\d{2,}(?:\\.\\d+){1,4})").matcher(banner);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static OracleDataSourceDto withComparisons(
            OracleDataSourceDto source, OracleComparisons.ComparisonResult compared) {
        return new OracleDataSourceDto(
                source.name(),
                source.schemaName(),
                source.sessionUser(),
                source.containerName(),
                source.containerId(),
                source.instanceName(),
                source.instanceNumber(),
                source.databaseName(),
                source.databaseRole(),
                source.serviceName(),
                source.serverVersion(),
                source.serverBanner(),
                source.statisticsLevel(),
                source.racCluster(),
                source.probeSid(),
                source.status(),
                source.message(),
                source.readStartedAt(),
                source.readAt(),
                source.capabilities(),
                source.sections(),
                source.vitalSigns(),
                source.timeModel(),
                source.sessions(),
                source.lockWaits(),
                source.statements(),
                compared.waitEvents(),
                source.tables(),
                source.indexes(),
                source.tablespaces(),
                source.undoIntervals(),
                source.settings(),
                compared.changes(),
                source.truncated());
    }

    private OracleDataSourceDto failed(String name, String message) {
        return new OracleDataSourceDto(
                OracleValues.text(name),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                "ERROR",
                message,
                null,
                clock.millis(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                false);
    }

    private record ServerIdentity(
            boolean supported, String reasonCode, String version, String banner, Map<String, String> sessionContext) {}
}
