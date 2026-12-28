package io.github.jdubois.bootui.autoconfigure.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.jdubois.bootui.autoconfigure.BootUiAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.BootUiReactiveAutoConfiguration;
import io.github.jdubois.bootui.autoconfigure.architecture.ArchitectureController;
import io.github.jdubois.bootui.autoconfigure.config.BootUiOverridesPropertySource;
import io.github.jdubois.bootui.autoconfigure.web.OverviewController;
import io.github.jdubois.bootui.autoconfigure.web.PanelsController;
import io.github.jdubois.bootui.autoconfigure.web.VulnerabilitiesController;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolSchema;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

class BootUiMcpAutoConfigurationTests {

    private static final Map<String, List<String>> BOUNDED_ACTIONS_BY_PANEL = Map.of(
            BootUiPanels.SQL_TRACE,
            List.of("clear_sql_traces", "pause_sql_trace_recording", "resume_sql_trace_recording"),
            BootUiPanels.TRANSACTIONS,
            List.of("clear_transactions", "pause_transaction_recording", "resume_transaction_recording"),
            BootUiPanels.TRACES,
            List.of("clear_traces"),
            BootUiPanels.REST_CLIENT_TRACE,
            List.of("clear_rest_client_traces", "pause_rest_client_recording", "resume_rest_client_recording"),
            BootUiPanels.EXCEPTIONS,
            List.of("clear_exceptions"),
            BootUiPanels.HEAP_DUMP,
            List.of("analyze_heap_dump"));

    private final WebApplicationContextRunner runner =
            new WebApplicationContextRunner().withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class));

    @Test
    void invalidAllowlistFailsActiveStartupBeforeMcpIsEnabled() {
        for (String value : List.of(
                "=",
                "=get_overview,",
                "=get_overview,typo",
                "[0]=get_overview",
                ".tools=get_overview",
                "=${missing.mcp.tools}")) {
            String key = "bootui.mcp.allowlist" + value;
            runner.withPropertyValues("bootui.enabled=ON", key).run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining("bootui.mcp.allowlist");
            });
            new ReactiveWebApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                    .withPropertyValues("bootui.enabled=ON", key)
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasStackTraceContaining("bootui.mcp.allowlist");
                    });
        }
        runner.withPropertyValues("bootui.enabled=OFF", "bootui.mcp.allowlist=invalid")
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(BootUiMcpService.class));
    }

    @Test
    void rejectsRetainedNullsRawCollectionsAndLookupOnlyIndexesBeforeBindingCanHideThem() {
        String key = "bootui.mcp.allowlist";
        PropertySource<?> indexed = new PropertySource<>("lookup-only", "") {
            @Override
            public Object getProperty(String name) {
                return name.equals(key + "[0]") ? "get_overview" : null;
            }
        };
        for (var source : List.of(
                indexed,
                new MapPropertySource("retained-null", Collections.singletonMap(key, null)),
                new MapPropertySource("raw-list", Map.of(key, List.of("get_overview"))),
                new MapPropertySource("raw-array", Map.of(key, new String[] {"get_overview"})))) {
            runner.withPropertyValues("bootui.enabled=ON")
                    .withInitializer(context ->
                            context.getEnvironment().getPropertySources().addFirst(source))
                    .run(context -> {
                        assertThat(context).hasFailed();
                        assertThat(context.getStartupFailure()).hasStackTraceContaining(key);
                    });
        }
    }

    @Test
    void allowlistPlaceholdersIgnorePersistedConsoleOverrides() {
        runner.withPropertyValues("bootui.enabled=ON")
                .withInitializer(context -> {
                    var sources = context.getEnvironment().getPropertySources();
                    sources.addLast(new MapPropertySource(
                            "operator",
                            Map.of("bootui.mcp.allowlist", "${app.mcp.tools}", "app.mcp.tools", "get_overview")));
                    sources.addFirst(new BootUiOverridesPropertySource(
                            Map.of("app.mcp.tools", "get_overview,clear_exceptions")));
                })
                .run(context -> {
                    assertThat(context.getEnvironment().getProperty("app.mcp.tools"))
                            .isEqualTo("get_overview,clear_exceptions");
                    assertThat(context.getBean(BootUiMcpService.class)
                                    .dispatcher()
                                    .tools())
                            .extracting(McpTool::name)
                            .containsExactly("get_overview");
                });
    }

    @Test
    void reactiveStatusControllerReplacementDoesNotDisableStartupValidation() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withBean("bootUiReactiveMcpServerController", Object.class, Object::new)
                .withPropertyValues("bootui.enabled=ON", "bootui.mcp.allowlist=unknown")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("bootui.mcp.allowlist");
                });
    }

    @Test
    void yamlScalarRestrictsToolsButAnIndexedSequenceCannotBeMistakenForAbsence() throws Exception {
        for (String value : List.of("\"get_overview\"", "[get_overview]", "[]", "\"\"")) {
            String yaml = "bootui:\n  mcp:\n    allowlist: " + value;
            var sources = new YamlPropertySourceLoader()
                    .load("test-yaml", new ByteArrayResource(yaml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            runner.withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON")
                    .withInitializer(
                            context -> sources.forEach(context.getEnvironment().getPropertySources()::addFirst))
                    .run(context -> {
                        if (value.equals("\"get_overview\"")) {
                            assertThat(context.getBean(BootUiMcpService.class)
                                            .dispatcher()
                                            .tools())
                                    .extracting(McpTool::name)
                                    .containsExactly("get_overview");
                        } else {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure()).hasStackTraceContaining("bootui.mcp.allowlist");
                        }
                    });
        }
    }

    @Test
    void environmentReplacesTheWholeAllowlistAndCannotClearIt() {
        for (String value : List.of("get_overview", "")) {
            runner.withPropertyValues("bootui.enabled=ON", "bootui.mcp.allowlist=architecture_scan")
                    .withInitializer(context -> context.getEnvironment()
                            .getPropertySources()
                            .addFirst(new SystemEnvironmentPropertySource(
                                    "systemEnvironment", Map.of("BOOTUI_MCP_ALLOWLIST", value))))
                    .run(context -> {
                        if (value.isEmpty()) {
                            assertThat(context).hasFailed();
                            assertThat(context.getStartupFailure()).hasStackTraceContaining("bootui.mcp.allowlist");
                        } else {
                            assertThat(context.getBean(BootUiMcpService.class)
                                            .dispatcher()
                                            .tools())
                                    .extracting(McpTool::name)
                                    .containsExactly("get_overview");
                        }
                    });
        }
    }

    private WebApplicationContextRunner webMvcRunner() {
        return new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DispatcherServletAutoConfiguration.class,
                        WebMvcAutoConfiguration.class,
                        BootUiAutoConfiguration.class));
    }

    @Test
    void enablingBootUiAloneDoesNotImplyDevelopment() {
        runner.withPropertyValues("bootui.enabled=ON").run(context -> {
            assertThat(context).hasSingleBean(BootUiMcpController.class);
            assertThat(context).hasSingleBean(BootUiMcpService.class);
            assertThat(context).hasSingleBean(BootUiMcpTools.class);
            assertThat(context).hasSingleBean(McpServerState.class);
            assertThat(context.getBean(McpServerState.class).isEnabled()).isFalse();
        });
    }

    @Test
    void localDevelopmentStartsMcpWithoutAnOverrideOnBothStacks() {
        runner.withPropertyValues("spring.profiles.active=local").run(context -> {
            var state = context.getBean(McpServerState.class);
            assertThat(state.isEnabled()).isTrue();
            assertThat(state.overridden()).isFalse();
            state.setEnabled(false);
            assertThat(state.overridden()).isTrue();
        });
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withPropertyValues("spring.profiles.active=sandbox", "bootui.enabled-profiles=sandbox")
                .run(context -> assertThat(context.getBean(McpServerState.class).isEnabled())
                        .isTrue());
    }

    @Test
    void remoteAccessProfileRestrictionsAndExplicitModesPreventAutomaticStartup() {
        for (String property : List.of(
                "bootui.allow-non-localhost=true",
                "bootui.trusted-proxies[0]=192.0.2.0/24",
                "bootui.trust-container-gateway=AUTO",
                "bootui.disabled-profiles=dev",
                "bootui.mcp.enabled=OFF",
                "bootui.mcp.enabled=AUTO",
                "bootui.mcp.enabled=")) {
            runner.withPropertyValues("bootui.enabled=ON", "spring.profiles.active=dev", property)
                    .run(context -> assertThat(
                                    context.getBean(McpServerState.class).isEnabled())
                            .as(property)
                            .isFalse());
        }
        runner.withPropertyValues(
                        "bootui.enabled=ON",
                        "spring.profiles.active=dev,production",
                        "bootui.disabled-profiles=staging")
                .run(context -> assertThat(context.getBean(McpServerState.class).isEnabled())
                        .isFalse());
        runner.withPropertyValues(
                        "spring.profiles.active=dev", "bootui.allow-non-localhost=true", "bootui.mcp.enabled=ON")
                .run(context -> assertThat(context.getBean(McpServerState.class).isEnabled())
                        .isTrue());
    }

    @Test
    void mcpServerIsEnabledWhenConfigured() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON").run(context -> {
            assertThat(context).hasSingleBean(BootUiMcpController.class);
            assertThat(context).hasSingleBean(BootUiMcpService.class);
            assertThat(context.getBean(McpServerState.class).isEnabled()).isTrue();
            assertThat(context.getBean(BootUiMcpTools.class).tools()).isNotEmpty();
        });
    }

    @Test
    void passiveCatalogCoversEveryAvailablePanelExceptExplicitExclusions() {
        runner.withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON").run(context -> {
            Set<String> availablePanels = context.getBean(PanelsController.class).panels().panels().stream()
                    .filter(panel -> panel.available())
                    .map(panel -> panel.id())
                    .collect(Collectors.toSet());
            Set<String> expectedPanels = availablePanels.stream()
                    // Runtime Insights' agent tools arrive with docs/PLAN-v2.md M3-7.
                    .filter(panel -> !Set.of(
                                    BootUiPanels.HTTP_PROBE,
                                    BootUiPanels.MCP_SERVER,
                                    BootUiPanels.CLI,
                                    BootUiPanels.TAILSCALE_ACCESS,
                                    BootUiPanels.RUNTIME_INSIGHTS)
                            .contains(panel))
                    .collect(Collectors.toSet());
            List<McpTool> tools = context.getBean(BootUiMcpTools.class).tools();
            Set<String> passivePanels = tools.stream()
                    .filter(tool -> !tool.action())
                    .map(tool -> tool.panelId())
                    .collect(Collectors.toSet());

            assertThat(passivePanels).containsAll(expectedPanels);
            assertThat(tools).extracting(McpTool::panelId).doesNotContain(BootUiPanels.TAILSCALE_ACCESS);
            assertBoundedActions(tools, availablePanels);
            assertThat(tools)
                    .extracting(McpTool::name)
                    .doesNotContain(
                            "get_http_probe",
                            "get_mcp_server_status",
                            "pause_email_recording",
                            "resume_email_recording",
                            "pause_kafka_recording",
                            "resume_kafka_recording",
                            "pause_rabbitmq_recording",
                            "resume_rabbitmq_recording",
                            "pause_jms_recording",
                            "resume_jms_recording");
        });
    }

    private static void assertBoundedActions(List<McpTool> tools, Set<String> availablePanels) {
        Set<String> expected = BOUNDED_ACTIONS_BY_PANEL.entrySet().stream()
                .filter(entry -> availablePanels.contains(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream())
                .collect(Collectors.toSet());
        List<McpTool> actual = tools.stream()
                .filter(tool -> BOUNDED_ACTIONS_BY_PANEL
                        .getOrDefault(tool.panelId(), List.of())
                        .contains(tool.name()))
                .toList();

        assertThat(actual).extracting(McpTool::name).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(actual).allSatisfy(tool -> {
            assertThat(tool.action()).as(tool.name()).isTrue();
            assertThat(tool.schema()).as(tool.name()).isEqualTo(McpToolSchema.NONE);
        });
    }

    @Test
    void rpcRequestsAreRefusedWhileServerDisabled() {
        webMvcRunner().withPropertyValues("bootui.enabled=ON").run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .build();
            String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";
            mvc.perform(post("/bootui/api/mcp")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.error.code").value(-32000));
            mvc.perform(get("/bootui/api/mcp")).andExpect(status().isMethodNotAllowed());
        });
    }

    @Test
    void toggleEndpointEnablesServerAtRuntime() {
        webMvcRunner().withPropertyValues("bootui.enabled=ON").run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .build();

            mvc.perform(get("/bootui/api/mcp-server"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(false))
                    .andExpect(jsonPath("$.configuredMode").value("OFF"))
                    .andExpect(jsonPath("$.endpoint").value("/bootui/api/mcp"))
                    .andExpect(jsonPath("$.tools").isArray());

            mvc.perform(post("/bootui/api/mcp-server/toggle")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"enabled\":true}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.enabled").value(true))
                    .andExpect(jsonPath("$.overridden").value(true));

            // The JSON-RPC endpoint now serves requests.
            mvc.perform(post("/bootui/api/mcp")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.result.tools").isNotEmpty());
        });
    }

    @Test
    void getTransportEndpointReturnsMethodNotAllowed() {
        webMvcRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON")
                .run(context -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                            .build();
                    mvc.perform(get("/bootui/api/mcp")).andExpect(status().isMethodNotAllowed());
                });
    }

    @Test
    void initializeHandshakeOverHttp() {
        webMvcRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON")
                .run(context -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                            .build();
                    String body =
                            "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}";
                    mvc.perform(post("/bootui/api/mcp")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.result.serverInfo.name").value("bootui"));
                });
    }

    @Test
    void toolsListOverHttp() {
        webMvcRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON")
                .run(context -> {
                    MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                            .build();
                    String body = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}";
                    mvc.perform(post("/bootui/api/mcp")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.result.tools").isNotEmpty());
                });
    }

    @Test
    void toolsListLeavesLazyPanelControllersAndFactoryBeanCallbacksUntouched() {
        AtomicInteger factoryTypeCalls = new AtomicInteger();
        FactoryBean<Object> initializedFactory = new FactoryBean<>() {
            @Override
            public Object getObject() {
                return new Object();
            }

            @Override
            public Class<?> getObjectType() {
                factoryTypeCalls.incrementAndGet();
                return Object.class;
            }
        };
        webMvcRunner()
                .withPropertyValues("bootui.enabled=ON", "bootui.mcp.enabled=ON")
                .withInitializer(
                        context -> context.getBeanFactory().registerSingleton("probeFactoryBean", initializedFactory))
                .run(context -> {
                    ConfigurableListableBeanFactory beanFactory = context.getBeanFactory();
                    String overviewBean = beanFactory.getBeanNamesForType(OverviewController.class, false, false)[0];
                    String vulnerabilitiesBean =
                            beanFactory.getBeanNamesForType(VulnerabilitiesController.class, false, false)[0];
                    String architectureBean =
                            beanFactory.getBeanNamesForType(ArchitectureController.class, false, false)[0];
                    factoryTypeCalls.set(0);

                    SpringMcpBeanLookup lookup = SpringMcpBeanLookup.forBeanFactory(beanFactory);
                    assertThat(lookup.lazy(context.getBeanProvider(OverviewController.class), OverviewController.class))
                            .isNotNull();
                    assertThat(factoryTypeCalls).hasValue(0);

                    MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                            .build();
                    mvc.perform(post("/bootui/api/mcp")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.result.tools").isNotEmpty());

                    assertThat(beanFactory.containsSingleton(overviewBean)).isFalse();
                    assertThat(beanFactory.containsSingleton(vulnerabilitiesBean))
                            .isFalse();
                    assertThat(beanFactory.containsSingleton(architectureBean)).isFalse();
                });
    }
}
