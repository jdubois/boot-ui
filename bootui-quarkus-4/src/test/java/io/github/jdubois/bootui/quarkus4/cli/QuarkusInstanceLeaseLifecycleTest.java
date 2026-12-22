package io.github.jdubois.bootui.quarkus4.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.quarkus4.QuarkusApplicationInfo;
import io.github.jdubois.bootui.quarkus4.QuarkusServerPortSupplier;
import io.quarkus.runtime.LaunchMode;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.eclipse.microprofile.config.Config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QuarkusInstanceLeaseLifecycleTest {

    @TempDir
    Path tempDir;

    private static Config config(Map<String, String> properties) {
        return new SmallRyeConfigBuilder()
                .withSources(new PropertiesConfigSource(properties, "test", 1000))
                .build();
    }

    @Test
    void launchReportsResolvedMountsAndActualState() throws Exception {
        Config config = config(Map.of(
                "quarkus.http.root-path", "/orders/", "bootui.path", "/console", "bootui.api-path", "/diagnostics"));
        LaunchSignal launch = new LaunchSignal(tempDir.resolve("launch"), true, true);
        QuarkusRun.ready(launch, config, true, 18090, false, "ARMED");
        Properties status = new Properties();
        try (var input = Files.newInputStream(tempDir.resolve("bootui-ready.properties"))) {
            status.load(input);
        }
        assertThat(status)
                .containsEntry("active", "true")
                .containsEntry("pid", Long.toString(ProcessHandle.current().pid()))
                .containsEntry("instanceId", RunIdentity.instanceId())
                .containsEntry("baseUrl", "http://localhost:18090")
                .containsEntry("uiPath", "/orders/console")
                .containsEntry("apiPath", "/orders/diagnostics")
                .containsEntry("agent", "ARMED")
                .containsEntry("mcp", "false");
    }

    @Test
    void enabledByDefaultInDevelopmentAndDisabledByDefaultInTestLaunchMode() {
        Config empty = config(Map.of("bootui.cli.instances-dir", tempDir.toString()));
        QuarkusServerPortSupplier portSupplier = new QuarkusServerPortSupplier(empty) {
            @Override
            public int localServerPort() {
                return 18090;
            }
        };
        QuarkusApplicationInfo appInfo = new QuarkusApplicationInfo(empty);
        BootUiCliProducer producer = new BootUiCliProducer(empty, portSupplier, appInfo);

        assertThat(producer.registerLeaseIfEligible(LaunchMode.TEST)).isNull();
        assertThat(producer.registerLeaseIfEligible(LaunchMode.NORMAL)).isNull();
        Path devLease = producer.registerLeaseIfEligible(LaunchMode.DEVELOPMENT);
        assertThat(devLease).isNotNull().exists();
        producer.closeLease();
        assertThat(devLease).doesNotExist();
    }

    @Test
    void writesLeaseWithResolvedPortAndRootPathAndDeletesOnClose() throws Exception {
        Config cfg = config(Map.of(
                "quarkus.application.name",
                "quarkus-billing",
                "quarkus.http.port",
                "18090",
                "quarkus.http.root-path",
                "/api-root",
                "bootui.path",
                "/console",
                "bootui.cli.instance-discovery.enabled",
                "true",
                "bootui.cli.instances-dir",
                tempDir.toString()));
        QuarkusServerPortSupplier portSupplier = new QuarkusServerPortSupplier(cfg) {
            @Override
            public int localServerPort() {
                return 18090;
            }
        };
        QuarkusApplicationInfo appInfo = new QuarkusApplicationInfo(cfg);
        BootUiCliProducer producer = new BootUiCliProducer(cfg, portSupplier, appInfo);

        Path written = producer.registerLeaseIfEligible(LaunchMode.TEST);
        assertThat(written).isNotNull().exists();
        String json = Files.readString(written);
        assertThat(json)
                .contains("\"instanceId\": \"" + RunIdentity.instanceId() + "\"")
                .contains("\"runId\": \"" + appInfo.run().id() + "\"")
                .contains("\"appName\": \"quarkus-billing\"")
                .contains("\"framework\": \"Quarkus\"")
                .contains("\"baseUrl\": \"http://localhost:18090\"")
                .contains("\"apiPath\": \"/api-root/console/api\"");

        producer.closeLease();
        assertThat(written).doesNotExist();
    }
}
