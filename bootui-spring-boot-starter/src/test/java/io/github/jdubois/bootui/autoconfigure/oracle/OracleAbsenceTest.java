package io.github.jdubois.bootui.autoconfigure.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.BootUiReactiveAutoConfiguration;
import io.github.jdubois.bootui.engine.oracle.OracleInsightService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class OracleAbsenceTest {

    @Test
    void servletStartsWithoutADriverOrDatasource() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("oracle.jdbc"))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(OracleInsightService.class);
                    OracleController controller = context.getBean(OracleController.class);
                    assertThat(controller.report().status()).isEqualTo("NOT_READ");
                    assertThat(controller.read().status()).isEqualTo("DISABLED");
                });
    }

    @Test
    void webFluxStartsWithoutADriverOrDatasource() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader("oracle.jdbc"))
                .withPropertyValues("bootui.enabled=ON")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(OracleInsightService.class);
                    assertThat(context.getBean(OracleController.class).report().status())
                            .isEqualTo("NOT_READ");
                });
    }
}
