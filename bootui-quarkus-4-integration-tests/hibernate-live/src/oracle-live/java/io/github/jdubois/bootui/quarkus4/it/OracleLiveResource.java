package io.github.jdubois.bootui.quarkus4.it;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.testcontainers.oracle.OracleContainer;

/**
 * Opt-in disposable server; compiled only by -Poracle-live. A missing Docker daemon is a test failure, never a skip.
 */
public final class OracleLiveResource implements QuarkusTestResourceLifecycleManager {

    /** Override with {@code -Dbootui.oracle.image=gvenzl/oracle-free:23-slim} to run this contract on another image. */
    public static final String IMAGE =
            System.getProperty("bootui.oracle.image", "gvenzl/oracle-free:23-slim-faststart");

    private OracleContainer oracle;

    @Override
    public Map<String, String> start() {
        oracle = new OracleContainer(IMAGE)
                .withUsername("bootui_app")
                .withPassword("disposable-fixture-only")
                .withStartupTimeout(Duration.ofMinutes(3));
        try {
            oracle.start();
            Map<String, String> config = new LinkedHashMap<>();
            config.put("quarkus.datasource.jdbc.url", oracle.getJdbcUrl());
            config.put("quarkus.datasource.username", oracle.getUsername());
            config.put("quarkus.datasource.password", oracle.getPassword());
            return config;
        } catch (Exception failure) {
            stop();
            throw new IllegalStateException("Required Oracle live fixture could not start", failure);
        }
    }

    @Override
    public void stop() {
        if (oracle != null) {
            oracle.stop();
            oracle = null;
        }
    }
}
