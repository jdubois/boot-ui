package io.github.jdubois.bootui.quarkus;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.event.DurationAwareEvent;
import io.hypersistence.optimizer.core.event.EventHandler;
import io.hypersistence.optimizer.jdbc.event.server.DatabaseServerEvent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QuarkusHypersistenceOptimizerIntegrationTests {

    @Test
    void attachesToExistingInstancesAndDetachesOnlyBootUiHandlerOnClose() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        EventHandler hostHandler = event -> {};
        optimizer.config().addEventHandler(hostHandler);
        QuarkusHypersistenceOptimizerIntegration integration = integration(Map.of());

        integration.attach(optimizer);
        optimizer.publish(new QueryEvent(45));

        assertThat(integration.occurrences()).singleElement().satisfies(occurrence -> {
            assertThat(occurrence.event().type()).isEqualTo("QueryEvent");
            assertThat(occurrence.event().priority()).isEqualTo("CRITICAL");
            assertThat(occurrence.event().durationMs()).isEqualTo(45L);
            assertThat(occurrence.event().description())
                    .contains("b.isbn = ?")
                    .doesNotContain("978-0")
                    .doesNotContain("hunter2");
        });
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNotNull();
        integration.close();

        assertThat(optimizer.config().getEventHandlers()).contains(hostHandler).hasSize(2);
    }

    @Test
    void withholdsDescriptionsUnderMetadataOnlyExposure() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        QuarkusHypersistenceOptimizerIntegration integration =
                integration(Map.of("bootui.expose-values", "METADATA_ONLY"));

        integration.attach(optimizer);
        optimizer.publish(new QueryEvent(3));

        assertThat(integration.occurrences())
                .singleElement()
                .satisfies(occurrence ->
                        assertThat(occurrence.event().description()).isNull());
        integration.close();
    }

    @Test
    void ignoresObjectsThatAreNotOptimizerInstances() {
        QuarkusHypersistenceOptimizerIntegration integration = integration(Map.of());

        integration.attach(new Object());

        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        integration.close();
    }

    @Test
    void routesDatabaseFindingsToTheDatabasePanelAndHonorsEachPanelPolicy() throws InterruptedException {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new StatementTimeoutEvent());
        QuarkusHypersistenceOptimizerIntegration integration =
                integration(Map.of("bootui.panels.hibernate.enabled", "false"));

        integration.attach(optimizer);
        optimizer.publish(new QueryEvent(5));

        assertThat(optimizer.config().getEventHandlers()).hasSize(2);
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.occurrences()).isEmpty();
        assertThat(awaitFindings(integration, OptimizerScope.DATABASE))
                .extracting(OptimizerFindingDto::eventType)
                .containsExactly("StatementTimeoutEvent");
        integration.close();
    }

    @Test
    void staysDetachedWhileNeitherPanelThatShowsOptimizerFindingsIsEnabled() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        QuarkusHypersistenceOptimizerIntegration integration = integration(
                Map.of("bootui.panels.hibernate.enabled", "false", "bootui.panels.database-advisor.enabled", "false"));

        integration.attach(optimizer);

        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        assertThat(integration.report(OptimizerScope.DATABASE)).isNull();
        integration.close();
    }

    /** The findings once the capture's first snapshot, taken on its own worker, has completed. */
    private static List<OptimizerFindingDto> awaitFindings(
            QuarkusHypersistenceOptimizerIntegration integration, OptimizerScope scope) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        OptimizerReportDto report = integration.report(scope);
        while ((report == null || !report.complete()) && System.nanoTime() < deadline) {
            Thread.sleep(10);
            report = integration.report(scope);
        }
        assertThat(report).isNotNull();
        return report.findings();
    }

    private static final class StatementTimeoutEvent extends DatabaseServerEvent {
        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The PostgreSQL [statement_timeout] setting is [0].";
        }
    }

    @Test
    void staysDetachedByDefault() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        Map<String, String> config = Map.of("bootui.internal.hibernate-present", "true");
        QuarkusHypersistenceOptimizerIntegration integration = new QuarkusHypersistenceOptimizerIntegration(
                new QuarkusPanelAvailability(new StubConfig(config)),
                new QuarkusExposurePolicy(new StubConfig(config)),
                new StubConfig(config));

        integration.attach(optimizer);

        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        integration.close();
    }

    @Test
    void staysDetachedWhenTheIntegrationIsDisabled() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        QuarkusHypersistenceOptimizerIntegration integration =
                integration(Map.of(QuarkusHypersistenceOptimizerIntegration.ENABLED_PROPERTY, "false"));

        integration.attach(optimizer);
        optimizer.publish(new QueryEvent(5));

        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        assertThat(integration.active()).isFalse();
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.occurrences()).isEmpty();
        integration.close();
    }

    @Test
    void clearsOccurrencesAndSignalsSubscribersUntilClosed() throws Exception {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        QuarkusHypersistenceOptimizerIntegration integration = integration(Map.of());
        AtomicInteger signals = new AtomicInteger();
        AutoCloseable subscription = integration.subscribe(signals::incrementAndGet);

        integration.attach(optimizer);
        integration.attach(optimizer);
        optimizer.publish(new QueryEvent(1));
        assertThat(integration.active()).isTrue();
        assertThat(integration.occurrences())
                .singleElement()
                .extracting(occurrence -> occurrence.unit())
                .isEqualTo("unit-1");
        assertThat(signals).hasValue(1);

        integration.clearOccurrences();
        assertThat(integration.occurrences()).isEmpty();
        assertThat(signals).hasValue(2);

        integration.close();
        assertThat(signals).hasValue(3);
        subscription.close();
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
    }

    private static QuarkusHypersistenceOptimizerIntegration integration(Map<String, String> properties) {
        Map<String, String> config = new java.util.LinkedHashMap<>(properties);
        config.put("bootui.internal.hibernate-present", "true");
        config.putIfAbsent(QuarkusHypersistenceOptimizerIntegration.ENABLED_PROPERTY, "true");
        return new QuarkusHypersistenceOptimizerIntegration(
                new QuarkusPanelAvailability(new StubConfig(config)),
                new QuarkusExposurePolicy(new StubConfig(config)),
                new StubConfig(config));
    }

    private static final class QueryEvent implements DurationAwareEvent {

        private final long duration;

        private QueryEvent(long duration) {
            this.duration = duration;
        }

        @Override
        public Priority getPriority() {
            return Priority.CRITICAL;
        }

        @Override
        public String getDescription() {
            return "The [SELECT b FROM Book b WHERE b.isbn = '978-0'] query took [" + duration
                    + "] ms. password=hunter2";
        }

        @Override
        public long getDurationMillis() {
            return duration;
        }
    }
}
