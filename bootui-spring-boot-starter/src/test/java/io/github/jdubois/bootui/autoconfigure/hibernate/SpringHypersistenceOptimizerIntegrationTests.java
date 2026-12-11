package io.github.jdubois.bootui.autoconfigure.hibernate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.autoconfigure.config.BootUiExposure;
import io.github.jdubois.bootui.core.dto.OptimizerFindingDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.event.DurationAwareEvent;
import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.core.event.EventHandler;
import io.hypersistence.optimizer.jdbc.event.server.DatabaseServerEvent;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.mock.env.MockEnvironment;

class SpringHypersistenceOptimizerIntegrationTests {

    @Test
    void attachesToExistingInstancesAndDetachesOnlyBootUiHandlerOnClose() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        EventHandler hostHandler = event -> {};
        optimizer.config().addEventHandler(hostHandler);
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("optimizer", optimizer);
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, new MockEnvironment());

        integration.afterSingletonsInstantiated();
        optimizer.publish(new QueryEvent(45));

        assertThat(integration.occurrences()).singleElement().satisfies(occurrence -> {
            assertThat(occurrence.event().type()).isEqualTo("QueryEvent");
            assertThat(occurrence.event().priority()).isEqualTo("CRITICAL");
            assertThat(occurrence.event().durationMs()).isEqualTo(45L);
        });
        integration.destroy();

        assertThat(optimizer.config().getEventHandlers()).contains(hostHandler).hasSize(2);
    }

    @Test
    void appliesTheLiveExposurePolicyToDescriptionsAndSignalsChanges() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        MockEnvironment environment = new MockEnvironment();
        beanFactory.registerSingleton("bootUiExposure", new BootUiExposure(environment, new BootUiProperties()));
        beanFactory.registerSingleton("optimizer", optimizer);
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, environment);
        AtomicInteger signals = new AtomicInteger();
        integration.subscribe(signals::incrementAndGet);

        integration.afterSingletonsInstantiated();
        optimizer.publish(new QueryEvent(7));

        assertThat(signals).hasValue(1);
        assertThat(integration.occurrences())
                .singleElement()
                .satisfies(occurrence -> assertThat(occurrence.event().description())
                        .isEqualTo("The [SELECT p FROM Post p WHERE p.title = ?] query was slow."));
        environment.setProperty("bootui.expose-values", "METADATA_ONLY");
        assertThat(integration.occurrences())
                .singleElement()
                .satisfies(occurrence ->
                        assertThat(occurrence.event().description()).isNull());

        integration.clearOccurrences();
        assertThat(integration.occurrences()).isEmpty();
        assertThat(signals).hasValue(2);
        integration.destroy();
        assertThat(signals).hasValue(3);
    }

    @Test
    void labelsUnitsByBeanNameAndAttachesEachInstanceOnce() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        HypersistenceOptimizer inner = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        inner.publish(new MappingEvent());
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("orderOptimizer", optimizer);
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, new MockEnvironment());

        integration.postProcessAfterInitialization(optimizer, "orderOptimizer");
        integration.afterSingletonsInstantiated();
        integration.postProcessAfterInitialization(inner, "(inner bean)#1");

        assertThat(optimizer.config().getEventHandlers()).hasSize(2);
        assertThat(integration.active()).isTrue();
        await().untilAsserted(() -> assertThat(
                        integration.report(OptimizerScope.HIBERNATE).findings())
                .extracting(OptimizerFindingDto::unit)
                .containsExactlyInAnyOrder("orderOptimizer", "unit-1"));
        integration.destroy();
    }

    @Test
    void staysDetachedWhenTheIntegrationIsDisabled() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.registerSingleton("optimizer", optimizer);
        SpringHypersistenceOptimizerIntegration integration = integration(
                beanFactory,
                new MockEnvironment().withProperty(SpringHypersistenceOptimizerIntegration.ENABLED_PROPERTY, "false"));

        integration.postProcessAfterInitialization(optimizer, "optimizer");
        integration.afterSingletonsInstantiated();
        optimizer.publish(new QueryEvent(5));

        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        assertThat(integration.active()).isFalse();
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.occurrences()).isEmpty();
        integration.destroy();
    }

    @Test
    void doesNothingWhenTheOptimizerIsAbsent() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        beanFactory.setBeanClassLoader(new FilteredClassLoader("io.hypersistence.optimizer"));
        beanFactory.registerSingleton("optimizer", new HypersistenceOptimizer());
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, new MockEnvironment());

        integration.afterSingletonsInstantiated();

        assertThat(integration.active()).isFalse();
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.occurrences()).isEmpty();
        integration.destroy();
    }

    @Test
    void doesNotEagerlyCreateLazyOptimizerBeans() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        RootBeanDefinition lazy = new RootBeanDefinition(HypersistenceOptimizer.class);
        lazy.setLazyInit(true);
        beanFactory.registerBeanDefinition("optimizer", lazy);
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, new MockEnvironment());

        integration.afterSingletonsInstantiated();

        assertThat(beanFactory.containsSingleton("optimizer")).isFalse();
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        HypersistenceOptimizer optimizer = beanFactory.getBean("optimizer", HypersistenceOptimizer.class);
        integration.postProcessAfterInitialization(optimizer, "optimizer");
        optimizer.publish(new QueryEvent(1));
        assertThat(integration.occurrences()).hasSize(1);
        integration.destroy();
    }

    @Test
    void routesDatabaseFindingsToTheDatabasePanelAndHonorsEachPanelPolicy() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        optimizer.publish(new MappingEvent());
        optimizer.publish(new StatementTimeoutEvent());
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        MockEnvironment environment = new MockEnvironment();
        SpringHypersistenceOptimizerIntegration integration = integration(beanFactory, environment);

        integration.postProcessAfterInitialization(optimizer, "optimizer");

        await().untilAsserted(() -> assertThat(
                        integration.report(OptimizerScope.DATABASE).findings())
                .extracting(OptimizerFindingDto::eventType)
                .containsExactly("StatementTimeoutEvent"));
        assertThat(integration.report(OptimizerScope.HIBERNATE).findings())
                .extracting(OptimizerFindingDto::eventType)
                .containsExactly("MappingEvent");

        environment.setProperty("bootui.panels.hibernate.enabled", "false");
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.report(OptimizerScope.DATABASE)).isNotNull();
        optimizer.publish(new QueryEvent(5));
        assertThat(integration.occurrences()).isEmpty();
        assertThat(integration.active()).isFalse();
        integration.destroy();
    }

    @Test
    void staysDetachedWhileNeitherPanelThatShowsOptimizerFindingsIsEnabled() {
        HypersistenceOptimizer optimizer = new HypersistenceOptimizer();
        SpringHypersistenceOptimizerIntegration integration = integration(
                new DefaultListableBeanFactory(),
                new MockEnvironment()
                        .withProperty("bootui.panels.hibernate.enabled", "false")
                        .withProperty("bootui.panels.database-advisor.enabled", "false"));

        integration.postProcessAfterInitialization(optimizer, "optimizer");

        assertThat(optimizer.config().getEventHandlers()).hasSize(1);
        assertThat(integration.report(OptimizerScope.HIBERNATE)).isNull();
        assertThat(integration.report(OptimizerScope.DATABASE)).isNull();
        integration.destroy();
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

    private static SpringHypersistenceOptimizerIntegration integration(
            DefaultListableBeanFactory beanFactory, MockEnvironment environment) {
        SpringHypersistenceOptimizerIntegration integration = new SpringHypersistenceOptimizerIntegration();
        integration.setEnvironment(environment);
        integration.setBeanFactory(beanFactory);
        return integration;
    }

    private static final class MappingEvent implements Event {
        @Override
        public Priority getPriority() {
            return Priority.MAJOR;
        }

        @Override
        public String getDescription() {
            return "The [author] attribute in the [Book] entity uses FetchType.EAGER.";
        }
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
            return "The [SELECT p FROM Post p WHERE p.title = 'secret title'] query was slow.";
        }

        @Override
        public long getDurationMillis() {
            return duration;
        }
    }
}
