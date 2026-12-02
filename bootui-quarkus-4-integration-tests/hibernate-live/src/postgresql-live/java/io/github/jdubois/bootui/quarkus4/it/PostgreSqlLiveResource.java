package io.github.jdubois.bootui.quarkus4.it;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.LinkedHashMap;
import java.util.Map;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Opt-in disposable server; compiled only by -Ppostgresql-live. A missing Docker daemon is a test failure,
 * never a skip.
 */
public final class PostgreSqlLiveResource implements QuarkusTestResourceLifecycleManager {

    /** Override with {@code -Dbootui.postgresql.image=postgres:17-alpine} to run this contract against another line. */
    public static final String IMAGE = System.getProperty("bootui.postgresql.image", "postgres:18-alpine");

    private PostgreSQLContainer postgres;

    @Override
    public Map<String, String> start() {
        postgres = new PostgreSQLContainer(IMAGE)
                .withDatabaseName("bootui_hibernate")
                .withUsername("bootui_app")
                .withPassword("disposable-fixture-only");
        try {
            postgres.start();
            Map<String, String> config = new LinkedHashMap<>();
            config.put("quarkus.datasource.jdbc.url", postgres.getJdbcUrl());
            config.put("quarkus.datasource.username", postgres.getUsername());
            config.put("quarkus.datasource.password", postgres.getPassword());
            return config;
        } catch (Exception failure) {
            stop();
            throw new IllegalStateException("Required PostgreSQL live fixture could not start", failure);
        }
    }

    @Override
    public void stop() {
        if (postgres != null) {
            postgres.stop();
            postgres = null;
        }
    }
}
