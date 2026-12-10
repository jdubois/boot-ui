package io.github.jdubois.bootui.autoconfigure.transactions;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.txabsence.SampleApplicationEvent;
import io.github.jdubois.bootui.autoconfigure.BootUiApplicationEventMulticasterAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.BootUiReactiveAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.mcp.BootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveTransactionsController;
import io.github.jdubois.bootui.autoconfigure.web.PanelsController;
import io.github.jdubois.bootui.core.dto.TransactionReport;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

/**
 * Verifies that {@code bootui-spring-boot-starter} starts cleanly and serves panels, unavailable
 * transaction responses, MCP tool catalogs, and application-event journal hooks on both servlet
 * and reactive stacks when {@code org.springframework:spring-tx} is absent from the classpath.
 */
class TransactionsAbsenceTest {

    private static FilteredClassLoader withoutSpringTx() {
        return new FilteredClassLoader("org.springframework.transaction", "org.springframework.dao");
    }

    @Test
    void servletContextStartsAndServesPanelsTransactionsAndMcpWithoutSpringTx() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        BootUiAutoConfiguration.class, BootUiApplicationEventMulticasterAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .withClassLoader(withoutSpringTx())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("bootUiTransactionExecutionListener");
                    assertThat(context).doesNotHaveBean("bootUiTransactionManagerListenerRegistrar");

                    var txPanel = context.getBean(PanelsController.class).panels().panels().stream()
                            .filter(p -> BootUiPanels.TRANSACTIONS.equals(p.id()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(txPanel.available()).isFalse();
                    assertThat(txPanel.unavailableReason())
                            .isEqualTo("No configurable transaction manager bean is available");

                    TransactionReport report =
                            context.getBean(TransactionsController.class).trace();
                    assertThat(report.available()).isFalse();
                    assertThat(report.unavailableReason())
                            .isEqualTo("No configurable transaction manager bean is available");

                    assertThat(context.getBean(BootUiMcpTools.class).tools())
                            .extracting(McpTool::name)
                            .doesNotContain("get_transactions");

                    context.publishEvent(new SampleApplicationEvent("ok"));
                });
    }

    @Test
    void reactiveContextStartsAndServesPanelsTransactionsAndMcpWithoutSpringTx() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        BootUiReactiveAutoConfiguration.class,
                        BootUiApplicationEventMulticasterAutoConfiguration.class))
                .withPropertyValues("bootui.enabled=ON")
                .withClassLoader(withoutSpringTx())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("bootUiTransactionExecutionListener");
                    assertThat(context).doesNotHaveBean("bootUiTransactionManagerListenerRegistrar");

                    var txPanel = context.getBean(PanelsController.class).panels().panels().stream()
                            .filter(p -> BootUiPanels.TRANSACTIONS.equals(p.id()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(txPanel.available()).isFalse();

                    TransactionReport report = context.getBean(ReactiveTransactionsController.class)
                            .trace();
                    assertThat(report.available()).isFalse();
                    assertThat(report.unavailableReason())
                            .isEqualTo("No configurable transaction manager bean is available");

                    assertThat(context.getBean(ReactiveBootUiMcpTools.class).tools())
                            .extracting(McpTool::name)
                            .doesNotContain("get_transactions");

                    context.publishEvent(new SampleApplicationEvent("ok"));
                });
    }
}
