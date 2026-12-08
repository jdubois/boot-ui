package io.github.jdubois.bootui.autoconfigure.insights;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.jdubois.bootui.autoconfigure.sqltrace.SqlTraceDataSourceBeanPostProcessor;
import io.github.jdubois.bootui.core.dto.RuntimeInsightsReportDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDetailDto;
import io.github.jdubois.bootui.core.dto.RuntimeObservationDto;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.insights.InsightsStack;
import io.github.jdubois.bootui.engine.insights.PoolDemand;
import io.github.jdubois.bootui.engine.insights.PoolFacts;
import io.github.jdubois.bootui.engine.insights.RuntimeInsightsService;
import io.github.jdubois.bootui.engine.journal.ComparabilityFacts;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Live PostgreSQL validation for {@link PoolDemand} across real HikariCP + PgJDBC behavior:
 *
 * <ul>
 *   <li>Undersized pool exhaustion ({@code SQLTransientConnectionException}) surfaces as {@code pool-demand} pool
 *       timeouts with SQL-vs-non-SQL hold split and counterfactual replay.
 *   <li>Healthy low-concurrency traffic on an amply sized pool stays completely silent.
 *   <li>Unreachable PostgreSQL endpoint ({@code SQLState 08001/08006}) is classified as {@code CONNECT_ERROR} rather
 *       than misattributed to pool exhaustion.
 *   <li>Stepped CPU-bound PostgreSQL concurrency ({@code generate_series}) exercises the full {@link SqlTracingProxies}
 *       -> {@link RuntimeJournal} -> {@link PoolDemand} pipeline with bounded proxy overhead and zero uncaught errors.
 * </ul>
 */
@Testcontainers(disabledWithoutDocker = true)
class PostgresPoolDemandLiveTests {

    @Container
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18-alpine");

    @Test
    void undersizedHikariPoolAgainstPostgresReportsPoolTimeoutsAndSqlHoldShare() throws Exception {
        HikariConfig config = baseHikariConfig("ordersPool", 2, 250L);
        try (HikariDataSource hikari = new HikariDataSource(config);
                RuntimeJournal journal = newJournal()) {
            SqlTraceRecorder recorder = newRecorder(journal);
            DataSource traced = wrap(hikari, recorder, "ordersDataSource");
            // Pre-warm both physical connections concurrently before releasing the contention burst.
            try (Connection first = traced.getConnection();
                    Connection second = traced.getConnection();
                    Statement st1 = first.createStatement();
                    Statement st2 = second.createStatement()) {
                st1.execute("SELECT 1");
                st2.execute("SELECT 1");
            }

            int workers = 6;
            ExecutorService pool = Executors.newFixedThreadPool(workers);
            int succeeded = 0;
            int failed = 0;
            try {
                CountDownLatch ready = new CountDownLatch(workers);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Boolean>> futures = new ArrayList<>();
                for (int i = 0; i < workers; i++) {
                    final String reqId = String.format("%016x", 1000 + i);
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await(5, TimeUnit.SECONDS);
                        long reqStartMs = System.currentTimeMillis();
                        long reqStartNs = System.nanoTime();
                        int status = 200;
                        CorrelationContext ctx = CorrelationContext.forRequest(reqId);
                        try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(ctx)) {
                            try (Connection conn = traced.getConnection();
                                    Statement st = conn.createStatement()) {
                                st.execute("SELECT pg_sleep(0.10)");
                                Thread.sleep(300L);
                                return true;
                            } catch (SQLException ex) {
                                status = 503;
                                return false;
                            } finally {
                                journal.offer(RuntimeEvent.of(
                                        JournalSource.HTTP,
                                        reqStartMs,
                                        System.nanoTime() - reqStartNs,
                                        ctx,
                                        Thread.currentThread().getName(),
                                        ThreadKind.WORKER,
                                        status >= 500,
                                        new HttpPayload("POST", "/orders", "/orders", null, status)));
                            }
                        }
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();

                for (Future<Boolean> f : futures) {
                    if (f.get(10, TimeUnit.SECONDS)) {
                        succeeded++;
                    } else {
                        failed++;
                    }
                }
            } finally {
                pool.shutdownNow();
            }

            assertThat(succeeded).isGreaterThanOrEqualTo(2);
            assertThat(failed).isGreaterThanOrEqualTo(2);
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            RuntimeInsightsService service =
                    newInsightsService(journal, recorder, "ordersDataSource", postgres.getJdbcUrl(), 2, 250L);
            List<RuntimeObservationDto> observations = service.report().observations().stream()
                    .filter(o -> PoolDemand.KIND.equals(o.kind()))
                    .toList();

            assertThat(observations).hasSize(1);
            RuntimeObservationDto summary = observations.get(0);
            assertThat(summary.kind()).isEqualTo("pool-demand");
            assertThat(summary.subject()).isEqualTo("ordersDataSource");
            assertThat(summary.listed()).isFalse();
            assertThat(summary.sentence()).contains("timed out").contains("while all 2 connections were in use");
            assertThat(summary.sentence()).contains("replaying the recorded arrivals needed at least");
            assertThat(summary.whatToCheck()).anyMatch(check -> check.contains("outside SQL execution"));
            assertThat(summary.limitations()).anyMatch(lim -> lim.contains("share host CPUs"));

            RuntimeObservationDetailDto detail = service.insight(summary.id());
            assertThat(detail.available()).isTrue();
            assertThat(detail.columns())
                    .containsExactly("Route or source", "Checkouts", "Timeouts", "p99 wait (ms)", "Median hold (ms)");
            assertThat(detail.rows()).isNotEmpty();
        }
    }

    @Test
    void healthyLowConcurrencyPoolAgainstPostgresProducesZeroObservations() throws Exception {
        HikariConfig config = baseHikariConfig("healthyPool", 10, 5_000L);
        try (HikariDataSource hikari = new HikariDataSource(config);
                RuntimeJournal journal = newJournal()) {
            SqlTraceRecorder recorder = newRecorder(journal);
            DataSource traced = wrap(hikari, recorder, "healthyDataSource");
            for (int i = 0; i < 40; i++) {
                try (Connection conn = traced.getConnection();
                        PreparedStatement ps = conn.prepareStatement("SELECT ?::int")) {
                    ps.setInt(1, i);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                    }
                }
            }
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            List<RuntimeObservationDto> observations =
                    evaluatePoolDemand(journal, recorder, "healthyDataSource", postgres.getJdbcUrl(), 10, 5_000L);
            assertThat(observations).isEmpty();
        }
    }

    @Test
    void unreachablePostgresPortClassifiesPgJdbcSqlState08AsConnectErrorNotPoolTimeout() throws Exception {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String deadJdbcUrl = "jdbc:postgresql://127.0.0.1:" + closedPort + "/postgres?connectTimeout=1";

        HikariConfig config = new HikariConfig();
        config.setPoolName("deadPgPool");
        config.setJdbcUrl(deadJdbcUrl);
        config.setUsername("postgres");
        config.setPassword("secret-not-leaked");
        config.setDriverClassName("org.postgresql.Driver");
        config.setMaximumPoolSize(5);
        config.setMinimumIdle(0);
        config.setInitializationFailTimeout(-1L);
        config.setConnectionTimeout(350L);

        try (HikariDataSource hikari = new HikariDataSource(config);
                RuntimeJournal journal = newJournal()) {
            SqlTraceRecorder recorder = newRecorder(journal);
            DataSource traced = wrap(hikari, recorder, "deadPgDataSource");
            for (int i = 0; i < 2; i++) {
                try (Connection ignored = traced.getConnection()) {
                    throw new AssertionError("Expected connection failure against closed port");
                } catch (SQLException expected) {
                    assertThat(expected.getMessage()).isNotEmpty();
                }
            }
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            // Even though HikariCP throws SQLTransientConnectionException after waiting connectionTimeout (350 ms),
            // DataSourceHandler extracts PgJDBC's underlying SQLState 08* from the cause chain so PoolDemand refuses
            // to misclassify a dead PostgreSQL server as pool exhaustion.
            List<ConnectionFailurePayload> capturedFailures = journal.entries().stream()
                    .map(JournalEntry::event)
                    .map(e -> e.payload())
                    .filter(ConnectionFailurePayload.class::isInstance)
                    .map(ConnectionFailurePayload.class::cast)
                    .toList();
            assertThat(capturedFailures).hasSize(2);
            assertThat(capturedFailures).allSatisfy(failure -> {
                assertThat(failure.dataSource()).isEqualTo("deadPgDataSource");
                assertThat(failure.sqlState()).startsWith("08");
                assertThat(failure.exceptionClass()).doesNotContain("secret-not-leaked");
            });

            List<RuntimeObservationDto> observations =
                    evaluatePoolDemand(journal, recorder, "deadPgDataSource", deadJdbcUrl, 5, 350L);
            assertThat(observations).isEmpty();
        }
    }

    @Test
    void steppedCpuLoadAgainstPostgresEvaluatesCleanlyAndDisclosesSharedHostLimitation() throws Exception {
        HikariConfig config = baseHikariConfig("uslLoadPool", 12, 10_000L);
        try (HikariDataSource hikari = new HikariDataSource(config);
                RuntimeJournal journal = newJournal()) {
            SqlTraceRecorder recorder = newRecorder(journal);
            DataSource traced = wrap(hikari, recorder, "uslDataSource");

            int[] concurrencies = {1, 3, 6, 10};
            ExecutorService executor = Executors.newFixedThreadPool(10);
            try {
                for (int c : concurrencies) {
                    List<Callable<Void>> tasks = new ArrayList<>();
                    for (int w = 0; w < c; w++) {
                        tasks.add(() -> {
                            for (int iter = 0; iter < 8; iter++) {
                                try (Connection conn = traced.getConnection();
                                        Statement st = conn.createStatement()) {
                                    st.setQueryTimeout(10);
                                    try (ResultSet rs =
                                            st.executeQuery("SELECT sum(i) FROM generate_series(1, 25000) AS g(i)")) {
                                        assertThat(rs.next()).isTrue();
                                    }
                                }
                            }
                            return null;
                        });
                    }
                    for (Future<Void> f : executor.invokeAll(tasks, 30, TimeUnit.SECONDS)) {
                        assertThat(f.isCancelled()).isFalse();
                        f.get(5, TimeUnit.SECONDS);
                    }
                }
            } finally {
                executor.shutdownNow();
            }
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

            RuntimeInsightsReportDto report = newInsightsService(
                            journal, recorder, "uslDataSource", postgres.getJdbcUrl(), 12, 10_000L)
                    .report();
            assertThat(report.checks())
                    .filteredOn(c -> PoolDemand.KIND.equals(c.kind()))
                    .singleElement()
                    .satisfies(c -> assertThat(c.status()).isEqualTo("EVALUATED"));

            List<RuntimeObservationDto> observations = report.observations().stream()
                    .filter(o -> PoolDemand.KIND.equals(o.kind()))
                    .toList();
            for (RuntimeObservationDto dto : observations) {
                assertThat(dto.listed()).isFalse();
                assertThat(dto.limitations()).anyMatch(lim -> lim.contains("share host CPUs"));
            }
        }
    }

    private static RuntimeJournal newJournal() {
        return new RuntimeJournal(
                new RuntimeJournalSettings(true, 50_000, 32_000_000L, 50_000, 10, 10, JournalSource.all()),
                RunIdentity.start());
    }

    private static SqlTraceRecorder newRecorder(RuntimeJournal journal) {
        SqlTraceRecorder recorder = new SqlTraceRecorder(true, true, false, false, 2_000, 500, 2_000, 500, 5);
        recorder.setRuntimeEventSink(journal);
        return recorder;
    }

    private static DataSource wrap(HikariDataSource hikari, SqlTraceRecorder recorder, String beanName) {
        SqlTraceDataSourceBeanPostProcessor bpp = new SqlTraceDataSourceBeanPostProcessor(new ObjectProvider<>() {
            @Override
            public SqlTraceRecorder getObject(Object... args) {
                return recorder;
            }

            @Override
            public SqlTraceRecorder getIfAvailable() {
                return recorder;
            }

            @Override
            public SqlTraceRecorder getIfUnique() {
                return recorder;
            }

            @Override
            public SqlTraceRecorder getObject() {
                return recorder;
            }

            @Override
            public Stream<SqlTraceRecorder> stream() {
                return Stream.of(recorder);
            }
        });
        return (DataSource) bpp.postProcessAfterInitialization(hikari, beanName);
    }

    private static RuntimeInsightsService newInsightsService(
            RuntimeJournal journal,
            SqlTraceRecorder recorder,
            String beanName,
            String jdbcUrl,
            int maxPoolSize,
            long connectionTimeoutMs) {
        RuntimeInsightsService service =
                new RuntimeInsightsService(journal, null, null, InsightsStack.SPRING_MVC, null);
        boolean coLocated = ComparabilityFacts.isCoLocatedUrl(jdbcUrl);
        service.setPoolFacts(name -> beanName.equals(PoolFacts.canonicalizeDataSourceName(name))
                ? new PoolFacts(beanName, maxPoolSize, connectionTimeoutMs, coLocated, null)
                : null);
        service.setOpenConnections(recorder::openConnectionsSnapshot);
        return service;
    }

    private static List<RuntimeObservationDto> evaluatePoolDemand(
            RuntimeJournal journal,
            SqlTraceRecorder recorder,
            String beanName,
            String jdbcUrl,
            int maxPoolSize,
            long connectionTimeoutMs) {
        RuntimeInsightsReportDto report = newInsightsService(
                        journal, recorder, beanName, jdbcUrl, maxPoolSize, connectionTimeoutMs)
                .report();
        return report.observations().stream()
                .filter(o -> PoolDemand.KIND.equals(o.kind()))
                .toList();
    }

    private static HikariConfig baseHikariConfig(String poolName, int maxPoolSize, long connectionTimeoutMs) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setJdbcUrl(postgres.getJdbcUrl());
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setDriverClassName("org.postgresql.Driver");
        config.setMaximumPoolSize(maxPoolSize);
        config.setMinimumIdle(Math.min(2, maxPoolSize));
        config.setConnectionTimeout(connectionTimeoutMs);
        return config;
    }
}
