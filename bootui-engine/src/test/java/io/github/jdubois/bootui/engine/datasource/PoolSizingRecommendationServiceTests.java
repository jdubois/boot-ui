package io.github.jdubois.bootui.engine.datasource;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.PoolSizingRecommendationDto;
import io.github.jdubois.bootui.core.dto.PoolSizingReportDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.insights.InsightsStack;
import io.github.jdubois.bootui.engine.insights.RuntimeInsightsService;
import io.github.jdubois.bootui.engine.insights.UslModel;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RestClientPayload;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.spi.ConnectionPoolInfo;
import io.github.jdubois.bootui.spi.ConnectionPoolProvider;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.PoolConfigMapping;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class PoolSizingRecommendationServiceTests {

    private static final long MS = 1_000_000L;

    private final RuntimeJournal journal = new RuntimeJournal(
            new RuntimeJournalSettings(true, 50_000, 50_000_000L, 50_000, 10, 10, JournalSource.all()),
            RunIdentity.start());

    @AfterEach
    void close() {
        journal.close();
    }

    @Test
    void candidateExperimentGeneratesVerifiedSpringAndQuarkusSnippetsAndOmitsUnverifiedCustomSpringSnippet()
            throws Exception {
        // Two pools: default `dataSource` (verified Spring prefix) and `customPool` (unverified custom bean), both
        // experiencing timeouts at max=2 while replay estimates 4 connections.
        recordTimeoutBurst("dataSource", 2, 4);
        recordTimeoutBurst("customPool", 2, 4);
        recordTimeoutBurst("<default>", 2, 4);
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        ConnectionPoolInfo defaultPool = pool(
                "dataSource",
                "HikariPool-1",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://app:top-secret-pw@db.internal:5432/orders",
                2);
        ConnectionPoolInfo customPool = pool(
                "customPool",
                "OrdersCustomHikari",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://app:top-secret-pw@db.internal:5432/orders",
                2);

        ConnectionPoolProvider springProvider = providerOf(
                List.of(defaultPool, customPool),
                Map.of(
                        "dataSource",
                        new PoolConfigMapping(
                                "spring-boot",
                                true,
                                "spring.datasource.hikari.maximum-pool-size",
                                "# Spring Boot: default Hikari datasource",
                                "Verified @ConfigurationProperties(prefix = \"spring.datasource.hikari\") binding.",
                                "Requires an application restart (or Spring DevTools restart)."),
                        "customPool",
                        new PoolConfigMapping(
                                "spring-boot",
                                false,
                                null,
                                null,
                                "Bean 'customPool' has no verified @ConfigurationProperties prefix on HikariConfig.",
                                "Requires an application restart.")));

        PoolSizingReportDto springReport = new PoolSizingRecommendationService(
                        springProvider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report();

        assertThat(springReport.poolLibraryPresent()).isTrue();
        assertThat(springReport.framework()).isEqualTo("spring-boot");
        assertThat(springReport.runtimeInsightsAvailable()).isTrue();
        assertThat(springReport.pools()).hasSize(2);

        PoolSizingRecommendationDto verified = springReport.pools().stream()
                .filter(p -> "dataSource".equals(p.beanName()))
                .findFirst()
                .orElseThrow();
        assertThat(verified.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(verified.currentMaximumPoolSize()).isEqualTo(2);
        assertThat(verified.candidateMaximumPoolSize()).isEqualTo(4);
        assertThat(verified.candidateIsLowerBound()).isTrue();
        assertThat(verified.runtimeInsightsObservationId())
                .isEqualTo(RuntimeInsightsService.idOf("pool-demand", "dataSource"));
        assertThat(verified.observed().poolTimeoutFailures()).isEqualTo(2);
        assertThat(verified.simulated()).isNotNull();
        assertThat(verified.simulated().targetMet()).isTrue();
        assertThat(verified.simulated().estimatedConnectionsForTarget()).isEqualTo(4);
        assertThat(verified.configuration().mappingVerified()).isTrue();
        assertThat(verified.configuration().snippet())
                .isEqualTo("# Spring Boot: default Hikari datasource\nspring.datasource.hikari.maximum-pool-size=4");
        assertThat(verified.toString()).doesNotContain("top-secret-pw");

        PoolSizingRecommendationDto unverified = springReport.pools().stream()
                .filter(p -> "customPool".equals(p.beanName()))
                .findFirst()
                .orElseThrow();
        assertThat(unverified.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(unverified.candidateMaximumPoolSize()).isEqualTo(4);
        assertThat(unverified.configuration().mappingVerified()).isFalse();
        assertThat(unverified.configuration().propertyKey()).isNull();
        assertThat(unverified.configuration().snippet()).isNull();
        assertThat(unverified.configuration().mappingNote()).contains("no verified @ConfigurationProperties");

        // Quarkus default + named Agroal mapping check.
        ConnectionPoolInfo quarkusDefault =
                pool("default", "default", ConnectionPoolInfo.AGROAL, "jdbc:postgresql://db.internal:5432/app", 2);
        ConnectionPoolProvider quarkusProvider = providerOf(
                List.of(quarkusDefault),
                Map.of(
                        "default",
                        new PoolConfigMapping(
                                "quarkus",
                                true,
                                "quarkus.datasource.jdbc.max-size",
                                "# Quarkus: default JDBC datasource",
                                "Quarkus default Agroal datasource.",
                                "Requires a Quarkus live reload in dev mode or a restart for packaged runs.")));
        PoolSizingReportDto quarkusReport = new PoolSizingRecommendationService(
                        quarkusProvider,
                        PoolSizingRecommendationService.FRAMEWORK_QUARKUS,
                        InsightsStack.QUARKUS,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report();
        assertThat(quarkusReport.pools()).singleElement().satisfies(q -> {
            assertThat(q.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
            assertThat(q.configuration().snippet())
                    .isEqualTo("# Quarkus: default JDBC datasource\nquarkus.datasource.jdbc.max-size=4");
        });
    }

    @Test
    void distinguishesHealthyNoChangeInsufficientSampleDisabledSqlTraceAndShortenHoldTimeFirst() throws Exception {
        // 1. Healthy pool with 25 fast checkouts -> NO_RESIZE_NEEDED (never recommends shrinking idle capacity).
        for (int i = 0; i < 25; i++) {
            String reqId = String.format("%016x", 1_000 + i);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            long obtain = (i + 1L) * 10 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    1_000L + i * 10L,
                    2 * MS,
                    ctx,
                    "w-1",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("healthyPool", 50_000L, 1, obtain)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000L + i * 10L,
                    3 * MS,
                    ctx,
                    "w-1",
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("GET", "/items", "/items", null, 200)));
        }

        // 2. Pool with only 5 checkouts -> INSUFFICIENT_EVIDENCE.
        for (int i = 0; i < 5; i++) {
            CorrelationContext ctx = CorrelationContext.forRequest(String.format("%016x", 2_000 + i));
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    2_000L + i * 10L,
                    MS,
                    ctx,
                    "w-2",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("sparsePool", 20_000L, 1, (100L + i) * 10 * MS)));
        }

        // 3. Pool with timeouts where connections spent 90% of hold time in an outbound HTTP call ->
        // SHORTEN_HOLD_TIME_FIRST (candidateMaximumPoolSize == null, snippet == null).
        for (int i = 0; i < 2; i++) {
            String reqId = String.format("%016x", 3_000 + i);
            CorrelationContext ctx = CorrelationContext.forRequest(reqId);
            long obtain = 500L * MS + i * 1_000L;
            journal.offer(RuntimeEvent.of(
                    JournalSource.SQL,
                    3_000L,
                    5 * MS,
                    ctx,
                    "w-hold-" + i,
                    ThreadKind.WORKER,
                    false,
                    new SqlPayload("select 1", null, "remoteHoldPool", true, null, null, obtain + 6 * MS, 1)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.REST_CLIENT,
                    3_000L,
                    85 * MS,
                    ctx,
                    "w-hold-" + i,
                    ThreadKind.WORKER,
                    false,
                    new RestClientPayload(
                            "POST", "billing:8080", "/charge", 200, "RestClient", false, null, obtain + 95 * MS, 0)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    3_000L,
                    100 * MS,
                    ctx,
                    "w-hold-" + i,
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("remoteHoldPool", 100_000L, 1, obtain)));
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    3_000L,
                    105 * MS,
                    ctx,
                    "w-hold-" + i,
                    ThreadKind.WORKER,
                    false,
                    new HttpPayload("POST", "/checkout", "/checkout", null, 200)));
        }
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                3_010L,
                0L,
                CorrelationContext.forRequest(String.format("%016x", 3_099)),
                "w-waiter",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload("remoteHoldPool", 50 * MS, 510L * MS, "java.sql.SQLException", null)));

        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        ConnectionPoolProvider provider = providerOf(
                List.of(
                        pool("healthyPool", "healthyPool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db/a", 20),
                        pool("sparsePool", "sparsePool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db/b", 10),
                        pool("idlePool", "idlePool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db/c", 10),
                        pool(
                                "remoteHoldPool",
                                "remoteHoldPool",
                                ConnectionPoolInfo.HIKARI,
                                "jdbc:postgresql://db/d",
                                2)),
                Map.of(
                        "remoteHoldPool",
                        new PoolConfigMapping(
                                "spring-boot",
                                true,
                                "spring.datasource.hikari.maximum-pool-size",
                                "# Spring Boot: default Hikari datasource",
                                "Verified",
                                "Restart required.")));

        PoolSizingReportDto report = new PoolSizingRecommendationService(
                        provider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report();

        Map<String, PoolSizingRecommendationDto> byBean = new java.util.HashMap<>();
        report.pools().forEach(p -> byBean.put(p.beanName(), p));

        assertThat(byBean.get("healthyPool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_NO_RESIZE_NEEDED);
        assertThat(byBean.get("healthyPool").headline()).contains("No resize needed under observed traffic.");
        assertThat(byBean.get("healthyPool").candidateMaximumPoolSize()).isNull();
        assertThat(byBean.get("healthyPool").explanation()).contains("does not prove the pool is sized for production");

        assertThat(byBean.get("sparsePool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);
        assertThat(byBean.get("sparsePool").candidateMaximumPoolSize()).isNull();

        assertThat(byBean.get("idlePool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);

        PoolSizingRecommendationDto holdFirst = byBean.get("remoteHoldPool");
        assertThat(holdFirst.status()).isEqualTo(PoolSizingRecommendationService.STATUS_SHORTEN_HOLD_TIME_FIRST);
        assertThat(holdFirst.candidateMaximumPoolSize()).isNull();
        assertThat(holdFirst.configuration().snippet()).isNull();
        assertThat(holdFirst.observed().nonSqlHoldPercent()).isGreaterThan(80);
        assertThat(holdFirst.explanation()).contains("(led by `POST /checkout`)");

        // Disabling sql-trace panel hides connection evidence fail-closed across every pool.
        PoolSizingReportDto gated = new PoolSizingRecommendationService(
                        provider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> !BootUiPanels.SQL_TRACE.equals(panel))
                .report();
        assertThat(gated.pools()).allSatisfy(p -> {
            assertThat(p.status()).isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);
            assertThat(p.observed().captureActive()).isFalse();
            assertThat(p.observed().completedCheckouts()).isZero();
        });
    }

    @Test
    void retrogradeCurveRecommendsBoundedRangeOnRemoteDatabaseAndWithholdsDownsizeOnLoopback() throws Exception {
        UslModel retrogradeTruth = new UslModel(500.0, 0.08, 0.004); // N* ~ 15
        int[] windowConcurrencies = {2, 4, 6, 8, 12, 16, 20, 24, 28, 32};
        long cursorNanos = 10 * MS;
        long reqSeq = 100L;

        for (int w = 0; w < windowConcurrencies.length; w++) {
            int c = windowConcurrencies[w];
            long leaseNanos = Math.round(retrogradeTruth.leaseSecondsAt(c) * 1_000_000_000.0);
            int rounds = Math.max(4, (int) ((200 * MS) / Math.max(MS, leaseNanos)));
            for (int r = 0; r < rounds; r++) {
                long roundStart = cursorNanos + r * leaseNanos;
                for (int lane = 0; lane < c; lane++) {
                    CorrelationContext ctx = CorrelationContext.forRequest(String.format("%016x", ++reqSeq));
                    long obtain = roundStart + lane * 1_000L;
                    journal.offer(RuntimeEvent.of(
                            JournalSource.CONNECTION,
                            2_000L + w * 200L,
                            leaseNanos,
                            ctx,
                            "worker-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new ConnectionPayload("retroPool", 50_000L, 1, obtain)));
                    journal.offer(RuntimeEvent.of(
                            JournalSource.HTTP,
                            2_000L + w * 200L,
                            leaseNanos + MS,
                            ctx,
                            "worker-" + lane,
                            ThreadKind.WORKER,
                            false,
                            new HttpPayload("GET", "/accounts/1", "/accounts/{id}", null, 200)));
                }
            }
            cursorNanos += rounds * leaseNanos + 5 * MS;
        }
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        PoolConfigMapping mapping = new PoolConfigMapping(
                "spring-boot",
                true,
                "spring.datasource.hikari.maximum-pool-size",
                "# Spring Boot: default Hikari datasource",
                "Verified",
                "Restart required.");

        // Remote database -> CANDIDATE_EXPERIMENT near N* (~15).
        ConnectionPoolProvider remoteProvider = providerOf(
                List.of(pool(
                        "retroPool",
                        "retroPool",
                        ConnectionPoolInfo.HIKARI,
                        "jdbc:postgresql://rds.prod.internal:5432/app",
                        40)),
                Map.of("retroPool", mapping));
        PoolSizingRecommendationDto remoteRec = new PoolSizingRecommendationService(
                        remoteProvider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report()
                .pools()
                .get(0);
        assertThat(remoteRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(remoteRec.candidateMaximumPoolSize()).isBetween(14, 16);
        assertThat(remoteRec.fitted()).isNotNull();
        assertThat(remoteRec.fitted().coLocatedHostCpuConfounded()).isFalse();
        assertThat(remoteRec.configuration().snippet()).contains("spring.datasource.hikari.maximum-pool-size=");

        // Co-located localhost database -> withholds downsize snippet (INSUFFICIENT_EVIDENCE) while preserving fitted
        // metrics.
        ConnectionPoolProvider localProvider = providerOf(
                List.of(pool(
                        "retroPool",
                        "retroPool",
                        ConnectionPoolInfo.HIKARI,
                        "jdbc:postgresql://localhost:5432/app",
                        40)),
                Map.of("retroPool", mapping));
        PoolSizingRecommendationDto localRec = new PoolSizingRecommendationService(
                        localProvider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report()
                .pools()
                .get(0);
        assertThat(localRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);
        assertThat(localRec.candidateMaximumPoolSize()).isNull();
        assertThat(localRec.configuration().snippet()).isNull();
        assertThat(localRec.fitted()).isNotNull();
        assertThat(localRec.fitted().coLocatedHostCpuConfounded()).isTrue();

        // Remote database where minimumIdle (25) > candidate N* (~15) -> candidate reported, single-key snippet
        // omitted.
        ConnectionPoolInfo highMinPool = new ConnectionPoolInfo(
                "retroPool",
                "retroPool",
                ConnectionPoolInfo.AGROAL,
                "jdbc:postgresql://rds.prod.internal:5432/app",
                "app",
                "org.postgresql.Driver",
                25,
                40,
                50L,
                600_000L,
                1_800_000L,
                null,
                null,
                null,
                true,
                true,
                null,
                null);
        PoolSizingRecommendationDto highMinRec = new PoolSizingRecommendationService(
                        providerOf(List.of(highMinPool), Map.of("retroPool", mapping)),
                        PoolSizingRecommendationService.FRAMEWORK_QUARKUS,
                        InsightsStack.QUARKUS,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report()
                .pools()
                .get(0);
        assertThat(highMinRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(highMinRec.candidateMaximumPoolSize()).isBetween(14, 16);
        assertThat(highMinRec.configuration().snippet()).isNull();
        assertThat(highMinRec.configuration().mappingNote()).contains("below the pool's current minimum idle size");

        // Default HikariCP pool (minimumIdle == maximumPoolSize == 40) retains its snippet on downsize because Hikari
        // clamps unset minimumIdle automatically.
        ConnectionPoolInfo hikariDefaultMinPool = new ConnectionPoolInfo(
                "retroPool",
                "retroPool",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://rds.prod.internal:5432/app",
                "app",
                "org.postgresql.Driver",
                40,
                40,
                50L,
                600_000L,
                1_800_000L,
                5_000L,
                0L,
                false,
                true,
                true,
                null,
                null);
        PoolSizingRecommendationDto hikariDownsizeRec = new PoolSizingRecommendationService(
                        providerOf(
                                List.of(hikariDefaultMinPool),
                                Map.of(
                                        "retroPool",
                                        new PoolConfigMapping(
                                                "spring-boot",
                                                true,
                                                "spring.datasource.hikari.maximum-pool-size",
                                                "# Spring Boot: default Hikari datasource",
                                                "Verified.",
                                                "Restart required."))),
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report()
                .pools()
                .get(0);
        assertThat(hikariDownsizeRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(hikariDownsizeRec.configuration().snippet())
                .contains("spring.datasource.hikari.maximum-pool-size=" + hikariDownsizeRec.candidateMaximumPoolSize());
        assertThat(hikariDownsizeRec.configuration().mappingNote()).contains("clamps an unset `minimumIdle`");
    }

    @Test
    void guardsNestedSelfDeadlockPoolNameCollisionsSmallQueueSamplesAndCredentialRedaction() throws Exception {
        // 1. Nested REQUIRES_NEW self-deadlock on size-1 pool: outer holds 1 connection, inner times out on same
        // request.
        CorrelationContext nestedCtx = CorrelationContext.forRequest("0000000000009001");
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                1_000L,
                80 * MS,
                nestedCtx,
                "w-nested",
                ThreadKind.WORKER,
                false,
                new ConnectionPayload("selfDeadlockPool", 10_000L, 1, 10 * MS)));
        journal.offer(RuntimeEvent.of(
                JournalSource.CONNECTION,
                1_005L,
                0L,
                nestedCtx,
                "w-nested",
                ThreadKind.WORKER,
                true,
                new ConnectionFailurePayload("selfDeadlockPool", 50 * MS, 15 * MS, "java.sql.SQLException", null)));
        journal.offer(RuntimeEvent.of(
                JournalSource.HTTP,
                1_000L,
                85 * MS,
                nestedCtx,
                "w-nested",
                ThreadKind.WORKER,
                true,
                new HttpPayload("POST", "/nested", "/nested", null, 503)));

        // 2. Queue-only pressure with only 3 checkouts (0 timeouts) -> INSUFFICIENT_EVIDENCE (not
        // CANDIDATE_EXPERIMENT).
        for (int i = 0; i < 3; i++) {
            CorrelationContext qCtx = CorrelationContext.forRequest(String.format("%016x", 9_100 + i));
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    2_000L,
                    70 * MS,
                    qCtx,
                    "w-q-" + i,
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("tinyQueuePool", i == 0 ? 10_000L : 65 * MS, 1, 200 * MS + i * 70 * MS)));
        }

        // 3. Multi-pool collision: bean "idleBean" has poolName="orders", while bean "orders" has real timeouts.
        recordTimeoutBurst("orders", 2, 4);

        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        ConnectionPoolInfo nestedPool = pool(
                "selfDeadlockPool",
                "selfDeadlockPool",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://db.internal/app",
                1);
        ConnectionPoolInfo tinyQueuePool = pool(
                "tinyQueuePool", "tinyQueuePool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db.internal/app", 1);
        ConnectionPoolInfo idleAliasedPool = new ConnectionPoolInfo(
                "idleBean",
                "orders",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://db.internal/idle",
                "app",
                "org.postgresql.Driver",
                1,
                10,
                50L,
                600_000L,
                1_800_000L,
                5_000L,
                0L,
                false,
                true,
                false,
                "Failed connect to jdbc:postgresql://admin:hunter2@db.internal:5432/idle?password=pw2",
                null);
        ConnectionPoolInfo realOrdersPool = pool(
                "orders", "HikariPool-Orders", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db.internal/orders", 2);

        ConnectionPoolProvider provider = providerOf(
                List.of(nestedPool, tinyQueuePool, idleAliasedPool, realOrdersPool),
                Map.of(
                        "orders",
                        new PoolConfigMapping(
                                "spring-boot",
                                true,
                                "app.orders.hikari.maximum-pool-size",
                                "# Orders pool\nspring.datasource.password=injected",
                                "Bound from jdbc:postgresql://admin:hunter2@db.internal/orders",
                                "Restart required."),
                        "idleBean",
                        new PoolConfigMapping(
                                "spring-boot",
                                true,
                                "app.idle.hikari.maximum-pool-size",
                                "# Idle pool",
                                "Verified",
                                "Restart required.")));

        PoolSizingReportDto report = new PoolSizingRecommendationService(
                        provider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report();

        Map<String, PoolSizingRecommendationDto> byBean = new java.util.HashMap<>();
        report.pools().forEach(p -> byBean.put(p.beanName(), p));

        assertThat(byBean.get("selfDeadlockPool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_SHORTEN_HOLD_TIME_FIRST);
        assertThat(byBean.get("selfDeadlockPool").observed().maxConcurrentConnectionsPerRequest())
                .isEqualTo(2);

        assertThat(byBean.get("tinyQueuePool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);
        assertThat(byBean.get("tinyQueuePool").candidateMaximumPoolSize()).isNull();

        // "idleBean" must NOT steal "orders" traffic despite having poolName="orders".
        assertThat(byBean.get("idleBean").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_INSUFFICIENT_EVIDENCE);
        assertThat(byBean.get("idleBean").observed().completedCheckouts()).isZero();
        assertThat(byBean.get("idleBean").configuration().snippet()).isNull();
        assertThat(byBean.get("idleBean").toString()).doesNotContain("hunter2").doesNotContain("pw2");

        // "orders" gets its own candidate, with newline-injection stripped and credentials redacted.
        PoolSizingRecommendationDto ordersRec = byBean.get("orders");
        assertThat(ordersRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(ordersRec.candidateMaximumPoolSize()).isEqualTo(4);
        assertThat(ordersRec.configuration().snippet().lines().toList())
                .hasSize(2)
                .element(1)
                .isEqualTo("app.orders.hikari.maximum-pool-size=4");
        assertThat(ordersRec.toString()).doesNotContain("hunter2");
    }

    @Test
    void handlesCollidingPoolsUninstrumentedQuarkusNamedPoolsPreparationOnlySqlAndServiceFallback() throws Exception {
        journal.registerSqlCapture(
                "default", io.github.jdubois.bootui.engine.journal.SqlPayload.Provenance.PREPARATION);
        recordTimeoutBurst("dup", 2, 4);
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        // Colliding pools (same beanName & poolName) never steal measurements; named Quarkus pool reports
        // captureActive=false.
        ConnectionPoolInfo dup1 = pool("dup", "dup", ConnectionPoolInfo.AGROAL, "jdbc:postgresql://db.internal/a", 2);
        ConnectionPoolInfo dup2 = pool("dup", "dup", ConnectionPoolInfo.AGROAL, "jdbc:postgresql://db.internal/b", 2);
        ConnectionPoolInfo defaultOrmOnly =
                pool("default", "default", ConnectionPoolInfo.AGROAL, "jdbc:postgresql://db.internal/main", 10);
        ConnectionPoolInfo namedOrders =
                pool("orders", "orders", ConnectionPoolInfo.AGROAL, "jdbc:postgresql://db.internal/orders", 10);

        ConnectionPoolProvider quarkusLikeProvider = new ConnectionPoolProvider() {
            @Override
            public List<ConnectionPoolInfo> pools() {
                return List.of(dup1, dup2, defaultOrmOnly, namedOrders);
            }

            @Override
            public boolean isCheckoutCaptureSupported(ConnectionPoolInfo p) {
                return "default".equals(p.beanName());
            }
        };

        PoolSizingReportDto report = new PoolSizingRecommendationService(
                        quarkusLikeProvider,
                        PoolSizingRecommendationService.FRAMEWORK_QUARKUS,
                        InsightsStack.QUARKUS,
                        journal,
                        null,
                        null,
                        panel -> true)
                .report();

        List<PoolSizingRecommendationDto> dups =
                report.pools().stream().filter(p -> "dup".equals(p.beanName())).toList();
        assertThat(dups)
                .hasSize(2)
                .allSatisfy(d -> assertThat(d.observed().completedCheckouts()).isZero());

        PoolSizingRecommendationDto defaultRec = report.pools().stream()
                .filter(p -> "default".equals(p.beanName()))
                .findFirst()
                .orElseThrow();
        assertThat(defaultRec.observed().captureActive()).isTrue();
        assertThat(defaultRec.limitations()).anySatisfy(l -> assertThat(l).contains("Hibernate ORM on Quarkus"));

        PoolSizingRecommendationDto namedRec = report.pools().stream()
                .filter(p -> "orders".equals(p.beanName()))
                .findFirst()
                .orElseThrow();
        assertThat(namedRec.observed().captureActive()).isFalse();
        assertThat(namedRec.explanation()).contains("named @DataSource pools are not recorded");

        // ConnectionPoolService fallback when setSizingService was not wired:
        ConnectionPoolService fallbackService =
                new ConnectionPoolService(null, new io.github.jdubois.bootui.spi.ExposurePolicy() {
                    @Override
                    public io.github.jdubois.bootui.core.ValueExposure valueExposure() {
                        return io.github.jdubois.bootui.core.ValueExposure.MASKED;
                    }

                    @Override
                    public boolean maskSecrets() {
                        return true;
                    }
                });
        assertThat(fallbackService.sizing().poolLibraryPresent()).isFalse();
        assertThat(fallbackService.sizing().total()).isZero();
    }

    @Test
    void usesExistingPoolsWithoutLazyInitSeparatesParallelFanOutFromNestingAndIsolatesPerPoolLeaks() throws Exception {
        // 1. Parallel fan-out across DISTINCT worker threads ("async-1" and "async-2") inside one request:
        //    must NOT be misclassified as same-thread nested hold-and-wait.
        for (int reqIdx = 0; reqIdx < 3; reqIdx++) {
            CorrelationContext ctx = CorrelationContext.forRequest(String.format("00000000000f%04x", reqIdx));
            long base = 10 * MS + reqIdx * 200 * MS;
            journal.offer(RuntimeEvent.of(
                    JournalSource.CONNECTION,
                    1_000L,
                    90 * MS,
                    ctx,
                    "async-1",
                    ThreadKind.WORKER,
                    false,
                    new ConnectionPayload("fanOutPool", 5_000L, 1, base)));
            if (reqIdx == 0) {
                journal.offer(RuntimeEvent.of(
                        JournalSource.CONNECTION,
                        1_005L,
                        0L,
                        ctx,
                        "async-2",
                        ThreadKind.WORKER,
                        true,
                        new ConnectionFailurePayload(
                                "fanOutPool", 50 * MS, base + 5 * MS, "java.sql.SQLException", null)));
            } else {
                journal.offer(RuntimeEvent.of(
                        JournalSource.CONNECTION,
                        1_005L,
                        80 * MS,
                        ctx,
                        "async-2",
                        ThreadKind.WORKER,
                        false,
                        new ConnectionPayload("fanOutPool", 5_000L, 1, base + 5 * MS)));
            }
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000L,
                    100 * MS,
                    ctx,
                    "http-" + reqIdx,
                    ThreadKind.WORKER,
                    reqIdx == 0,
                    new HttpPayload("GET", "/fanout", "/fanout", null, reqIdx == 0 ? 503 : 200)));
        }

        // 2. Leaky pool vs clean pressured pool: only leakyPool has unclosed GC'd connections.
        recordTimeoutBurst("leakyPool", 2, 4);
        recordTimeoutBurst("cleanPressuredPool", 2, 4);
        assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();

        var recorder = new io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder(
                true, true, false, false, 32, 100, 256, 128, 5);
        recorder.setRuntimeEventSink(journal);
        Object leakedHandle = new Object();
        var leakedCheckout = recorder.checkoutConnection("leakyPool", 1_000L);
        recorder.trackOpenCheckout(leakedCheckout, leakedHandle);
        leakedHandle = null;
        for (int attempt = 0; attempt < 5 && recorder.openConnectionsSnapshot().collectedUnclosed() == 0L; attempt++) {
            System.gc();
            Thread.sleep(20L);
        }

        ConnectionPoolInfo fanOutInfo =
                pool("fanOutPool", "fanOutPool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db.internal/fanout", 1);
        ConnectionPoolInfo leakyInfo =
                pool("leakyPool", "leakyPool", ConnectionPoolInfo.HIKARI, "jdbc:postgresql://db.internal/leaky", 2);
        ConnectionPoolInfo cleanInfo = pool(
                "cleanPressuredPool",
                "cleanPressuredPool",
                ConnectionPoolInfo.HIKARI,
                "jdbc:postgresql://db.internal/clean",
                2);

        ConnectionPoolProvider passiveOnlyProvider = new ConnectionPoolProvider() {
            @Override
            public List<ConnectionPoolInfo> pools() {
                throw new AssertionError("PoolSizingRecommendationService must call existingPools(), never pools()");
            }

            @Override
            public List<ConnectionPoolInfo> existingPools() {
                return List.of(fanOutInfo, leakyInfo, cleanInfo);
            }
        };

        PoolSizingReportDto report = new PoolSizingRecommendationService(
                        passiveOnlyProvider,
                        PoolSizingRecommendationService.FRAMEWORK_SPRING_BOOT,
                        InsightsStack.SPRING_MVC,
                        journal,
                        recorder,
                        null,
                        panel -> true)
                .report();

        Map<String, PoolSizingRecommendationDto> byBean = new java.util.HashMap<>();
        report.pools().forEach(p -> byBean.put(p.beanName(), p));

        // Parallel fan-out across distinct threads -> CANDIDATE_EXPERIMENT + multi-connection limitation
        PoolSizingRecommendationDto fanOutRec = byBean.get("fanOutPool");
        assertThat(fanOutRec.status()).isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        assertThat(fanOutRec.candidateMaximumPoolSize()).isGreaterThanOrEqualTo(2);
        assertThat(fanOutRec.limitations())
                .anySatisfy(l -> assertThat(l).contains("across concurrent threads (`connections-per-request`)"));

        // Per-pool leak isolation: leakyPool -> SHORTEN_HOLD_TIME_FIRST (once GC collected the weak ref),
        // while cleanPressuredPool ALWAYS remains CANDIDATE_EXPERIMENT!
        assertThat(byBean.get("cleanPressuredPool").status())
                .isEqualTo(PoolSizingRecommendationService.STATUS_CANDIDATE_EXPERIMENT);
        if (recorder.openConnectionsSnapshot().collectedUnclosed() > 0L) {
            assertThat(byBean.get("leakyPool").status())
                    .isEqualTo(PoolSizingRecommendationService.STATUS_SHORTEN_HOLD_TIME_FIRST);
        }
    }

    private void recordTimeoutBurst(String dsName, int maxPool, int concurrentCallers) {
        long baseNanos = Math.abs(dsName.hashCode() % 1_000L) * 1_000 * MS + 10 * MS;
        for (int i = 0; i < concurrentCallers; i++) {
            CorrelationContext ctx = CorrelationContext.forRequest(String.format("%016x", dsName.hashCode() + i));
            if (i < maxPool) {
                journal.offer(RuntimeEvent.of(
                        JournalSource.CONNECTION,
                        1_000L,
                        120 * MS,
                        ctx,
                        "w-" + i,
                        ThreadKind.WORKER,
                        false,
                        new ConnectionPayload(dsName, 100_000L, 1, baseNanos + i * 1_000L)));
            } else {
                journal.offer(RuntimeEvent.of(
                        JournalSource.CONNECTION,
                        1_005L,
                        0L,
                        ctx,
                        "w-" + i,
                        ThreadKind.WORKER,
                        true,
                        new ConnectionFailurePayload(
                                dsName, 50 * MS, baseNanos + 2 * MS, "java.sql.SQLException", null)));
            }
            journal.offer(RuntimeEvent.of(
                    JournalSource.HTTP,
                    1_000L,
                    125 * MS,
                    ctx,
                    "w-" + i,
                    ThreadKind.WORKER,
                    i >= maxPool,
                    new HttpPayload("GET", "/orders", "/orders", null, i >= maxPool ? 503 : 200)));
        }
    }

    private static ConnectionPoolInfo pool(
            String beanName, String poolName, String implementation, String jdbcUrl, int maxPoolSize) {
        return new ConnectionPoolInfo(
                beanName,
                poolName,
                implementation,
                jdbcUrl,
                "app",
                "org.postgresql.Driver",
                Math.min(2, maxPoolSize),
                maxPoolSize,
                50L,
                600_000L,
                1_800_000L,
                5_000L,
                0L,
                false,
                true,
                true,
                null,
                null);
    }

    private static ConnectionPoolProvider providerOf(
            List<ConnectionPoolInfo> pools, Map<String, PoolConfigMapping> mappings) {
        return new ConnectionPoolProvider() {
            @Override
            public List<ConnectionPoolInfo> pools() {
                return pools;
            }

            @Override
            public PoolConfigMapping configMapping(ConnectionPoolInfo pool) {
                return mappings.get(pool.beanName());
            }
        };
    }
}
