package io.github.jdubois.bootui.autoconfigure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.autoconfigure.architecture.ArchitectureController;
import io.github.jdubois.bootui.autoconfigure.databaseadvisor.DatabaseAdvisorController;
import io.github.jdubois.bootui.autoconfigure.hibernate.HibernateController;
import io.github.jdubois.bootui.autoconfigure.javaagent.JavaAgentController;
import io.github.jdubois.bootui.autoconfigure.memory.MemoryController;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveBootUiMcpTools;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveSecurityController;
import io.github.jdubois.bootui.autoconfigure.restapi.RestApiController;
import io.github.jdubois.bootui.autoconfigure.security.SecurityAdvisorOperations;
import io.github.jdubois.bootui.autoconfigure.spring.SpringController;
import io.github.jdubois.bootui.autoconfigure.web.BuildAdvisorController;
import io.github.jdubois.bootui.core.dto.JavaAgentReport;
import io.github.jdubois.bootui.core.dto.JavaAgentSensorSwitchRequest;
import io.github.jdubois.bootui.engine.mcp.McpArguments;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog.Stack;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pins each Spring registry to {@link McpToolCatalog}.
 *
 * <p>The catalog is what the {@code bootui} CLI command tree and the {@code /bootui/api/cli} facade are
 * generated from, so a tool that exists in a registry but not in the catalog — or vice versa — would silently
 * be unreachable from the CLI. These tests make that condition a build failure instead.
 */
class McpToolCatalogParityTests {

    @Test
    void adapterSuspendablesHaveAnExplicitMetadataClassification() {
        var classes = new com.tngtech.archunit.core.importer.ClassFileImporter()
                .withImportOption(com.tngtech.archunit.core.importer.ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("io.github.jdubois.bootui.autoconfigure");
        for (var type : classes) {
            if (type.isInterface()
                    || type.getModifiers().contains(com.tngtech.archunit.core.domain.JavaModifier.ABSTRACT)
                    || !type.isAssignableTo(io.github.jdubois.bootui.spi.LowFootprintSuspendable.class)) {
                continue;
            }
            var part = (io.github.jdubois.bootui.spi.LowFootprintSuspendable)
                    mock(type.reflect(), org.mockito.Answers.CALLS_REAL_METHODS);
            assertThat(io.github.jdubois.bootui.engine.mcp.McpLowFootprint.classifiedComponents())
                    .as(type.getName())
                    .contains(part.suspendId());
        }
    }

    @Test
    void bothSpringStacksForwardEveryAdvisorPageArgumentToTheirNativeController() {
        for (Class<?> registry : List.of(BootUiMcpTools.class, ReactiveBootUiMcpTools.class)) {
            Map<String, Class<?>> controllerTypes = Map.of(
                    "architecture", ArchitectureController.class,
                    "hibernate", HibernateController.class,
                    "spring", SpringController.class,
                    "rest_api", RestApiController.class,
                    "memory", MemoryController.class,
                    "build_advisor", BuildAdvisorController.class,
                    "security",
                            registry == BootUiMcpTools.class
                                    ? SecurityAdvisorOperations.class
                                    : ReactiveSecurityController.class,
                    "database_advisor", DatabaseAdvisorController.class);
            Map<Class<?>, Object> controllers = new LinkedHashMap<>();
            controllerTypes.values().forEach(type -> controllers.put(type, mock(type)));
            List<McpTool> tools = McpToolsRegistryFixture.maximalRegistry(registry, "tools", controllers);
            controllerTypes.forEach((advisor, controllerType) -> {
                tools.stream()
                        .filter(tool -> tool.name().equals("get_" + advisor + "_rule_violations"))
                        .findFirst()
                        .orElseThrow()
                        .invoke(new McpArguments(null, 7, "RULE-1", "scan-1", 22));
                assertThat(mockingDetails(controllers.get(controllerType)).getInvocations())
                        .as("%s %s controller invocation", registry.getSimpleName(), advisor)
                        .singleElement()
                        .satisfies(invocation -> {
                            assertThat(invocation.getMethod().getName()).isEqualTo("ruleViolations");
                            assertThat(invocation.getArguments()).containsExactly("RULE-1", "scan-1", 22, 7);
                        });
            });
        }
    }

    @Test
    void bothSpringStacksRouteAgentSensorActionsThroughTheJavaAgentController() {
        for (Class<?> registry : List.of(BootUiMcpTools.class, ReactiveBootUiMcpTools.class)) {
            JavaAgentController javaAgent = mock(JavaAgentController.class);
            when(javaAgent.switchSensor(anyString(), any())).thenReturn(agentReport());
            List<McpTool> tools = McpToolsRegistryFixture.maximalRegistry(
                    registry, "tools", Map.of(JavaAgentController.class, javaAgent));

            tools.stream()
                    .filter(tool -> tool.name().equals("enable_agent_sensor"))
                    .findFirst()
                    .orElseThrow()
                    .invoke(new McpArguments(null, 100, "security-sinks"));
            tools.stream()
                    .filter(tool -> tool.name().equals("disable_agent_sensor"))
                    .findFirst()
                    .orElseThrow()
                    .invoke(new McpArguments(null, 100, "security-sinks"));

            verify(javaAgent).switchSensor("security-sinks", new JavaAgentSensorSwitchRequest(true));
            verify(javaAgent).switchSensor("security-sinks", new JavaAgentSensorSwitchRequest(false));
        }
    }

    private static JavaAgentReport agentReport() {
        return new JavaAgentReport(
                JavaAgentReport.ARMED,
                null,
                "2.0.0",
                "2.0.0",
                1,
                1,
                "21",
                "javaagent",
                null,
                null,
                null,
                null,
                List.of(),
                List.of(),
                null,
                null,
                List.of(),
                List.of(),
                null);
    }

    @Test
    void springMvcRegistryAdvertisesExactlyTheCatalog() {
        assertThat(names(springMvcTools()))
                .containsExactlyInAnyOrderElementsOf(McpToolCatalog.namesFor(Stack.SPRING_MVC));
    }

    @Test
    void reactiveRegistryAdvertisesExactlyTheCatalog() {
        assertThat(names(reactiveTools()))
                .containsExactlyInAnyOrderElementsOf(McpToolCatalog.namesFor(Stack.SPRING_WEBFLUX));
    }

    @Test
    void springMvcRegistryMatchesTheCatalogSchemaPanelAndActionKind() {
        assertCatalogShape(springMvcTools(), Stack.SPRING_MVC);
    }

    @Test
    void reactiveRegistryMatchesTheCatalogSchemaPanelAndActionKind() {
        assertCatalogShape(reactiveTools(), Stack.SPRING_WEBFLUX);
    }

    private static void assertCatalogShape(List<McpTool> tools, Stack stack) {
        assertThat(tools).isNotEmpty();
        assertThat(tools).allSatisfy(tool -> {
            McpToolCatalog.Entry entry = McpToolCatalog.require(tool.name(), stack);
            assertThat(tool.schema()).as("%s schema", tool.name()).isEqualTo(entry.schema());
            assertThat(tool.panelId()).as("%s panel", tool.name()).isEqualTo(entry.panelId());
            assertThat(tool.action()).as("%s action", tool.name()).isEqualTo(entry.action());
        });
    }

    private static List<McpTool> springMvcTools() {
        return McpToolsRegistryFixture.maximalRegistry(BootUiMcpTools.class, "tools");
    }

    private static List<McpTool> reactiveTools() {
        return McpToolsRegistryFixture.maximalRegistry(ReactiveBootUiMcpTools.class, "tools");
    }

    private static List<String> names(List<McpTool> tools) {
        return tools.stream().map(McpTool::name).toList();
    }
}
