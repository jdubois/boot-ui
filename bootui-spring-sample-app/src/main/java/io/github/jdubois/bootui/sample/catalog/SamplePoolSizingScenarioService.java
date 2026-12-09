package io.github.jdubois.bootui.sample.catalog;

import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

/**
 * Bounded JDBC and loopback HTTP workloads behind the sample application's Connection pool sizing lab, so developers
 * can trigger {@code NO_RESIZE_NEEDED}, {@code CANDIDATE_EXPERIMENT}, and {@code SHORTEN_HOLD_TIME_FIRST} in any order
 * against a real connection pool without writing external load scripts.
 */
@Service
public class SamplePoolSizingScenarioService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SamplePoolSizingScenarioService.class);

    private enum SqlSleepDialect {
        H2,
        POSTGRESQL,
        MYSQL,
        GENERIC
    }

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;
    private final RestClient.Builder restClients;
    private final Environment environment;
    private final ObjectProvider<RuntimeJournal> journalProvider;
    private volatile SqlSleepDialect dialect = SqlSleepDialect.GENERIC;
    private volatile ExecutorService fanOutExecutor;
    private volatile HttpClient loopbackClient;
    private volatile RestClient remoteHoldRestClient;

    public SamplePoolSizingScenarioService(
            DataSource dataSource,
            JdbcTemplate jdbc,
            RestClient.Builder restClients,
            Environment environment,
            ObjectProvider<RuntimeJournal> journalProvider) {
        this.dataSource = dataSource;
        this.jdbc = jdbc;
        this.restClients = restClients;
        this.environment = environment;
        this.journalProvider = journalProvider;
    }

    /** H2 SQL function target so {@code SELECT} statements hold inside JDBC statement execution without CPU spin. */
    public static int sqlPauseMillis(long millis) {
        long bounded = Math.max(0L, Math.min(millis, 500L));
        if (bounded > 0L) {
            try {
                Thread.sleep(bounded);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return 0;
    }

    @Override
    public void run(ApplicationArguments args) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            String normalized = product == null ? "" : product.toLowerCase(Locale.ROOT);
            if (normalized.contains("h2")) {
                jdbc.execute("create alias if not exists sample_sql_pause for"
                        + " 'io.github.jdubois.bootui.sample.catalog.SamplePoolSizingScenarioService.sqlPauseMillis'");
                this.dialect = SqlSleepDialect.H2;
            } else if (normalized.contains("postgres")) {
                this.dialect = SqlSleepDialect.POSTGRESQL;
            } else if (normalized.contains("mysql") || normalized.contains("mariadb")) {
                this.dialect = SqlSleepDialect.MYSQL;
            }
        } catch (Exception ex) {
            log.warn("Unable to initialize sample SQL pause dialect; falling back to fast SELECT", ex);
            this.dialect = SqlSleepDialect.GENERIC;
        }
    }

    @PreDestroy
    synchronized void shutdown() {
        if (fanOutExecutor != null) {
            fanOutExecutor.shutdownNow();
        }
    }

    /** Executes one read-only SQL query whose database-side execution lasts {@code sqlMillis}. */
    @Transactional(readOnly = true)
    public long runSqlStep(long sqlMillis) {
        long bounded = Math.max(0L, Math.min(sqlMillis, 500L));
        if (bounded == 0L) {
            Long rows = jdbc.queryForObject("select count(*) from sample_products", Long.class);
            return rows == null ? 0L : rows;
        }
        return switch (dialect) {
            case H2 -> {
                Long rows = jdbc.queryForObject(
                        "select count(*) + sample_sql_pause(?) from sample_products", Long.class, bounded);
                yield rows == null ? 0L : rows;
            }
            case POSTGRESQL -> {
                double seconds = bounded / 1_000.0;
                Long rows = jdbc.queryForObject(
                        "select (select count(*) from sample_products) + case when pg_sleep(?) is not null then 0 else"
                                + " 0 end",
                        Long.class,
                        seconds);
                yield rows == null ? 0L : rows;
            }
            case MYSQL -> {
                double seconds = bounded / 1_000.0;
                Long rows = jdbc.queryForObject(
                        "select (select count(*) from sample_products) + sleep(?)", Long.class, seconds);
                yield rows == null ? 0L : rows;
            }
            case GENERIC -> {
                Long rows = jdbc.queryForObject("select count(*) from sample_products", Long.class);
                yield rows == null ? 0L : rows;
            }
        };
    }

    /**
     * Deliberate anti-pattern: reads one SQL count and then waits on a loopback HTTP call while keeping the JDBC
     * transaction and pooled connection open.
     */
    @Transactional(readOnly = true)
    public long runRemoteHoldStep(long remoteMillis) {
        long bounded = Math.max(20L, Math.min(remoteMillis, 500L));
        Long rows = jdbc.queryForObject("select count(*) from sample_products", Long.class);
        remoteHoldClient()
                .get()
                .uri("http://127.0.0.1:" + localPort() + "/api/sample/slow?ms=" + bounded)
                .retrieve()
                .toBodilessEntity();
        return rows == null ? 0L : rows;
    }

    public PoolScenarioResult runSteadyWithinCapacity(int requests) {
        int total = clamp(requests, 1, 48, 24);
        resetJournalWindow();
        return dispatchLoopbackBurst("steady", total, 4, "/api/sample/pool-scenarios/fast-query");
    }

    public PoolScenarioResult runSqlSaturationBurst(int requests, long sqlMillis) {
        int total = clamp(requests, 1, 64, 36);
        long boundedMs = Math.max(20L, Math.min(sqlMillis, 300L));
        resetJournalWindow();
        return dispatchLoopbackBurst("sql-burst", total, 16, "/api/sample/pool-scenarios/slow-query?ms=" + boundedMs);
    }

    public PoolScenarioResult runRemoteHoldSaturationBurst(int requests, long remoteMillis) {
        int total = clamp(requests, 1, 64, 36);
        long boundedMs = Math.max(30L, Math.min(remoteMillis, 300L));
        resetJournalWindow();
        return dispatchLoopbackBurst(
                "remote-hold-burst", total, 16, "/api/sample/pool-scenarios/remote-hold?ms=" + boundedMs);
    }

    private void resetJournalWindow() {
        RuntimeJournal journal = journalProvider.getIfAvailable();
        if (journal != null) {
            journal.clear();
            try {
                journal.awaitDrained(Duration.ofSeconds(2));
                // Advance past the millisecond loss horizon recorded by journal.clear() so wave 1 is never excluded.
                Thread.sleep(5L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private synchronized void ensureClientsInitialized() {
        if (fanOutExecutor == null) {
            AtomicInteger threadSequence = new AtomicInteger();
            fanOutExecutor = Executors.newFixedThreadPool(16, runnable -> {
                Thread thread = new Thread(runnable, "sample-pool-sizing-" + threadSequence.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
        }
        if (loopbackClient == null) {
            loopbackClient = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .build();
        }
        if (remoteHoldRestClient == null) {
            JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(loopbackClient);
            requestFactory.setReadTimeout(Duration.ofSeconds(5));
            remoteHoldRestClient =
                    restClients.clone().requestFactory(requestFactory).build();
        }
    }

    private RestClient remoteHoldClient() {
        if (remoteHoldRestClient == null) {
            ensureClientsInitialized();
        }
        return remoteHoldRestClient;
    }

    private PoolScenarioResult dispatchLoopbackBurst(
            String scenario, int totalRequests, int concurrency, String relativePath) {
        ensureClientsInitialized();
        long startNanos = System.nanoTime();
        URI targetUri = URI.create("http://127.0.0.1:" + localPort() + relativePath);
        AtomicInteger succeeded = new AtomicInteger();
        int batchCount = (totalRequests + concurrency - 1) / concurrency;
        int dispatched = 0;
        for (int batch = 0; batch < batchCount; batch++) {
            int waveSize = Math.min(concurrency, totalRequests - dispatched);
            CompletableFuture<?>[] wave = new CompletableFuture<?>[waveSize];
            for (int i = 0; i < waveSize; i++) {
                wave[i] = CompletableFuture.runAsync(
                        () -> {
                            HttpRequest request = HttpRequest.newBuilder(targetUri)
                                    .timeout(Duration.ofSeconds(10))
                                    .header("Accept", "application/json")
                                    .GET()
                                    .build();
                            try {
                                HttpResponse<Void> response =
                                        loopbackClient.send(request, HttpResponse.BodyHandlers.discarding());
                                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                                    succeeded.incrementAndGet();
                                }
                            } catch (Exception ignored) {
                                if (Thread.currentThread().isInterrupted()) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                        },
                        fanOutExecutor);
            }
            CompletableFuture.allOf(wave).join();
            dispatched += waveSize;
        }
        RuntimeJournal journal = journalProvider.getIfAvailable();
        if (journal != null) {
            try {
                journal.awaitDrained(Duration.ofSeconds(2));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        long elapsedMillis = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
        return new PoolScenarioResult(scenario, totalRequests, concurrency, succeeded.get(), elapsedMillis);
    }

    private String localPort() {
        return environment.getProperty("local.server.port", environment.getProperty("server.port", "8080"));
    }

    private static int clamp(Integer value, int min, int max, int defaultValue) {
        int resolved = value == null ? defaultValue : value;
        return Math.max(min, Math.min(resolved, max));
    }

    public record PoolScenarioResult(
            String scenario, int requests, int concurrency, int succeeded, long elapsedMillis) {}
}
