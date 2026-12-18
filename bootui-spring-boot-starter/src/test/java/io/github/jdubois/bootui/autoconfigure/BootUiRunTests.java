package io.github.jdubois.bootui.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.autoconfigure.config.BootUiStartupEnvironmentPostProcessor;
import io.github.jdubois.bootui.autoconfigure.mcp.McpServerState;
import io.github.jdubois.bootui.autoconfigure.web.PanelsController;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.metrics.buffering.BufferingApplicationStartup;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

class BootUiRunTests {
    @TempDir
    Path root;

    private static final String PARENT =
            "launcherPid=" + ProcessHandle.current().parent().orElseThrow().pid() + "\n";

    @Test
    void onlyAValidatedSignalActivatesEarlyWithoutSettingAProfile() throws Exception {
        MockEnvironment environment = new MockEnvironment().withProperty("bootui.run", "true");
        assertThat(resolve(environment).enabled()).isFalse();
        SpringApplication application = process(environment, PARENT + "agent=true\nmcp=true\n");
        assertThat(resolve(environment).enabled()).isTrue();
        assertThat(environment.getActiveProfiles()).isEmpty();
        assertThat(environment.containsProperty("bootui.enabled")).isFalse();
        new BootUiStartupEnvironmentPostProcessor().postProcessEnvironment(environment, application);
        assertThat(application.getApplicationStartup()).isInstanceOf(BufferingApplicationStartup.class);
        assertThat(resolve(new MockEnvironment()).enabled()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "agent=true\nmcp=false",
                "launcherPid=0\nagent=true\nmcp=true",
                "launcherPid=999999999999999\nagent=false\nmcp=false",
                "{parent}agent=on\nmcp=false",
                "{parent}agent=true\nmcp=false\nextra=1",
                "{parent}agent=false\nagent=true\nmcp=true"
            })
    void rejectsIncompleteStaleOrAmbiguousSignals(String marker) {
        assertThatThrownBy(() -> process(new MockEnvironment(), marker.replace("{parent}", PARENT)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Invalid bootui run");
    }

    @Test
    void neverAcceptsAJarResourceOrAnotherJvmsSignal() throws Exception {
        String settings = PARENT + "agent=true\nmcp=true\n";
        Path jar = root.resolve("not-a-launch.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("META-INF/bootui-run.properties"));
            out.write(settings.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        MockEnvironment environment = new MockEnvironment();
        try (var loader =
                new URLClassLoader(new URL[] {jar.toUri().toURL()}, getClass().getClassLoader())) {
            SpringApplication application = new SpringApplication(new DefaultResourceLoader(loader), getClass());
            new BootUiRunEnvironmentPostProcessor(null).postProcessEnvironment(environment, application);
            assertThat(BootUiRun.launched(environment)).isFalse();
            assertThatThrownBy(() -> new BootUiRunEnvironmentPostProcessor(
                                    root.toRealPath().toString())
                            .postProcessEnvironment(environment, application))
                    .hasMessageContaining("Invalid bootui run");
            assertThat(resolve(environment).enabled()).isFalse();
        }
        Files.writeString(root.resolve("bootui-run.pid"), "0");
        assertThatThrownBy(() -> process(environment, settings)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "bootui.allow-non-localhost=true",
                "bootui.trust-container-gateway=AUTO",
                "bootui.trusted-proxies[0]=192.0.2.0/24"
            })
    void refusesRemoteExposure(String setting) {
        String[] parts = setting.split("=");
        MockEnvironment environment = new MockEnvironment().withProperty(parts[0], parts[1]);
        assertThatThrownBy(() -> process(environment, PARENT + "agent=true\nmcp=true\n"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("local-only");
    }

    @Test
    void preservesProfilePolicyAndDisabledDefaults() {
        MockEnvironment environment = new MockEnvironment();
        launch(environment, true, true);
        environment.setDefaultProfiles("production");
        assertThat(resolve(environment).inactivity()).isEqualTo(BootUiActivation.Inactivity.DISABLED_PROFILE);
        environment.setDefaultProfiles("staging");
        assertThat(resolve(environment).enabled()).isFalse();
        environment.setDefaultProfiles("default");
        environment.setProperty("bootui.enabled-profiles[0]", "sandbox");
        assertThat(resolve(environment).enabled()).isFalse();
        environment.setActiveProfiles("dev");
        assertThat(resolve(environment).enabled()).isFalse();
        environment.setActiveProfiles("sandbox");
        assertThat(resolve(environment).enabled()).isTrue();
        environment.setActiveProfiles("sandbox", "prod");
        assertThat(resolve(environment).enabled()).isFalse();
        environment.setProperty("bootui.enabled", "ON");
        BootUiActivation forced = resolve(environment);
        assertThat(forced.enabled()).isTrue();
        assertThat(BootUiRun.agentRefusal(environment, forced)).isNotNull();
        assertThat(BootUiRun.mcpState(new BootUiProperties(), environment, forced)
                        .isEnabled())
                .isFalse();
        environment.setActiveProfiles("sandbox");
        environment.setProperty("bootui.enabled", "OFF");
        assertThat(resolve(environment).enabled()).isFalse();
        environment.setProperty("bootui.enabled", "invalid");
        assertThat(resolve(environment).enabled()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OFF", "AUTO"})
    void explicitMcpModesOverrideLaunchDefaultButRemainToggleable(String mode) {
        MockEnvironment environment = new MockEnvironment().withProperty("bootui.mcp.enabled", mode);
        launch(environment, true, true);
        BootUiProperties properties = new BootUiProperties();
        properties.getMcp().setEnabled(BootUiProperties.Mode.valueOf(mode));
        McpServerState state = BootUiRun.mcpState(properties, environment, resolve(environment));
        assertThat(state.isEnabled()).isFalse();
        assertThat(state.setEnabled(true)).isTrue();
    }

    @Test
    void servletReportsLiveStateOnlyWhenReadyWithBothPrefixesAndSeparateMounts() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiAutoConfiguration.class))
                .withInitializer(context -> launch(context.getEnvironment(), true, true))
                .withPropertyValues(
                        "local.server.port=17431",
                        "server.ssl.enabled=true",
                        "server.servlet.context-path=/orders",
                        "spring.mvc.servlet.path=/mvc",
                        "bootui.path=/console",
                        "bootui.api-path=/diagnostics",
                        "bootui.cli.instance-discovery.enabled=true",
                        "bootui.cli.instances-dir=" + root.resolve("leases"))
                .run(context -> {
                    McpServerState mcp = context.getBean(McpServerState.class);
                    assertThat(mcp.isEnabled()).isTrue();
                    mcp.setEnabled(false);
                    assertThat(ready(context.getSourceApplicationContext()))
                            .containsEntry("active", "true")
                            .containsEntry("baseUrl", "https://localhost:17431")
                            .containsEntry("uiPath", "/orders/mvc/console")
                            .containsEntry("apiPath", "/orders/mvc/diagnostics")
                            .containsEntry("instanceId", RunIdentity.instanceId())
                            .containsEntry("mcp", "false")
                            .containsEntry("agent", "NOT_ATTACHED");
                });
    }

    @Test
    void reactiveVetoWinsOverExplicitEnablementAndLocksThePanel() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withInitializer(context -> launch(context.getEnvironment(), false, false))
                .withPropertyValues(
                        "bootui.mcp.enabled=ON",
                        "bootui.agent.enabled=true",
                        "bootui.cli.instance-discovery.enabled=true",
                        "bootui.cli.instances-dir=" + root.resolve("leases"),
                        "spring.webflux.base-path=/flux",
                        "local.server.port=17432")
                .run(context -> {
                    McpServerState mcp = context.getBean(McpServerState.class);
                    assertThat(mcp.setEnabled(true)).isFalse();
                    assertThat(mcp.isEnabled()).isFalse();
                    assertThat(context.getBean(PanelsController.class).panels().panels())
                            .filteredOn(panel -> panel.id().equals("mcp-server"))
                            .singleElement()
                            .satisfies(panel -> {
                                assertThat(panel.readOnly()).isTrue();
                                assertThat(panel.readOnlyReason()).contains("--no-mcp");
                            });
                    assertThat(ready(context.getSourceApplicationContext()))
                            .containsEntry("uiPath", "/flux/bootui")
                            .containsEntry("apiPath", "/flux/bootui/api")
                            .containsEntry("mcp", "false")
                            .containsEntry("agent", "DISABLED");
                });
    }

    @Test
    void disabledDiscoveryDoesNotLeakAddresses() {
        new ReactiveWebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiReactiveAutoConfiguration.class))
                .withInitializer(context -> launch(context.getEnvironment(), true, true))
                .withPropertyValues("bootui.cli.instance-discovery.enabled=false", "local.server.port=17433")
                .run(context -> assertThat(ready(context.getSourceApplicationContext()))
                        .containsEntry("active", "true")
                        .containsEntry("reason", "DISCOVERY_DISABLED")
                        .doesNotContainKeys("baseUrl", "instanceId", "apiPath", "uiPath"));
    }

    @Test
    void inactiveReadinessContainsOnlyASafeReasonAndProcessIdentity() {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(BootUiShellGuardAutoConfiguration.class))
                .withInitializer(context -> launch(context.getEnvironment(), true, true))
                .withPropertyValues("bootui.enabled=private-invalid-value")
                .run(context -> assertThat(ready(context.getSourceApplicationContext()))
                        .hasSize(3)
                        .containsEntry("active", "false")
                        .containsEntry("reason", "INVALID_CONFIGURATION"));
    }

    private SpringApplication process(MockEnvironment environment, String settings) throws Exception {
        Path launch = Files.createDirectories(root.resolve("launch"));
        Files.writeString(
                Files.createDirectories(launch.resolve("META-INF")).resolve("bootui-run.properties"), settings);
        try (var loader = new URLClassLoader(
                new URL[] {launch.toUri().toURL()}, getClass().getClassLoader())) {
            SpringApplication application = new SpringApplication(new DefaultResourceLoader(loader), getClass());
            assertThatThrownBy(() -> new BootUiRunEnvironmentPostProcessor(null)
                            .postProcessEnvironment(environment, application))
                    .hasMessageContaining("Invalid bootui run");
            assertThat(BootUiRun.launched(environment)).isFalse();
            new BootUiRunEnvironmentPostProcessor(launch.toRealPath().toString())
                    .postProcessEnvironment(environment, application);
            return application;
        }
    }

    private BootUiActivation resolve(MockEnvironment environment) {
        return BootUiActivationCondition.resolve(environment, getClass().getClassLoader());
    }

    private void launch(ConfigurableEnvironment environment, boolean agent, boolean mcp) {
        environment.getPropertySources().addLast(new BootUiRun(new LaunchSignal(root.resolve("launch"), agent, mcp)));
    }

    private Properties ready(ConfigurableApplicationContext context) throws IOException {
        Path ready = root.resolve("bootui-ready.properties");
        assertThat(ready).doesNotExist();
        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, null));
        Properties status = new Properties();
        try (var in = Files.newInputStream(ready)) {
            status.load(in);
        }
        assertThat(status)
                .containsEntry("pid", Long.toString(ProcessHandle.current().pid()));
        return status;
    }
}
