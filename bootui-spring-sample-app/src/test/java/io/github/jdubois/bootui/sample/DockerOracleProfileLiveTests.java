package io.github.jdubois.bootui.sample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;
import liquibase.integration.spring.SpringLiquibase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Tests the primary-database profile against Oracle Database Free, using a local cache instead of Redis.
 * Kafka and AI are disabled by the profile itself, not by test-only exclusions.
 */
@Tag("oracle-live")
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = BootUiSampleApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.profiles.active=docker-oracle",
            "spring.docker.compose.enabled=false",
            "spring.cache.type=simple",
            "management.health.redis.enabled=false",
            "bootui.show-banner=false",
            "bootui.overrides-file=target/docker-oracle-profile-test/overrides.properties"
        })
class DockerOracleProfileLiveTests {

    @Container
    static final OracleContainer ORACLE = new OracleContainer(
                    System.getProperty("bootui.oracle.image", "gvenzl/oracle-free:23-slim-faststart"))
            .withUsername("bootui")
            .withPassword("bootui-password")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of("docker/oracle/01-bootui-diagnostics.sql")),
                    "/container-entrypoint-initdb.d/01-bootui-diagnostics.sql");

    @DynamicPropertySource
    static void oracleProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.username", ORACLE::getUsername);
        registry.add("spring.datasource.password", ORACLE::getPassword);
    }

    @LocalServerPort
    int port;

    @Autowired
    DataSource dataSource;

    @Autowired
    ApplicationContext context;

    @Autowired
    Flyway flyway;

    @Autowired
    SpringLiquibase liquibase;

    @Test
    void primaryOracleRunsJpaBothMigrationToolsAndTheOperationalPanel() throws Exception {
        assertThat(context.getBeansOfType(DataSource.class)).hasSize(1);
        assertThat(context.getBeansOfType(KafkaTemplate.class)).isEmpty();
        assertThat(context.getBeansOfType(ChatModel.class)).isEmpty();
        assertThat(context.getBeansOfType(EmbeddingModel.class)).isEmpty();
        try (Connection connection = dataSource.getConnection()) {
            assertThat(connection.getMetaData().getDatabaseProductName()).contains("Oracle");
            assertThat(count(connection, "sample_products")).isEqualTo(3);
            assertThat(count(connection, "catalog_book")).isEqualTo(2);
            assertThat(count(connection, "inventory_warehouse")).isEqualTo(1);
        }
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("2");
        assertThat(flyway.info().pending()).hasSize(2);

        String origin = "http://127.0.0.1:" + port;
        BootUiHttpProbe probe = new BootUiHttpProbe(origin);
        var panels = probe.get("/bootui/api/panels").json().path("panels");
        assertThat(panels).anySatisfy(panel -> {
            assertThat(panel.path("id").asText()).isEqualTo("oracle");
            assertThat(panel.path("available").asBoolean()).isTrue();
        });
        assertThat(panels).anySatisfy(panel -> {
            assertThat(panel.path("id").asText()).isEqualTo("postgresql");
            assertThat(panel.path("available").asBoolean()).isFalse();
        });
        assertThat(panels).anySatisfy(panel -> {
            assertThat(panel.path("id").asText()).isEqualTo("mysql");
            assertThat(panel.path("available").asBoolean()).isFalse();
        });
        assertThat(probe.get("/bootui/api/oracle").json().path("status").asText())
                .isEqualTo("NOT_READ");
        var products = probe.get("/api/sample/products");
        assertThat(products.status()).isEqualTo(200);
        assertThat(products.body()).contains("BootUI Starter");

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Origin", origin);
        probe.cookie("XSRF-TOKEN").ifPresent(token -> headers.put("X-XSRF-TOKEN", token));
        var response = probe.post("/bootui/api/oracle/read", headers);
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.json().path("status").asText())
                .as(
                        "Oracle sections: %s; limits: %s",
                        response.json().at("/dataSources/0/sections"),
                        response.json().path("limitations"))
                .isIn("READ", "PARTIAL");
        var source = response.json().path("dataSources").get(0);
        assertThat(source.path("schemaName").asText()).isEqualTo("BOOTUI");
        assertThat(source.path("sections")).hasSize(8).allSatisfy(section -> {
            assertThat(section.path("status").asText()).isEqualTo("AVAILABLE");
            assertThat(section.path("reason").isNull()).isTrue();
        });
        assertThat(source.path("tables"))
                .anyMatch(table ->
                        "SAMPLE_PRODUCTS".equals(table.path("tableName").asText()));
        assertThat(source.path("indexes").size()).isGreaterThan(0);
        assertThat(source.path("statements"))
                .anyMatch(statement ->
                        statement.path("sqlText").asText().toUpperCase().contains("SAMPLE_PRODUCTS"));

        flyway.migrate();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("4");
        assertThat(flyway.info().pending()).isEmpty();
        liquibase.setShouldRun(true);
        liquibase.afterPropertiesSet();
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement()) {
            assertThat(count(connection, "catalog_tag")).isEqualTo(2);
            assertThat(count(connection, "catalog_book_tag")).isEqualTo(3);
            assertThat(count(connection, "inventory_item")).isEqualTo(2);
            assertThatThrownBy(() -> statement.executeUpdate(
                            "insert into catalog_book (title, author_id) values ('invalid fixture', 9999)"))
                    .isInstanceOf(SQLIntegrityConstraintViolationException.class);
            assertThatThrownBy(() ->
                            statement.executeUpdate("insert into catalog_book_tag (book_id, tag_id) values (9999, 1)"))
                    .isInstanceOf(SQLIntegrityConstraintViolationException.class);
        }
    }

    private static long count(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
                var result = statement.executeQuery("select count(*) from " + table)) {
            result.next();
            return result.getLong(1);
        }
    }
}
