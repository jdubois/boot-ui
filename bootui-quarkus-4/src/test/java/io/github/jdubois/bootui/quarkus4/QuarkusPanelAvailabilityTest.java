package io.github.jdubois.bootui.quarkus4;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.conformance.GradleBuildFixture;
import io.github.jdubois.bootui.core.dto.PanelDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.build.BuildService;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.panel.BuildPanelPolicy;
import io.github.jdubois.bootui.quarkus4.web.BuildAdvisorResource;
import io.github.jdubois.bootui.quarkus4.web.BuildResource;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins how the Quarkus panel manifest distinguishes the three availability outcomes: panels that are lit up,
 * panels that are deliberately and permanently not applicable on Quarkus (GraalVM, CRaC, Conditions, Startup
 * Timeline, HTTP Sessions, Spring Data, Spring Security), and panels that are
 * merely not ported yet. The manifest is a pure function of the shared {@link BootUiPanels} registry, so this
 * needs no Quarkus runtime.
 */
class QuarkusPanelAvailabilityTest {

    @Test
    void nativeCeilingWinsBeforeUnsupportedServicesAreResolved() {
        QuarkusPanelAvailability nativePanels = new QuarkusPanelAvailability(
                new StubConfig(Map.of(
                        QuarkusPanelAvailability.HIBERNATE_PRESENT_KEY,
                        "true",
                        QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                        "true")),
                false,
                true);
        nativePanels.codeInventory = mock();
        nativePanels.codePaths = mock();
        nativePanels.sideEffects = mock();
        nativePanels.build = mock();

        Map<String, PanelDto> panels =
                nativePanels.manifest().panels().stream().collect(Collectors.toMap(PanelDto::id, Function.identity()));
        assertThat(panels.get(BootUiPanels.BEANS).available()).isTrue();
        assertThat(panels.get(BootUiPanels.SQL_TRACE).available()).isTrue();
        assertThat(panels.get(BootUiPanels.HIBERNATE).available()).isFalse();
        assertThat(panels.get(BootUiPanels.HIBERNATE).unavailableReason()).contains("Not yet supported", "native");
        assertThat(panels.get(BootUiPanels.THREADS).available()).isFalse();
        assertThat(panels.get(BootUiPanels.THREADS).unavailableReason()).contains("JVM", "native");
        assertThat(panels.get(BootUiPanels.CODE_INVENTORY).available()).isFalse();
        assertThat(panels.get(BootUiPanels.BUILD).available()).isFalse();
        assertThat(panels.get(BootUiPanels.BUILD_ADVISOR).available()).isFalse();
        verifyNoInteractions(
                nativePanels.codeInventory, nativePanels.codePaths, nativePanels.sideEffects, nativePanels.build);
    }

    private Map<String, PanelDto> manifestById() {
        return manifestById(StubConfig.empty());
    }

    private Map<String, PanelDto> manifestById(StubConfig config) {
        return new QuarkusPanelAvailability(config)
                .manifest().panels().stream().collect(Collectors.toMap(PanelDto::id, Function.identity()));
    }

    @Test
    void mavenPanelsTrackEvidenceWithoutReadingHistoryOrScanning() {
        QuarkusPanelAvailability panels = new QuarkusPanelAvailability(StubConfig.empty());
        BuildService service = mock();
        panels.build = mock();
        when(panels.build.isResolvable()).thenReturn(true);
        when(panels.build.get()).thenReturn(service);
        for (String id : List.of(BootUiPanels.BUILD, BootUiPanels.BUILD_ADVISOR)) {
            when(service.available()).thenReturn(false);
            when(service.dashboardAvailable()).thenReturn(false);
            assertThat(panels.panelUnavailableReason(id)).isEqualTo(BuildPanelPolicy.UNAVAILABLE);
            when(service.available()).thenReturn(true);
            when(service.dashboardAvailable()).thenReturn(true);
            assertThat(panels.isPanelAvailable(id)).isTrue();
        }
        verify(service, never()).scan();
        verify(service, never()).report();
    }

    @Test
    void gradleOffersOnlyTheAdvisorAndRejectsDirectHistoryReads(@TempDir Path root) throws Exception {
        var service = GradleBuildFixture.create(root, "build.gradle.kts");
        var panels = new QuarkusPanelAvailability(StubConfig.empty());
        panels.build = mock();
        when(panels.build.isResolvable()).thenReturn(true);
        when(panels.build.get()).thenReturn(service);
        var manifest = panels.manifest().panels().stream().collect(Collectors.toMap(PanelDto::id, Function.identity()));
        assertThat(manifest.get(BootUiPanels.BUILD_ADVISOR).title()).isEqualTo("Gradle Build");
        assertThat(manifest.get(BootUiPanels.BUILD_ADVISOR).available()).isTrue();
        assertThat(manifest.get(BootUiPanels.BUILD).available()).isFalse();
        assertThatThrownBy(new BuildResource(service)::build)
                .isInstanceOf(AdvisorViolationException.class)
                .hasMessage(manifest.get(BootUiPanels.BUILD).unavailableReason());
        var advisor = new BuildAdvisorResource(service, mock());
        assertThat(advisor.buildAdvisor().scan().status()).isEqualTo("NOT_SCANNED");
        var scan = advisor.scan();
        assertThat(scan.workspace().tool()).isEqualTo("GRADLE");
        assertThat(scan.results()).isNotEmpty();
        assertThat(scan.toString())
                .doesNotContain("fixture-password-not-for-display", "fixture-property-not-for-display");
        assertThat(advisor.buildAdvisor()).isEqualTo(scan);
    }

    @Test
    void graalVmAdvisorIsExplicitlyNotApplicableOnQuarkus() {
        PanelDto graalVm = manifestById().get(BootUiPanels.GRAALVM);

        assertThat(graalVm).isNotNull();
        assertThat(graalVm.available()).isFalse();
        assertThat(graalVm.unavailableReason())
                .containsIgnoringCase("Not applicable on Quarkus")
                .containsIgnoringCase("reachability metadata")
                .containsIgnoringCase("build time");
    }

    @Test
    void springOnlyPanelsAreDeliberatelyNotApplicableOnQuarkus() {
        Map<String, PanelDto> panels = manifestById();
        for (String id : new String[] {
            BootUiPanels.CRAC,
            BootUiPanels.CONDITIONS,
            BootUiPanels.STARTUP,
            BootUiPanels.HTTP_SESSIONS,
            BootUiPanels.DATA,
            BootUiPanels.SPRING_SECURITY
        }) {
            PanelDto panel = panels.get(id);
            assertThat(panel).as("panel %s is present in the manifest", id).isNotNull();
            assertThat(panel.available())
                    .as("panel %s is unavailable on Quarkus", id)
                    .isFalse();
            assertThat(panel.unavailableReason())
                    .as("panel %s carries a deliberate, panel-specific reason (not the generic one)", id)
                    .isNotNull()
                    .doesNotContain("Not yet available")
                    .containsIgnoringCase("Not applicable on Quarkus");
        }
        assertThat(panels.get(BootUiPanels.HTTP_SESSIONS).unavailableReason())
                .contains("embedded Tomcat's session managers", "Spring MVC")
                .doesNotContain("Spring Session");
    }

    @Test
    void jmsIsNotYetAvailableAndPointsUsersToSupportedMessagingPanels() {
        PanelDto panel = manifestById().get(BootUiPanels.JMS);

        assertThat(panel.available()).isFalse();
        assertThat(panel.unavailableReason())
                .contains("Not yet available on Quarkus")
                .contains("Spring JMS")
                .contains("Kafka")
                .contains("RabbitMQ")
                .doesNotContain("Not applicable");
    }

    @Test
    void springOnlyFinishersRedirectToTheirQuarkusEquivalents() {
        // Spring Data and Spring Security are NOT_APPLICABLE on Quarkus, but their reasons must point users at
        // the Quarkus-native panels that do cover the concern (Hibernate advisor / Security advisor).
        Map<String, PanelDto> panels = manifestById();
        assertThat(panels.get(BootUiPanels.DATA).unavailableReason())
                .as("Spring Data reason redirects to the Hibernate advisor")
                .containsIgnoringCase("Hibernate");
        assertThat(panels.get(BootUiPanels.SPRING_SECURITY).unavailableReason())
                .as("Spring Security reason redirects to the Security advisor")
                .containsIgnoringCase("Security advisor");
    }

    @Test
    void securityAdvisorIsLitUpOnQuarkus() {
        // The Security advisor now runs a Quarkus-native ruleset, so the panel is available (not the
        // not-applicable shim) — always-available like Architecture/Pentesting, no capability gate.
        PanelDto security = manifestById().get(BootUiPanels.SECURITY);
        assertThat(security.available())
                .as("Security advisor is lit up on Quarkus")
                .isTrue();
    }

    @Test
    void springAdvisorIsLitUpOnQuarkus() {
        // The Spring advisor panel now runs a Quarkus-native idiom ruleset, so the panel is available
        // (not the not-yet-ported shim) — always-available like Security/Architecture, no capability gate.
        PanelDto spring = manifestById().get(BootUiPanels.SPRING);
        assertThat(spring.available())
                .as("Spring advisor panel is lit up on Quarkus")
                .isTrue();
    }

    @Test
    void overviewDashboardIsLitUpOnQuarkus() {
        // The Overview dashboard panel is available on Quarkus: its scoring dashboard renders entirely
        // client-side from each advisor's own endpoints (all lit up here), and its only backend dependency,
        // the shell-chrome GET /bootui/api/overview endpoint, is served on every platform. There is no
        // backend dashboard aggregation to port, so the panel is statically available like
        // Architecture/Beans/Metrics, with no capability gate and no unavailable reason.
        PanelDto overview = manifestById().get(BootUiPanels.OVERVIEW);
        assertThat(overview.available())
                .as("Overview dashboard is lit up on Quarkus")
                .isTrue();
        assertThat(overview.unavailableReason()).isNull();
    }

    @Test
    void mappingsIsLitUpOnQuarkus() {
        // Mappings runs over the build-time-captured RESTEasy resource model; quarkus-rest is a hard dependency
        // of the BootUI extension, so the panel is always-available like Beans/Architecture, with no capability
        // gate.
        PanelDto mappings = manifestById().get(BootUiPanels.MAPPINGS);
        assertThat(mappings.available()).as("Mappings is lit up on Quarkus").isTrue();
        assertThat(mappings.unavailableReason()).isNull();
    }

    @Test
    void beansIsLitUpOnQuarkus() {
        // Beans runs over the live Arc/CDI container; quarkus-arc is a core extension dependency, so the panel
        // is always-available like Architecture/Metrics, with no capability gate.
        PanelDto beans = manifestById().get(BootUiPanels.BEANS);
        assertThat(beans.available()).as("Beans is lit up on Quarkus").isTrue();
        assertThat(beans.unavailableReason()).isNull();
    }

    @Test
    void availablePanelsCarryNoUnavailableReason() {
        PanelDto architecture = manifestById().get(BootUiPanels.ARCHITECTURE);
        assertThat(architecture.available())
                .as("Architecture is lit up on Quarkus")
                .isTrue();
        assertThat(architecture.unavailableReason()).isNull();
    }

    @Test
    void pentestingIsLitUpOnQuarkus() {
        PanelDto pentesting = manifestById().get(BootUiPanels.PENTESTING);
        assertThat(pentesting.available()).as("Pentesting is lit up on Quarkus").isTrue();
        assertThat(pentesting.unavailableReason()).isNull();
    }

    @Test
    void vulnerabilitiesIsStaticallyAvailableOnQuarkus() {
        PanelDto vulnerabilities = manifestById().get(BootUiPanels.VULNERABILITIES);
        assertThat(vulnerabilities.available())
                .as("Vulnerabilities is lit up on Quarkus (local inventory + user-initiated OSV scan)")
                .isTrue();
        assertThat(vulnerabilities.unavailableReason()).isNull();
    }

    @Test
    void runtimeInsightsFollowsTheRuntimeJournal() {
        assertThat(manifestById().get(BootUiPanels.RUNTIME_INSIGHTS).available())
                .isTrue();

        PanelDto disabled = manifestById(new StubConfig(Map.of("bootui.runtime-journal.enabled", "false")))
                .get(BootUiPanels.RUNTIME_INSIGHTS);
        assertThat(disabled.available()).isFalse();
        assertThat(disabled.unavailableReason()).contains("bootui.runtime-journal.enabled=true");
    }

    @Test
    void restClientPanelAvailabilityTracksTheOptionalCapability() {
        PanelDto absent = manifestById().get(BootUiPanels.REST_CLIENT_TRACE);
        assertThat(absent.available()).isFalse();
        assertThat(absent.unavailableReason()).contains("quarkus-rest-client");

        StubConfig capabilityPresent =
                new StubConfig(Map.of(QuarkusPanelAvailability.REST_CLIENT_TRACE_PRESENT_KEY, "true"));
        PanelDto available = manifestById(capabilityPresent).get(BootUiPanels.REST_CLIENT_TRACE);
        assertThat(available.available()).isTrue();
        assertThat(available.unavailableReason()).isNull();
    }

    @Test
    void rabbitPanelAvailabilityTracksTheOptionalIntegration() {
        PanelDto absent = manifestById().get(BootUiPanels.RABBITMQ);
        assertThat(absent.available()).isFalse();
        assertThat(absent.unavailableReason()).contains("quarkus-messaging-rabbitmq");

        StubConfig integrationPresent = new StubConfig(Map.of(QuarkusPanelAvailability.RABBIT_PRESENT_KEY, "true"));
        PanelDto available = manifestById(integrationPresent).get(BootUiPanels.RABBITMQ);
        assertThat(available.available()).isTrue();
        assertThat(available.unavailableReason()).isNull();
    }

    @Test
    void hibernateIsUnavailableWithACapabilityHintWhenHibernateOrmIsAbsent() {
        // Default: bootui.internal.hibernate-present is unset, so the deployment processor never saw the
        // HIBERNATE_ORM capability. The panel must surface an honest capability hint, NOT the generic reason.
        PanelDto hibernate = manifestById().get(BootUiPanels.HIBERNATE);
        assertThat(hibernate.available()).isFalse();
        assertThat(hibernate.unavailableReason())
                .isNotNull()
                .doesNotContain("Not yet available")
                .containsIgnoringCase("quarkus-hibernate-orm");
    }

    @Test
    void hibernateIsAvailableWhenTheBuildTimeFlagIsSet() {
        StubConfig withHibernate = new StubConfig(Map.of(QuarkusPanelAvailability.HIBERNATE_PRESENT_KEY, "true"));
        PanelDto hibernate = manifestById(withHibernate).get(BootUiPanels.HIBERNATE);
        assertThat(hibernate.available())
                .as("Hibernate is lit up when quarkus-hibernate-orm is present")
                .isTrue();
        assertThat(hibernate.unavailableReason()).isNull();
    }

    @Test
    void flywayIsUnavailableWithACapabilityHintWhenFlywayIsAbsent() {
        // Default: bootui.internal.flyway-present is unset, so the deployment processor never saw the FLYWAY
        // capability. The panel must surface an honest capability hint, NOT the generic reason.
        PanelDto flyway = manifestById().get(BootUiPanels.FLYWAY);
        assertThat(flyway.available()).isFalse();
        assertThat(flyway.unavailableReason())
                .isNotNull()
                .doesNotContain("Not yet available")
                .containsIgnoringCase("quarkus-flyway");
    }

    @Test
    void restApiIsUnavailableWithAJaxRsHintWhenNoResourcesArePresent() {
        // Default: bootui.internal.rest-api-present is unset, so the deployment processor saw no application
        // @Path resources. The panel must surface an honest JAX-RS hint, NOT the generic reason.
        PanelDto restApi = manifestById().get(BootUiPanels.REST_API);
        assertThat(restApi.available()).isFalse();
        assertThat(restApi.unavailableReason())
                .isNotNull()
                .doesNotContain("Not yet available")
                .containsIgnoringCase("@Path");
    }

    @Test
    void restApiIsAvailableWhenTheBuildTimeFlagIsSet() {
        StubConfig withRestApi = new StubConfig(Map.of(QuarkusPanelAvailability.REST_API_PRESENT_KEY, "true"));
        PanelDto restApi = manifestById(withRestApi).get(BootUiPanels.REST_API);
        assertThat(restApi.available())
                .as("REST API advisor is lit up when the application declares JAX-RS resources")
                .isTrue();
        assertThat(restApi.unavailableReason()).isNull();
    }

    @Test
    void flywayIsAvailableWhenTheBuildTimeFlagIsSet() {
        StubConfig withFlyway = new StubConfig(Map.of(QuarkusPanelAvailability.FLYWAY_PRESENT_KEY, "true"));
        PanelDto flyway = manifestById(withFlyway).get(BootUiPanels.FLYWAY);
        assertThat(flyway.available())
                .as("Flyway is lit up when quarkus-flyway is present")
                .isTrue();
        assertThat(flyway.unavailableReason()).isNull();
    }

    @Test
    void connectionPoolsIsUnavailableWithAHintWhenNoDatasourceIsPresent() {
        // Default: bootui.internal.connection-pools-present is unset, so the deployment processor never saw the
        // AGROAL capability (no JDBC datasource). The panel must surface an honest hint, NOT the generic reason.
        PanelDto pools = manifestById().get(BootUiPanels.DATABASE_CONNECTION_POOLS);
        assertThat(pools.available()).isFalse();
        assertThat(pools.unavailableReason())
                .doesNotContain("Not yet available")
                .containsIgnoringCase("JDBC datasource");
    }

    @Test
    void connectionPoolsIsAvailableWhenTheBuildTimeFlagIsSet() {
        StubConfig withDatasource =
                new StubConfig(Map.of(QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY, "true"));
        PanelDto pools = manifestById(withDatasource).get(BootUiPanels.DATABASE_CONNECTION_POOLS);
        assertThat(pools.available())
                .as("Database Connection Pools is lit up when a JDBC datasource (Agroal) is present")
                .isTrue();
        assertThat(pools.unavailableReason()).isNull();
    }

    @Test
    void postgresqlIsUnavailableWithAHintWhenNoDatasourceIsPresent() {
        // The PostgreSQL panel reads PostgreSQL's own catalog and statistics views, so it is offered only when
        // a PostgreSQL datasource is configured: with none it must surface an honest, panel-specific hint, NOT
        // the generic "not yet" reason.
        PanelDto postgresql = manifestById().get(BootUiPanels.POSTGRESQL);
        assertThat(postgresql)
                .as("the PostgreSQL panel is present in the manifest")
                .isNotNull();
        assertThat(postgresql.available()).isFalse();
        assertThat(postgresql.unavailableReason())
                .doesNotContain("Not yet available")
                .containsIgnoringCase("PostgreSQL datasource");
    }

    @Test
    void postgresqlStaysUnavailableWhenTheOnlyDatasourceIsAnotherDatabase() {
        StubConfig otherDatabase = new StubConfig(Map.of(
                QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                "true",
                "quarkus.datasource.db-kind",
                "h2",
                "quarkus.datasource.jdbc.url",
                "jdbc:h2:mem:sample"));
        PanelDto postgresql = manifestById(otherDatabase).get(BootUiPanels.POSTGRESQL);
        assertThat(postgresql.available())
                .as("an H2 datasource is not a reason to offer PostgreSQL vital signs")
                .isFalse();
        assertThat(postgresql.unavailableReason()).containsIgnoringCase("PostgreSQL datasource");
    }

    @Test
    void postgresqlIsAvailableWhenAPostgresDatasourceIsConfigured() {
        StubConfig withPostgres = new StubConfig(Map.of(
                QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                "true",
                "quarkus.datasource.db-kind",
                "postgresql"));
        PanelDto postgresql = manifestById(withPostgres).get(BootUiPanels.POSTGRESQL);
        assertThat(postgresql.available())
                .as("PostgreSQL is lit up when a PostgreSQL datasource is configured")
                .isTrue();
        assertThat(postgresql.unavailableReason()).isNull();
    }

    @Test
    void postgresqlIsAvailableForANamedDatasourceDeclaredByUrl() {
        StubConfig namedDatasource = new StubConfig(Map.of(
                QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                "true",
                "quarkus.datasource.db-kind",
                "h2",
                "quarkus.datasource.reporting.jdbc.url",
                "jdbc:postgresql://localhost:5432/reporting"));
        assertThat(manifestById(namedDatasource).get(BootUiPanels.POSTGRESQL).available())
                .as("a second, PostgreSQL datasource is enough to offer the panel")
                .isTrue();
    }

    @Test
    void postgresqlStaysUnavailableWithoutAJdbcDatasourceExtension() {
        StubConfig configuredButNotWired = new StubConfig(Map.of("quarkus.datasource.db-kind", "postgresql"));
        assertThat(manifestById(configuredButNotWired)
                        .get(BootUiPanels.POSTGRESQL)
                        .available())
                .as("configuration alone cannot be read without a JDBC datasource extension")
                .isFalse();
    }

    @Test
    void mysqlHasAHonestAbsentHintWithoutJdbcEvenWithReactiveConfiguration() {
        for (Map<String, String> properties : List.of(
                Map.<String, String>of(),
                Map.of(
                        "quarkus.datasource.db-kind",
                        "mysql",
                        "quarkus.datasource.reactive.url",
                        "mysql://localhost/demo"))) {
            PanelDto mysql = manifestById(new StubConfig(properties)).get(BootUiPanels.MYSQL);
            assertThat(mysql.available()).isFalse();
            assertThat(mysql.unavailableReason())
                    .contains("MySQL JDBC datasource", "MariaDB", "Unknown")
                    .doesNotContain("Not yet available");
        }
    }

    @Test
    void mysqlRecognizesDefaultNamedWrappedAndDriverRoutingDeclarationsWithoutConnecting() {
        for (String url : List.of(
                "jdbc:mysql://localhost/demo",
                "jdbc:p6spy:mysql://localhost/demo",
                "jdbc:mysql:loadbalance://localhost,localhost:3307/demo",
                "jdbc:mysql:replication://localhost,localhost:3307/demo")) {
            StubConfig config = new StubConfig(Map.of(
                    QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                    "true",
                    "quarkus.datasource.db-kind",
                    "h2",
                    "quarkus.datasource.\"reporting\".jdbc.url",
                    url));
            assertThat(mysqlPanel(config, true).available()).as(url).isTrue();
        }
        assertThat(mysqlPanel(
                                new StubConfig(Map.of(
                                        QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                                        "true",
                                        "quarkus.datasource.db-kind",
                                        "mysql")),
                                true)
                        .available())
                .isTrue();
    }

    @Test
    void mysqlDoesNotAdvertiseInactiveNonMysqlUnknownOrReactiveOnlyDeclarations() {
        for (Map<String, String> declaration : List.of(
                Map.of("quarkus.datasource.db-kind", "h2"),
                Map.of(
                        "quarkus.datasource.db-kind",
                        "mariadb",
                        "quarkus.datasource.jdbc.url",
                        "jdbc:mariadb://localhost/demo"),
                Map.of("quarkus.datasource.jdbc.url", "jdbc:unknown://localhost/demo"),
                Map.of("quarkus.datasource.jdbc.url", "jdbc:h2:mem:mysql"),
                Map.of("quarkus.datasource.db-kind", "mysql", "quarkus.datasource.active", "false"))) {
            Map<String, String> properties = new java.util.HashMap<>(declaration);
            properties.put(QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY, "true");
            assertThat(mysqlPanel(new StubConfig(properties), true).available())
                    .as("%s", declaration)
                    .isFalse();
        }
    }

    /**
     * {@code DataSourceJdbcBuildTimeConfig.enabled()} carries {@code @WithParentName}, so the key that switches
     * a JDBC datasource off is {@code quarkus.datasource[."name"].jdbc}. BootUI previously read
     * {@code ....jdbc.enabled}, a key Quarkus does not define, so a datasource explicitly declared without a
     * JDBC pool still advertised the MySQL panel.
     */
    @Test
    void mysqlHonoursTheRealJdbcToggleForDefaultNamedAndQuotedNamedDatasources() {
        for (String prefix :
                List.of("quarkus.datasource", "quarkus.datasource.reporting", "quarkus.datasource.\"my.reporting\"")) {
            Map<String, String> disabled = new java.util.HashMap<>();
            disabled.put(QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY, "true");
            disabled.put(prefix + ".db-kind", "mysql");
            disabled.put(prefix + ".jdbc.url", "jdbc:mysql://localhost/demo");
            Map<String, String> enabled = new java.util.HashMap<>(disabled);
            disabled.put(prefix + ".jdbc", "false");

            assertThat(mysqlPanel(new StubConfig(enabled), true).available())
                    .as("%s declares a MySQL JDBC datasource", prefix)
                    .isTrue();
            assertThat(mysqlPanel(new StubConfig(disabled), true).available())
                    .as("%s.jdbc=false removes the JDBC pool the panel would read", prefix)
                    .isFalse();

            Map<String, String> unknownKey = new java.util.HashMap<>(enabled);
            unknownKey.put(prefix + ".jdbc.enabled", "false");
            assertThat(mysqlPanel(new StubConfig(unknownKey), true).available())
                    .as("%s.jdbc.enabled is not a Quarkus key and must not hide a declared datasource", prefix)
                    .isTrue();
        }
    }

    @Test
    void anotherJdbcExtensionPlusAReactiveMysqlClientIsNotAMysqlJdbcCapability() {
        StubConfig config = new StubConfig(Map.of(
                QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                "true",
                "quarkus.datasource.db-kind",
                "h2",
                "quarkus.datasource.mysql.db-kind",
                "mysql",
                "quarkus.datasource.mysql.reactive.url",
                "mysql://localhost/demo"));
        assertThat(mysqlPanel(config, false).available()).isFalse();
    }

    private static PanelDto mysqlPanel(StubConfig config, boolean driverPresent) {
        return new QuarkusPanelAvailability(config, driverPresent)
                .manifest().panels().stream()
                        .filter(panel -> panel.id().equals(BootUiPanels.MYSQL))
                        .findFirst()
                        .orElseThrow();
    }

    @Test
    void panelIsEnabledByDefault() {
        assertThat(manifestById().get(BootUiPanels.MEMORY).enabled()).isTrue();
    }

    @Test
    void panelEnabledReflectsTheConfigDrivenPerPanelToggle() {
        StubConfig disabled = new StubConfig(Map.of("bootui.panels.memory.enabled", "false"));
        Map<String, PanelDto> panels = manifestById(disabled);

        assertThat(panels.get(BootUiPanels.MEMORY).enabled())
                .as("Memory is disabled via bootui.panels.memory.enabled=false")
                .isFalse();
        assertThat(panels.get(BootUiPanels.ARCHITECTURE).enabled())
                .as("Other panels stay enabled")
                .isTrue();
    }

    @Test
    void actionCapablePanelReadOnlyReflectsTheConfigDrivenPerPanelToggle() {
        StubConfig readOnly = new StubConfig(Map.of("bootui.panels.memory.read-only", "true"));
        PanelDto memory = manifestById(readOnly).get(BootUiPanels.MEMORY);

        assertThat(memory.readOnly()).isTrue();
        assertThat(memory.readOnlyReason()).isEqualTo("Panel is read-only via bootui.panels.memory.read-only=true");
    }

    @Test
    void nonActionCapablePanelIsNeverReadOnlyEvenIfItsOwnReadOnlyFlagIsSet() {
        // Health has no action endpoints, so the per-panel read-only toggle (like Spring's PanelsController)
        // never surfaces as readOnly=true for it.
        StubConfig readOnly = new StubConfig(Map.of("bootui.panels.health.read-only", "true"));
        PanelDto health = manifestById(readOnly).get(BootUiPanels.HEALTH);

        assertThat(health.readOnly()).isFalse();
        assertThat(health.readOnlyReason()).isNull();
    }

    @Test
    void globalReadOnlyForcesEveryActionCapablePanelReadOnly() {
        StubConfig globalReadOnly = new StubConfig(Map.of("bootui.read-only", "true"));
        Map<String, PanelDto> panels = manifestById(globalReadOnly);

        PanelDto memory = panels.get(BootUiPanels.MEMORY);
        assertThat(memory.readOnly()).isTrue();
        assertThat(memory.readOnlyReason()).isEqualTo("BootUI is read-only via bootui.read-only=true");
    }

    @Test
    void globalReadOnlyDoesNotAffectNonActionCapablePanels() {
        StubConfig globalReadOnly = new StubConfig(Map.of("bootui.read-only", "true"));
        PanelDto health = manifestById(globalReadOnly).get(BootUiPanels.HEALTH);

        assertThat(health.readOnly()).isFalse();
        assertThat(health.readOnlyReason()).isNull();
    }

    @Test
    void configPanelStaysInherentlyReadOnlyRegardlessOfTheNewConfigDrivenToggle() {
        // Pre-existing, unrelated behavior: Quarkus's Configuration panel has no write path at all yet, so it
        // must stay read-only even with no bootui.panels.config.read-only / bootui.read-only set.
        PanelDto config = manifestById().get(BootUiPanels.CONFIG);
        assertThat(config.readOnly()).isTrue();
        assertThat(config.readOnlyReason())
                .containsIgnoringCase("Runtime config overrides are not available on Quarkus");
    }
}
