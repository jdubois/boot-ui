package io.github.jdubois.bootui.autoconfigure.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.BootUiReactiveAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.databaseadvisor.DatabaseAdvisorController;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * The Hypersistence Optimizer bean post-processor is opt-in: an application without the Optimizer, or one that does not
 * set {@code bootui.hypersistence-optimizer.enabled=true}, gets no per-bean hook, and the advisor reports keep
 * {@code optimizer: null}.
 */
class HypersistenceOptimizerAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class))
            .withPropertyValues("bootui.enabled=ON");

    @Test
    void registersNoPostProcessorWhenTheOptimizerIsAbsent() {
        runner.withClassLoader(new FilteredClassLoader("io.hypersistence.optimizer"))
                .withPropertyValues("bootui.hypersistence-optimizer.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SpringHypersistenceOptimizerIntegration.class);
                    assertReportsHaveNoOptimizerSection(context);
                });
    }

    @Test
    void registersNoPostProcessorUnlessTheIntegrationIsEnabled() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(SpringHypersistenceOptimizerIntegration.class);
            assertReportsHaveNoOptimizerSection(context);
        });
        runner.withPropertyValues("bootui.hypersistence-optimizer.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(SpringHypersistenceOptimizerIntegration.class));
    }

    @Test
    void registersThePostProcessorWhenTheOptimizerIsPresentAndEnabled() {
        runner.withPropertyValues("bootui.hypersistence-optimizer.enabled=true").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(SpringHypersistenceOptimizerIntegration.class);
            // Nothing is attached yet, so the report still has no Optimizer section.
            assertReportsHaveNoOptimizerSection(context);
        });
    }

    @Test
    void appliesTheSameConditionsOnWebFlux() {
        ReactiveWebApplicationContextRunner reactive = new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON");
        reactive.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(SpringHypersistenceOptimizerIntegration.class);
            assertThat(context.getBean(HibernateController.class).hibernate().optimizer())
                    .isNull();
        });
        reactive.withClassLoader(new FilteredClassLoader("io.hypersistence.optimizer"))
                .withPropertyValues("bootui.hypersistence-optimizer.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(SpringHypersistenceOptimizerIntegration.class));
        reactive.withPropertyValues("bootui.hypersistence-optimizer.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(SpringHypersistenceOptimizerIntegration.class));
    }

    private static void assertReportsHaveNoOptimizerSection(AssertableWebApplicationContext context) {
        assertThat(context).hasSingleBean(HibernateController.class);
        HibernateReport report = context.getBean(HibernateController.class).hibernate();
        assertThat(report).isNotNull();
        assertThat(report.optimizer()).isNull();
        if (context.getBeanNamesForType(DatabaseAdvisorController.class).length > 0) {
            assertThat(context.getBean(DatabaseAdvisorController.class)
                            .databaseAdvisor()
                            .optimizer())
                    .isNull();
        }
    }
}
