package io.github.jdubois.bootui.autoconfigure.mcp;

import io.github.jdubois.bootui.autoconfigure.activity.LiveActivityController;
import io.github.jdubois.bootui.autoconfigure.architecture.ArchitectureController;
import io.github.jdubois.bootui.autoconfigure.crac.CracController;
import io.github.jdubois.bootui.autoconfigure.databaseadvisor.DatabaseAdvisorController;
import io.github.jdubois.bootui.autoconfigure.exceptions.ExceptionsController;
import io.github.jdubois.bootui.autoconfigure.graalvm.GraalVmController;
import io.github.jdubois.bootui.autoconfigure.hibernate.HibernateController;
import io.github.jdubois.bootui.autoconfigure.hibernate.HibernateStatisticsController;
import io.github.jdubois.bootui.autoconfigure.insights.RuntimeInsightsController;
import io.github.jdubois.bootui.autoconfigure.javaagent.CodeInventoryController;
import io.github.jdubois.bootui.autoconfigure.javaagent.CodePathsController;
import io.github.jdubois.bootui.autoconfigure.javaagent.JavaAgentController;
import io.github.jdubois.bootui.autoconfigure.javaagent.SideEffectsController;
import io.github.jdubois.bootui.autoconfigure.jms.JmsController;
import io.github.jdubois.bootui.autoconfigure.kafka.KafkaController;
import io.github.jdubois.bootui.autoconfigure.mail.EmailController;
import io.github.jdubois.bootui.autoconfigure.memory.MemoryController;
import io.github.jdubois.bootui.autoconfigure.mysql.MySqlController;
import io.github.jdubois.bootui.autoconfigure.oracle.OracleController;
import io.github.jdubois.bootui.autoconfigure.pentesting.PentestingController;
import io.github.jdubois.bootui.autoconfigure.postgres.PostgresqlController;
import io.github.jdubois.bootui.autoconfigure.rabbit.RabbitController;
import io.github.jdubois.bootui.autoconfigure.restapi.RestApiController;
import io.github.jdubois.bootui.autoconfigure.restclienttrace.RestClientTraceController;
import io.github.jdubois.bootui.autoconfigure.security.SecurityAdvisorOperations;
import io.github.jdubois.bootui.autoconfigure.spring.SpringController;
import io.github.jdubois.bootui.autoconfigure.sqltrace.SqlTraceController;
import io.github.jdubois.bootui.autoconfigure.transactions.TransactionsController;
import io.github.jdubois.bootui.autoconfigure.web.AiController;
import io.github.jdubois.bootui.autoconfigure.web.BeansController;
import io.github.jdubois.bootui.autoconfigure.web.BuildAdvisorController;
import io.github.jdubois.bootui.autoconfigure.web.BuildController;
import io.github.jdubois.bootui.autoconfigure.web.ConditionsController;
import io.github.jdubois.bootui.autoconfigure.web.ConfigController;
import io.github.jdubois.bootui.autoconfigure.web.DataController;
import io.github.jdubois.bootui.autoconfigure.web.DatabaseConnectionPoolsController;
import io.github.jdubois.bootui.autoconfigure.web.DevServicesController;
import io.github.jdubois.bootui.autoconfigure.web.DevToolsController;
import io.github.jdubois.bootui.autoconfigure.web.FaultToleranceController;
import io.github.jdubois.bootui.autoconfigure.web.FlywayController;
import io.github.jdubois.bootui.autoconfigure.web.HealthController;
import io.github.jdubois.bootui.autoconfigure.web.HeapDumpController;
import io.github.jdubois.bootui.autoconfigure.web.HttpExchangesController;
import io.github.jdubois.bootui.autoconfigure.web.HttpSessionsController;
import io.github.jdubois.bootui.autoconfigure.web.JvmTuningController;
import io.github.jdubois.bootui.autoconfigure.web.LiquibaseController;
import io.github.jdubois.bootui.autoconfigure.web.LiveMemoryController;
import io.github.jdubois.bootui.autoconfigure.web.LogTailController;
import io.github.jdubois.bootui.autoconfigure.web.LoggersController;
import io.github.jdubois.bootui.autoconfigure.web.MappingsController;
import io.github.jdubois.bootui.autoconfigure.web.MetricsController;
import io.github.jdubois.bootui.autoconfigure.web.OverviewController;
import io.github.jdubois.bootui.autoconfigure.web.PanelsController;
import io.github.jdubois.bootui.autoconfigure.web.ProfileDiffController;
import io.github.jdubois.bootui.autoconfigure.web.ScheduledController;
import io.github.jdubois.bootui.autoconfigure.web.SecurityLogsController;
import io.github.jdubois.bootui.autoconfigure.web.SpringCacheController;
import io.github.jdubois.bootui.autoconfigure.web.SpringSecurityController;
import io.github.jdubois.bootui.autoconfigure.web.StartupController;
import io.github.jdubois.bootui.autoconfigure.web.ThreadDumpController;
import io.github.jdubois.bootui.autoconfigure.web.TracesController;
import io.github.jdubois.bootui.autoconfigure.web.VulnerabilitiesController;
import io.github.jdubois.bootui.autoconfigure.websocket.WebSocketController;
import io.github.jdubois.bootui.core.dto.JavaAgentSensorSwitchRequest;
import io.github.jdubois.bootui.core.dto.RestClientTraceRecordingRequest;
import io.github.jdubois.bootui.core.dto.SqlTraceRecordingRequest;
import io.github.jdubois.bootui.core.dto.TransactionRecordingRequest;
import io.github.jdubois.bootui.engine.insights.RuntimeInsightsAgentView;
import io.github.jdubois.bootui.engine.mcp.McpAgentSensorSwitches;
import io.github.jdubois.bootui.engine.mcp.McpAgentViews;
import io.github.jdubois.bootui.engine.mcp.McpArguments;
import io.github.jdubois.bootui.engine.mcp.McpControlAcks;
import io.github.jdubois.bootui.engine.mcp.McpLowFootprint;
import io.github.jdubois.bootui.engine.mcp.McpScanSummaries;
import io.github.jdubois.bootui.engine.mcp.McpTool;
import io.github.jdubois.bootui.engine.mcp.McpToolCatalog;
import io.github.jdubois.bootui.engine.mcp.McpToolDescriptions;
import io.github.jdubois.bootui.engine.memory.LowFootprintService;
import io.github.jdubois.bootui.engine.memory.MemoryAgentViews;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;

/**
 * Builds the catalog of MCP tools exposed by the BootUI MCP server.
 *
 * <p>Tools are thin adapters over the existing BootUI controllers; they reuse the same services,
 * immutable {@code record} DTOs, {@code SecretMasker}/{@code expose-values} handling, and self-data
 * filtering, so the agent sees exactly the sanitized shape the browser UI sees. Each tool's argument
 * schema, backing panel id, and action flag come from {@link McpToolCatalog}, the shared registry every
 * stack is built from, so the engine {@code McpDispatcher} can enforce per-panel enable/read-only
 * toggles and no two stacks can describe the same tool differently. Argument normalization (the
 * optional {@code query} filter and the
 * {@code bootui.mcp.max-results} cap on {@code limit}) is applied once by the engine, so each handler
 * simply reads {@link McpArguments#query()} / {@link McpArguments#limit()}.
 */
public class BootUiMcpTools {

    @FunctionalInterface
    private interface ToolRegistration {
        void register(SpringMcpBeanLookup lookup, List<McpTool> registry);
    }

    private final ToolRegistration coreRegistration;
    private volatile ToolRegistration passiveRegistration;
    private volatile ConfigurableListableBeanFactory beanFactory;
    private volatile ObjectProvider<PanelsController> panels;
    private volatile ObjectProvider<LowFootprintService> lowFootprint;
    private volatile PanelsController panelsController;
    private volatile List<McpTool> tools;

    public BootUiMcpTools(
            ObjectProvider<OverviewController> overview,
            ObjectProvider<HealthController> health,
            ObjectProvider<ConfigController> config,
            ObjectProvider<BeansController> beans,
            ObjectProvider<MappingsController> mappings,
            ObjectProvider<ExceptionsController> exceptions,
            ObjectProvider<LiveActivityController> liveActivity,
            ObjectProvider<SecurityLogsController> securityLogs,
            ObjectProvider<SqlTraceController> sqlTrace,
            ObjectProvider<TransactionsController> transactions,
            ObjectProvider<TracesController> traces,
            ObjectProvider<LogTailController> logTail,
            ObjectProvider<HttpExchangesController> httpExchanges,
            ObjectProvider<ArchitectureController> architecture,
            ObjectProvider<SpringController> spring,
            ObjectProvider<HibernateController> hibernate,
            ObjectProvider<MemoryController> memory,
            ObjectProvider<SecurityAdvisorOperations> security,
            ObjectProvider<PentestingController> pentesting,
            ObjectProvider<RestApiController> restApi,
            ObjectProvider<GraalVmController> graalvm,
            ObjectProvider<CracController> crac,
            ObjectProvider<DatabaseAdvisorController> databaseAdvisor,
            ObjectProvider<PostgresqlController> postgresql,
            ObjectProvider<MySqlController> mysql,
            ObjectProvider<OracleController> oracle,
            ObjectProvider<VulnerabilitiesController> vulnerabilities,
            ObjectProvider<LoggersController> loggers,
            ObjectProvider<ConditionsController> conditions,
            ObjectProvider<ScheduledController> scheduled,
            ObjectProvider<FaultToleranceController> faultTolerance,
            ObjectProvider<SpringCacheController> cache,
            ObjectProvider<DatabaseConnectionPoolsController> connectionPools,
            ObjectProvider<RuntimeInsightsController> runtimeInsights,
            ObjectProvider<JavaAgentController> javaAgent,
            ObjectProvider<CodeInventoryController> codeInventory,
            ObjectProvider<CodePathsController> codePaths,
            ObjectProvider<SideEffectsController> sideEffects) {
        this.coreRegistration = (lookup, registry) -> registerCoreTools(
                lookup,
                registry,
                overview,
                health,
                config,
                beans,
                mappings,
                exceptions,
                liveActivity,
                securityLogs,
                sqlTrace,
                transactions,
                traces,
                logTail,
                httpExchanges,
                architecture,
                spring,
                hibernate,
                memory,
                security,
                pentesting,
                restApi,
                graalvm,
                crac,
                databaseAdvisor,
                postgresql,
                mysql,
                oracle,
                vulnerabilities,
                loggers,
                conditions,
                scheduled,
                faultTolerance,
                cache,
                connectionPools,
                runtimeInsights,
                javaAgent,
                codeInventory,
                codePaths,
                sideEffects);
    }

    private void registerCoreTools(
            SpringMcpBeanLookup lookup,
            List<McpTool> registry,
            ObjectProvider<OverviewController> overview,
            ObjectProvider<HealthController> health,
            ObjectProvider<ConfigController> config,
            ObjectProvider<BeansController> beans,
            ObjectProvider<MappingsController> mappings,
            ObjectProvider<ExceptionsController> exceptions,
            ObjectProvider<LiveActivityController> liveActivity,
            ObjectProvider<SecurityLogsController> securityLogs,
            ObjectProvider<SqlTraceController> sqlTrace,
            ObjectProvider<TransactionsController> transactions,
            ObjectProvider<TracesController> traces,
            ObjectProvider<LogTailController> logTail,
            ObjectProvider<HttpExchangesController> httpExchanges,
            ObjectProvider<ArchitectureController> architecture,
            ObjectProvider<SpringController> spring,
            ObjectProvider<HibernateController> hibernate,
            ObjectProvider<MemoryController> memory,
            ObjectProvider<SecurityAdvisorOperations> security,
            ObjectProvider<PentestingController> pentesting,
            ObjectProvider<RestApiController> restApi,
            ObjectProvider<GraalVmController> graalvm,
            ObjectProvider<CracController> crac,
            ObjectProvider<DatabaseAdvisorController> databaseAdvisor,
            ObjectProvider<PostgresqlController> postgresql,
            ObjectProvider<MySqlController> mysql,
            ObjectProvider<OracleController> oracle,
            ObjectProvider<VulnerabilitiesController> vulnerabilities,
            ObjectProvider<LoggersController> loggers,
            ObjectProvider<ConditionsController> conditions,
            ObjectProvider<ScheduledController> scheduled,
            ObjectProvider<FaultToleranceController> faultTolerance,
            ObjectProvider<SpringCacheController> cache,
            ObjectProvider<DatabaseConnectionPoolsController> connectionPools,
            ObjectProvider<RuntimeInsightsController> runtimeInsights,
            ObjectProvider<JavaAgentController> javaAgent,
            ObjectProvider<CodeInventoryController> codeInventory,
            ObjectProvider<CodePathsController> codePaths,
            ObjectProvider<SideEffectsController> sideEffects) {
        // Check bean presence without instantiating @Lazy controllers at catalog-listing time;
        // conditionally-registered controllers (e.g. Hibernate, Spring Security) may be absent depending on
        // the host app's classpath, so the matching tool is omitted rather than failing the server.
        var overviewBean = lookup.lazy(overview, OverviewController.class);
        var healthBean = lookup.lazy(health, HealthController.class);
        var configBean = lookup.lazy(config, ConfigController.class);
        var beansBean = lookup.lazy(beans, BeansController.class);
        var mappingsBean = lookup.lazy(mappings, MappingsController.class);
        var exceptionsBean = lookup.lazy(exceptions, ExceptionsController.class);
        var liveActivityBean = lookup.lazy(liveActivity, LiveActivityController.class);
        var securityLogsBean = lookup.lazy(securityLogs, SecurityLogsController.class);
        var sqlTraceBean = lookup.lazy(sqlTrace, SqlTraceController.class);
        var transactionsBean = lookup.lazy(transactions, TransactionsController.class);
        var tracesBean = lookup.lazy(traces, TracesController.class);
        var logTailBean = lookup.lazy(logTail, LogTailController.class);
        var httpExchangesBean = lookup.lazy(httpExchanges, HttpExchangesController.class);
        var architectureBean = lookup.lazy(architecture, ArchitectureController.class);
        var springBean = lookup.lazy(spring, SpringController.class);
        var hibernateBean = lookup.lazy(hibernate, HibernateController.class);
        var memoryBean = lookup.lazy(memory, MemoryController.class);
        var securityBean = lookup.lazy(security, SecurityAdvisorOperations.class);
        var pentestingBean = lookup.lazy(pentesting, PentestingController.class);
        var restApiBean = lookup.lazy(restApi, RestApiController.class);
        var graalvmBean = lookup.lazy(graalvm, GraalVmController.class);
        var cracBean = lookup.lazy(crac, CracController.class);
        var databaseAdvisorBean = lookup.lazy(databaseAdvisor, DatabaseAdvisorController.class);
        var postgresqlBean = lookup.lazy(postgresql, PostgresqlController.class);
        var mysqlBean = lookup.lazy(mysql, MySqlController.class);
        var oracleBean = lookup.lazy(oracle, OracleController.class);
        var vulnerabilitiesBean = lookup.lazy(vulnerabilities, VulnerabilitiesController.class);
        var loggersBean = lookup.lazy(loggers, LoggersController.class);
        var conditionsBean = lookup.lazy(conditions, ConditionsController.class);
        var scheduledBean = lookup.lazy(scheduled, ScheduledController.class);
        var faultToleranceBean = lookup.lazy(faultTolerance, FaultToleranceController.class);
        var cacheBean = lookup.lazy(cache, SpringCacheController.class);
        var connectionPoolsBean = lookup.lazy(connectionPools, DatabaseConnectionPoolsController.class);
        var runtimeInsightsBean = lookup.lazy(runtimeInsights, RuntimeInsightsController.class);
        var javaAgentBean = lookup.lazy(javaAgent, JavaAgentController.class);
        var codeInventoryBean = lookup.lazy(codeInventory, CodeInventoryController.class);
        var codePathsBean = lookup.lazy(codePaths, CodePathsController.class);
        var sideEffectsBean = lookup.lazy(sideEffects, SideEffectsController.class);

        // --- Advisor tools (panel actions; refused when the backing panel is read-only) ---
        if (architectureBean != null) {
            registry.add(tool(
                    "get_architecture_rule_violations",
                    McpToolDescriptions.spring("get_architecture_rule_violations"),
                    args -> architectureBean
                            .get()
                            .ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "architecture_scan",
                    McpToolDescriptions.spring("architecture_scan"),
                    args -> McpScanSummaries.architecture(architectureBean.get().scan())));
            registry.add(tool(
                    "get_architecture_report",
                    McpToolDescriptions.spring("get_architecture_report"),
                    args -> architectureBean.get().architecture()));
        }
        if (springBean != null) {
            registry.add(tool(
                    "get_spring_rule_violations",
                    McpToolDescriptions.spring("get_spring_rule_violations"),
                    args -> springBean.get().ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "spring_scan",
                    McpToolDescriptions.spring("spring_scan"),
                    args -> McpScanSummaries.spring(springBean.get().scan())));
            registry.add(tool(
                    "get_spring_report",
                    McpToolDescriptions.spring("get_spring_report"),
                    args -> springBean.get().spring()));
        }
        if (hibernateBean != null) {
            registry.add(tool(
                    "get_hibernate_rule_violations",
                    McpToolDescriptions.spring("get_hibernate_rule_violations"),
                    args -> hibernateBean.get().ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "hibernate_scan",
                    McpToolDescriptions.spring("hibernate_scan"),
                    args -> McpScanSummaries.hibernate(hibernateBean.get().scan())));
            registry.add(tool(
                    "get_hibernate_report",
                    McpToolDescriptions.spring("get_hibernate_report"),
                    args -> hibernateBean.get().hibernate()));
        }
        if (memoryBean != null) {
            registry.add(tool(
                    "get_memory_rule_violations",
                    McpToolDescriptions.spring("get_memory_rule_violations"),
                    args -> memoryBean.get().ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "memory_scan",
                    McpToolDescriptions.spring("memory_scan"),
                    args -> McpScanSummaries.memory(memoryBean.get().scan())));
            registry.add(tool(
                    "get_memory_report",
                    McpToolDescriptions.spring("get_memory_report"),
                    args -> memoryBean.get().memory()));
        }
        if (securityBean != null) {
            registry.add(tool(
                    "get_security_rule_violations",
                    McpToolDescriptions.spring("get_security_rule_violations"),
                    args -> securityBean.get().ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "security_scan",
                    McpToolDescriptions.spring("security_scan"),
                    args -> McpScanSummaries.security(securityBean.get().scan())));
            registry.add(tool(
                    "get_security_report",
                    McpToolDescriptions.spring("get_security_report"),
                    args -> securityBean.get().security()));
        }
        if (pentestingBean != null) {
            registry.add(tool(
                    "pentest_scan",
                    McpToolDescriptions.spring("pentest_scan"),
                    args -> McpScanSummaries.pentest(pentestingBean.get().scan())));
            registry.add(tool(
                    "get_pentest_report",
                    McpToolDescriptions.spring("get_pentest_report"),
                    args -> pentestingBean.get().pentesting()));
            registry.add(tool(
                    "get_pentest_surface",
                    McpToolDescriptions.spring("get_pentest_surface"),
                    args -> pentestingBean.get().surface(args.query(), args.limit())));
            registry.add(tool(
                    "get_pentest_status",
                    McpToolDescriptions.spring("get_pentest_status"),
                    args -> pentestingBean.get().status()));
            registry.add(tool(
                    "pentest_abort",
                    McpToolDescriptions.spring("pentest_abort"),
                    args -> pentestingBean.get().abort()));
            registry.add(tool(
                    "get_pentest_personas",
                    McpToolDescriptions.spring("get_pentest_personas"),
                    args -> pentestingBean.get().personas()));
            registry.add(tool(
                    "get_pentest_targets",
                    McpToolDescriptions.spring("get_pentest_targets"),
                    args -> pentestingBean.get().targets()));
            registry.add(tool(
                    "start_pentest_targets",
                    McpToolDescriptions.spring("start_pentest_targets"),
                    args -> pentestingBean.get().startTargets()));
            registry.add(tool(
                    "stop_pentest_targets",
                    McpToolDescriptions.spring("stop_pentest_targets"),
                    args -> pentestingBean.get().stopTargets()));
            registry.add(tool(
                    "clear_pentest_targets",
                    McpToolDescriptions.spring("clear_pentest_targets"),
                    args -> pentestingBean.get().clearTargets()));
            registry.add(tool(
                    "pentest_bola_scan",
                    McpToolDescriptions.spring("pentest_bola_scan"),
                    args -> pentestingBean.get().runBola(args.query(), args.limit())));
            registry.add(tool(
                    "get_pentest_findings",
                    McpToolDescriptions.spring("get_pentest_findings"),
                    args -> pentestingBean.get().findings()));
            registry.add(tool(
                    "pentest_probe",
                    McpToolDescriptions.spring("pentest_probe"),
                    args -> pentestingBean.get().probe(args.query(), args.limit())));
            registry.add(tool(
                    "pentest_retest",
                    McpToolDescriptions.spring("pentest_retest"),
                    args -> pentestingBean.get().retest(args.id())));
        }
        if (restApiBean != null) {
            registry.add(tool(
                    "get_rest_api_rule_violations",
                    McpToolDescriptions.spring("get_rest_api_rule_violations"),
                    args -> restApiBean.get().ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "rest_api_scan",
                    McpToolDescriptions.spring("rest_api_scan"),
                    args -> McpScanSummaries.restApi(restApiBean.get().scan())));
            registry.add(tool(
                    "get_rest_api_report",
                    McpToolDescriptions.spring("get_rest_api_report"),
                    args -> restApiBean.get().restApi()));
        }
        if (graalvmBean != null) {
            registry.add(tool(
                    "graalvm_scan",
                    McpToolDescriptions.spring("graalvm_scan"),
                    args -> McpScanSummaries.graalvm(graalvmBean.get().scan(false))));
            registry.add(tool(
                    "get_graalvm_report",
                    McpToolDescriptions.spring("get_graalvm_report"),
                    args -> graalvmBean.get().graalvm()));
        }
        if (cracBean != null) {
            registry.add(tool(
                    "crac_scan",
                    McpToolDescriptions.spring("crac_scan"),
                    args -> McpScanSummaries.crac(cracBean.get().scan())));
            registry.add(tool(
                    "get_crac_report",
                    McpToolDescriptions.spring("get_crac_report"),
                    args -> cracBean.get().crac()));
        }
        if (databaseAdvisorBean != null) {
            registry.add(tool(
                    "get_database_advisor_rule_violations",
                    McpToolDescriptions.spring("get_database_advisor_rule_violations"),
                    args -> databaseAdvisorBean
                            .get()
                            .ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
            registry.add(tool(
                    "database_advisor_scan",
                    McpToolDescriptions.spring("database_advisor_scan"),
                    args -> McpScanSummaries.databaseAdvisor(
                            databaseAdvisorBean.get().scan())));
            registry.add(tool(
                    "get_database_advisor_report",
                    McpToolDescriptions.spring("get_database_advisor_report"),
                    args -> databaseAdvisorBean.get().databaseAdvisor()));
        }
        if (postgresqlBean != null) {
            registry.add(tool(
                    "postgresql_read",
                    McpToolDescriptions.spring("postgresql_read"),
                    args -> McpScanSummaries.postgresql(postgresqlBean.get().read())));
            registry.add(tool(
                    "get_postgresql_report",
                    McpToolDescriptions.spring("get_postgresql_report"),
                    args -> postgresqlBean.get().postgresql()));
        }
        if (mysqlBean != null) {
            registry.add(tool(
                    "mysql_read",
                    McpToolDescriptions.spring("mysql_read"),
                    args -> McpScanSummaries.mysql(mysqlBean.get().read())));
            registry.add(tool(
                    "get_mysql_report",
                    McpToolDescriptions.spring("get_mysql_report"),
                    args -> mysqlBean.get().report()));
        }
        if (oracleBean != null) {
            registry.add(tool(
                    "oracle_read",
                    McpToolDescriptions.spring("oracle_read"),
                    args -> McpScanSummaries.oracle(oracleBean.get().read())));
            registry.add(tool(
                    "get_oracle_report",
                    McpToolDescriptions.spring("get_oracle_report"),
                    args -> oracleBean.get().report()));
        }
        if (vulnerabilitiesBean != null) {
            registry.add(tool(
                    "vulnerabilities_scan",
                    McpToolDescriptions.spring("vulnerabilities_scan"),
                    args -> McpScanSummaries.vulnerabilities(
                            vulnerabilitiesBean.get().scan())));
            registry.add(tool(
                    "get_vulnerabilities_report",
                    McpToolDescriptions.spring("get_vulnerabilities_report"),
                    args -> McpAgentViews.vulnerabilities(
                            vulnerabilitiesBean.get().dependencies(), args.query(), args.limit())));
        }

        // --- Diagnostics / runtime tools ---
        if (liveActivityBean != null) {
            registry.add(tool("get_live_activity", McpToolDescriptions.spring("get_live_activity"), args -> {
                McpAgentViews.ActivityFilter filter = McpAgentViews.ActivityFilter.of(args.query());
                return McpAgentViews.liveActivity(
                        liveActivityBean
                                .get()
                                .activityForMcp(
                                        McpAgentViews.liveActivityFetch(filter, args.limit()),
                                        McpAgentViews.adapterType(filter),
                                        filter.text(),
                                        filter.route(),
                                        filter.namespace(),
                                        filter.application(),
                                        filter.instance(),
                                        filter.run()),
                        filter,
                        args.limit());
            }));
            registry.add(tool(
                    "get_request_profile",
                    McpToolDescriptions.spring("get_request_profile"),
                    args -> liveActivityBean.get().agentProfile(args.id())));
        }
        // --- The BootUI Java agent (docs/PLAN-v2.md §5.13) ---
        if (javaAgentBean != null) {
            registry.add(tool(
                    "get_agent_status",
                    McpToolDescriptions.spring("get_agent_status"),
                    args -> McpAgentViews.agentStatus(javaAgentBean.get().report(), args.query())));
            registry.add(tool(
                    "enable_agent_sensor",
                    McpToolDescriptions.spring("enable_agent_sensor"),
                    args -> McpAgentSensorSwitches.invoke(
                            args.id(),
                            () -> javaAgentBean
                                    .get()
                                    .switchSensor(args.id(), new JavaAgentSensorSwitchRequest(true)))));
            registry.add(tool(
                    "disable_agent_sensor",
                    McpToolDescriptions.spring("disable_agent_sensor"),
                    args -> McpAgentSensorSwitches.invoke(
                            args.id(),
                            () -> javaAgentBean
                                    .get()
                                    .switchSensor(args.id(), new JavaAgentSensorSwitchRequest(false)))));
        }
        if (codeInventoryBean != null) {
            registry.add(tool(
                    "get_code_inventory",
                    McpToolDescriptions.spring("get_code_inventory"),
                    args -> codeInventoryBean.get().agentReport(args.query(), args.limit())));
        }
        if (codePathsBean != null) {
            registry.add(tool(
                    "get_code_paths",
                    McpToolDescriptions.spring("get_code_paths"),
                    args -> codePathsBean.get().agentReport(args.query(), args.limit())));
            registry.add(tool(
                    "compare_code_paths",
                    McpToolDescriptions.spring("compare_code_paths"),
                    args -> codePathsBean.get().agentCompareReport(args.query(), args.limit())));
            registry.add(tool(
                    "pin_code_paths_baseline",
                    McpToolDescriptions.spring("pin_code_paths_baseline"),
                    args -> codePathsBean.get().agentPinBaseline()));
            registry.add(tool(
                    "clear_code_paths_baseline",
                    McpToolDescriptions.spring("clear_code_paths_baseline"),
                    args -> codePathsBean.get().agentClearBaseline()));
            registry.add(tool(
                    "start_method_probe",
                    McpToolDescriptions.spring("start_method_probe"),
                    args -> codePathsBean.get().agentStartProbe(args.id())));
            registry.add(tool(
                    "get_method_probe",
                    McpToolDescriptions.spring("get_method_probe"),
                    args -> codePathsBean.get().agentProbe(args.id())));
        }
        // Side Effects, advertised while the BootUI agent is armed for this run (docs/PLAN-v2.md §5.16).
        if (sideEffectsBean != null) {
            registry.add(tool(
                    "get_side_effects",
                    McpToolDescriptions.spring("get_side_effects"),
                    args -> sideEffectsBean.get().agentReport(args.query(), args.limit())));
        }
        // --- Runtime Insights for agents (docs/PLAN-v2.md §5.6) ---
        // Read at call time, so a next step never names a tool this application does not advertise (M4-21).
        Predicate<String> advertised = RuntimeInsightsAgentView.advertisedBy(this::tools);
        if (runtimeInsightsBean != null) {
            registry.add(tool(
                    "get_runtime_insights",
                    McpToolDescriptions.spring("get_runtime_insights"),
                    args -> RuntimeInsightsAgentView.list(
                            runtimeInsightsBean.get().report(), args.query(), args.limit(), advertised)));
            registry.add(tool(
                    "get_runtime_insight",
                    McpToolDescriptions.spring("get_runtime_insight"),
                    args -> RuntimeInsightsAgentView.detail(
                            runtimeInsightsBean.get().insight(args.id()), advertised)));
            registry.add(tool(
                    "get_runtime_impact",
                    McpToolDescriptions.spring("get_runtime_impact"),
                    args -> RuntimeInsightsAgentView.impact(
                            runtimeInsightsBean.get().impact(args.id()), advertised)));
            registry.add(tool(
                    "get_runtime_run_comparison",
                    McpToolDescriptions.spring("get_runtime_run_comparison"),
                    args -> RuntimeInsightsAgentView.comparison(
                            runtimeInsightsBean.get().comparison(RuntimeInsightsAgentView.runId(args.id())),
                            args.id(),
                            advertised)));
            registry.add(tool(
                    "get_resource_profile",
                    McpToolDescriptions.spring("get_resource_profile"),
                    args -> runtimeInsightsBean.get().agentResourceProfile(args.query())));
            registry.add(tool(
                    "start_resource_profile",
                    McpToolDescriptions.spring("start_resource_profile"),
                    args -> runtimeInsightsBean.get().startResourceProfile()));
            registry.add(tool(
                    "stop_resource_profile",
                    McpToolDescriptions.spring("stop_resource_profile"),
                    args -> runtimeInsightsBean.get().stopResourceProfile()));
            registry.add(tool(
                    "pin_resource_profile_baseline",
                    McpToolDescriptions.spring("pin_resource_profile_baseline"),
                    args -> runtimeInsightsBean.get().agentPinResourceProfileBaseline()));
            registry.add(tool(
                    "clear_resource_profile_baseline",
                    McpToolDescriptions.spring("clear_resource_profile_baseline"),
                    args -> runtimeInsightsBean.get().agentClearResourceProfileBaseline()));
        }
        if (exceptionsBean != null) {
            registry.add(tool(
                    "get_exceptions",
                    McpToolDescriptions.spring("get_exceptions"),
                    args -> exceptionsBean.get().list()));
            registry.add(tool(
                    "get_exception_detail",
                    McpToolDescriptions.spring("get_exception_detail"),
                    args -> exceptionsBean.get().detail(args.id())));
            registry.add(tool("clear_exceptions", McpToolDescriptions.spring("clear_exceptions"), args -> {
                exceptionsBean.get().clear();
                return McpControlAcks.exceptionsCleared(exceptionsBean.get().list());
            }));
        }
        if (securityLogsBean != null) {
            registry.add(tool(
                    "get_security_logs",
                    McpToolDescriptions.spring("get_security_logs"),
                    args -> securityLogsBean.get().logs(null, null, null, null, args.limit())));
        }
        if (sqlTraceBean != null) {
            registry.add(tool(
                    "get_sql_traces",
                    McpToolDescriptions.spring("get_sql_traces"),
                    args -> McpAgentViews.sqlTraces(sqlTraceBean.get().trace(), args.query(), args.limit())));
            registry.add(tool(
                    "clear_sql_traces",
                    McpToolDescriptions.spring("clear_sql_traces"),
                    args -> McpControlAcks.sqlTrace(
                            McpControlAcks.CLEARED, sqlTraceBean.get().clear())));
            registry.add(tool(
                    "pause_sql_trace_recording",
                    McpToolDescriptions.spring("pause_sql_trace_recording"),
                    args -> McpControlAcks.sqlTrace(
                            McpControlAcks.PAUSED, sqlTraceBean.get().recording(new SqlTraceRecordingRequest(false)))));
            registry.add(tool(
                    "resume_sql_trace_recording",
                    McpToolDescriptions.spring("resume_sql_trace_recording"),
                    args -> McpControlAcks.sqlTrace(
                            McpControlAcks.RESUMED, sqlTraceBean.get().recording(new SqlTraceRecordingRequest(true)))));
        }
        if (transactionsBean != null) {
            registry.add(tool(
                    "get_transactions",
                    McpToolDescriptions.spring("get_transactions"),
                    args -> transactionsBean.get().trace()));
            registry.add(tool(
                    "clear_transactions",
                    McpToolDescriptions.spring("clear_transactions"),
                    args -> McpControlAcks.transactions(
                            McpControlAcks.CLEARED, transactionsBean.get().clear())));
            registry.add(tool(
                    "pause_transaction_recording",
                    McpToolDescriptions.spring("pause_transaction_recording"),
                    args -> McpControlAcks.transactions(
                            McpControlAcks.PAUSED,
                            transactionsBean.get().recording(new TransactionRecordingRequest(false)))));
            registry.add(tool(
                    "resume_transaction_recording",
                    McpToolDescriptions.spring("resume_transaction_recording"),
                    args -> McpControlAcks.transactions(
                            McpControlAcks.RESUMED,
                            transactionsBean.get().recording(new TransactionRecordingRequest(true)))));
        }
        if (tracesBean != null) {
            registry.add(tool(
                    "get_traces",
                    McpToolDescriptions.spring("get_traces"),
                    args -> tracesBean.get().list(args.limit())));
            registry.add(tool("clear_traces", McpToolDescriptions.spring("clear_traces"), args -> {
                tracesBean.get().clear();
                return McpControlAcks.tracesCleared(tracesBean.get().list(1));
            }));
        }
        if (logTailBean != null) {
            registry.add(tool(
                    "get_log_tail",
                    McpToolDescriptions.spring("get_log_tail"),
                    args -> McpAgentViews.logTail(logTailBean.get().recent(), args.query(), args.limit())));
        }
        if (httpExchangesBean != null) {
            registry.add(tool(
                    "get_http_exchanges",
                    McpToolDescriptions.spring("get_http_exchanges"),
                    args -> httpExchangesBean.get().exchanges(null, null, null, null, args.limit())));
            registry.add(tool(
                    "get_http_routes",
                    McpToolDescriptions.spring("get_http_routes"),
                    args -> httpExchangesBean.get().routes(args.limit())));
        }

        // --- Core context read tools ---
        if (overviewBean != null) {
            registry.add(tool(
                    "get_overview",
                    McpToolDescriptions.spring("get_overview"),
                    args -> overviewBean.get().overview()));
        }
        if (healthBean != null) {
            registry.add(tool(
                    "get_health",
                    McpToolDescriptions.spring("get_health"),
                    args -> healthBean.get().health()));
        }
        if (configBean != null) {
            registry.add(tool(
                    "get_config",
                    McpToolDescriptions.spring("get_config"),
                    args -> McpAgentViews.config(
                            configBean.get().list(args.query(), null, false, null, args.limit()))));
        }
        if (beansBean != null) {
            registry.add(tool(
                    "get_beans",
                    McpToolDescriptions.spring("get_beans"),
                    args -> beansBean.get().beans(args.query(), null, null, args.limit())));
        }
        if (mappingsBean != null) {
            registry.add(tool(
                    "get_mappings",
                    McpToolDescriptions.spring("get_mappings"),
                    args -> mappingsBean.get().flatMappings(args.query(), null, args.limit())));
        }
        if (loggersBean != null) {
            registry.add(tool(
                    "get_loggers",
                    McpToolDescriptions.spring("get_loggers"),
                    args -> loggersBean.get().loggers(args.query(), null, args.limit())));
        }
        if (conditionsBean != null) {
            registry.add(tool(
                    "get_conditions",
                    McpToolDescriptions.spring("get_conditions"),
                    args -> conditionsBean.get().conditions(args.query(), null, null, args.limit())));
        }
        if (scheduledBean != null) {
            registry.add(tool(
                    "get_scheduled_tasks",
                    McpToolDescriptions.spring("get_scheduled_tasks"),
                    args -> scheduledBean.get().scheduled()));
        }
        if (faultToleranceBean != null) {
            registry.add(tool(
                    "get_fault_tolerance",
                    McpToolDescriptions.spring("get_fault_tolerance"),
                    args -> faultToleranceBean.get().faultTolerance()));
        }
        if (cacheBean != null) {
            registry.add(tool(
                    "get_cache_stats",
                    McpToolDescriptions.spring("get_cache_stats"),
                    args -> cacheBean.get().springCache()));
        }
        if (connectionPoolsBean != null) {
            registry.add(tool(
                    "get_database_connection_pools",
                    McpToolDescriptions.spring("get_database_connection_pools"),
                    args -> connectionPoolsBean.get().pools()));
            registry.add(tool(
                    "get_database_connection_pool_sizing",
                    McpToolDescriptions.spring("get_database_connection_pool_sizing"),
                    args -> connectionPoolsBean.get().sizing()));
        }
    }

    /**
     * Adds passive reads and bounded actions whose controllers are not part of the original MCP
     * constructor contract.
     *
     * <p>Setter injection keeps the existing auto-configuration factory signature stable while still resolving
     * every optional controller through {@link ObjectProvider}. The final filter uses the same panel manifest as
     * the UI, so a controller that renders an unavailable state does not cause its MCP tool to be advertised.</p>
     */
    @Autowired
    void addPassiveReadTools(
            ObjectProvider<PanelsController> panels,
            ObjectProvider<BuildController> build,
            ObjectProvider<BuildAdvisorController> buildAdvisor,
            ObjectProvider<MetricsController> metrics,
            ObjectProvider<HttpSessionsController> httpSessions,
            ObjectProvider<LiveMemoryController> liveMemory,
            ObjectProvider<JvmTuningController> jvmTuning,
            ObjectProvider<HeapDumpController> heapDump,
            ObjectProvider<ThreadDumpController> threads,
            ObjectProvider<StartupController> startup,
            ObjectProvider<ProfileDiffController> profileDiff,
            ObjectProvider<DataController> data,
            ObjectProvider<FlywayController> flyway,
            ObjectProvider<LiquibaseController> liquibase,
            ObjectProvider<SpringSecurityController> springSecurity,
            ObjectProvider<RestClientTraceController> restClientTrace,
            ObjectProvider<AiController> ai,
            ObjectProvider<EmailController> email,
            ObjectProvider<KafkaController> kafka,
            ObjectProvider<RabbitController> rabbit,
            ObjectProvider<JmsController> jms,
            ObjectProvider<DevToolsController> devTools,
            ObjectProvider<DevServicesController> devServices,
            ObjectProvider<HibernateStatisticsController> hibernateStatistics,
            ObjectProvider<WebSocketController> webSockets,
            ObjectProvider<LowFootprintService> lowFootprint) {
        this.panels = panels;
        this.lowFootprint = lowFootprint;
        this.passiveRegistration = (lookup, registry) -> registerPassiveReadTools(
                lookup,
                registry,
                build,
                buildAdvisor,
                metrics,
                httpSessions,
                liveMemory,
                jvmTuning,
                heapDump,
                threads,
                startup,
                profileDiff,
                data,
                flyway,
                liquibase,
                springSecurity,
                restClientTrace,
                ai,
                email,
                kafka,
                rabbit,
                jms,
                devTools,
                devServices,
                hibernateStatistics,
                webSockets);
        this.tools = null;
    }

    @Autowired(required = false)
    void useBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        this.beanFactory = beanFactory;
        this.tools = null;
    }

    private static void registerPassiveReadTools(
            SpringMcpBeanLookup lookup,
            List<McpTool> registry,
            ObjectProvider<BuildController> build,
            ObjectProvider<BuildAdvisorController> buildAdvisor,
            ObjectProvider<MetricsController> metrics,
            ObjectProvider<HttpSessionsController> httpSessions,
            ObjectProvider<LiveMemoryController> liveMemory,
            ObjectProvider<JvmTuningController> jvmTuning,
            ObjectProvider<HeapDumpController> heapDump,
            ObjectProvider<ThreadDumpController> threads,
            ObjectProvider<StartupController> startup,
            ObjectProvider<ProfileDiffController> profileDiff,
            ObjectProvider<DataController> data,
            ObjectProvider<FlywayController> flyway,
            ObjectProvider<LiquibaseController> liquibase,
            ObjectProvider<SpringSecurityController> springSecurity,
            ObjectProvider<RestClientTraceController> restClientTrace,
            ObjectProvider<AiController> ai,
            ObjectProvider<EmailController> email,
            ObjectProvider<KafkaController> kafka,
            ObjectProvider<RabbitController> rabbit,
            ObjectProvider<JmsController> jms,
            ObjectProvider<DevToolsController> devTools,
            ObjectProvider<DevServicesController> devServices,
            ObjectProvider<HibernateStatisticsController> hibernateStatistics,
            ObjectProvider<WebSocketController> webSockets) {

        var buildBean = lookup.lazy(build, BuildController.class);
        if (buildBean != null) {
            registry.add(tool(
                    "get_build_report",
                    McpToolDescriptions.spring("get_build_report"),
                    args -> McpAgentViews.builds(buildBean.get().build())));
        }
        var buildAdvisorBean = lookup.lazy(buildAdvisor, BuildAdvisorController.class);
        if (buildAdvisorBean != null) {
            registry.add(tool(
                    "get_build_advisor_report",
                    McpToolDescriptions.spring("get_build_advisor_report"),
                    args -> buildAdvisorBean.get().buildAdvisor()));
            registry.add(tool(
                    "build_advisor_scan",
                    McpToolDescriptions.spring("build_advisor_scan"),
                    args -> McpScanSummaries.buildAdvisor(buildAdvisorBean.get().scan())));
            registry.add(tool(
                    "get_build_advisor_rule_violations",
                    McpToolDescriptions.spring("get_build_advisor_rule_violations"),
                    args -> buildAdvisorBean
                            .get()
                            .ruleViolations(args.id(), args.scanId(), args.offset(), args.limit())));
        }
        var metricsBean = lookup.lazy(metrics, MetricsController.class);
        if (metricsBean != null) {
            registry.add(tool(
                    "get_metrics",
                    McpToolDescriptions.spring("get_metrics"),
                    args -> metricsBean
                            .get()
                            .metrics(args.query(), null, null, null, null, "0", String.valueOf(args.limit()))));
        }
        var httpSessionsBean = lookup.lazy(httpSessions, HttpSessionsController.class);
        if (httpSessionsBean != null) {
            registry.add(tool(
                    "get_http_sessions",
                    McpToolDescriptions.spring("get_http_sessions"),
                    args -> httpSessionsBean.get().sessions(null)));
        }
        var liveMemoryBean = lookup.lazy(liveMemory, LiveMemoryController.class);
        if (liveMemoryBean != null) {
            registry.add(tool(
                    "get_live_memory",
                    McpToolDescriptions.spring("get_live_memory"),
                    args -> MemoryAgentViews.liveMemory(liveMemoryBean.get().memory(null, null, null, null, null))));
        }
        var jvmTuningBean = lookup.lazy(jvmTuning, JvmTuningController.class);
        if (jvmTuningBean != null) {
            registry.add(tool(
                    "get_jvm_tuning",
                    McpToolDescriptions.spring("get_jvm_tuning"),
                    args -> MemoryAgentViews.jvmTuning(jvmTuningBean.get().jvmTuning(null, null, null, null, null))));
            registry.add(tool(
                    "get_jvm_tuning_advisor",
                    McpToolDescriptions.spring("get_jvm_tuning_advisor"),
                    args -> jvmTuningBean.get().advisorForMcp(args.query())));
            registry.add(tool(
                    "get_startup_check",
                    McpToolDescriptions.spring("get_startup_check"),
                    args -> jvmTuningBean.get().startupCheck()));
        }
        var heapDumpBean = lookup.lazy(heapDump, HeapDumpController.class);
        if (heapDumpBean != null) {
            registry.add(tool(
                    "get_heap_dump_report",
                    McpToolDescriptions.spring("get_heap_dump_report"),
                    args -> heapDumpBean.get().report("", "")));
            registry.add(tool(
                    "analyze_heap_dump",
                    McpToolDescriptions.spring("analyze_heap_dump"),
                    args -> heapDumpBean.get().analyze()));
        }
        var threadsBean = lookup.lazy(threads, ThreadDumpController.class);
        if (threadsBean != null) {
            registry.addAll(io.github.jdubois.bootui.engine.mcp.ThreadAnalysisMcpTools.tools(
                    () -> threadsBean.get().analysisService(), McpToolCatalog.Stack.SPRING_MVC));
            registry.add(tool(
                    "get_threads",
                    McpToolDescriptions.spring("get_threads"),
                    args -> threadsBean.get().threads(args.query(), null, 0, args.limit())));
        }
        var startupBean = lookup.lazy(startup, StartupController.class);
        if (startupBean != null) {
            registry.add(tool(
                    "get_startup_timeline",
                    McpToolDescriptions.spring("get_startup_timeline"),
                    args -> McpAgentViews.startup(startupBean.get().startup(), args.query(), args.limit())));
        }
        var profileDiffBean = lookup.lazy(profileDiff, ProfileDiffController.class);
        if (profileDiffBean != null) {
            registry.add(tool(
                    "get_profile_diff",
                    McpToolDescriptions.spring("get_profile_diff"),
                    args -> profileDiffBean.get().profiles()));
        }
        var dataBean = lookup.lazy(data, DataController.class);
        if (dataBean != null) {
            registry.add(tool(
                    "get_spring_data_repositories",
                    McpToolDescriptions.spring("get_spring_data_repositories"),
                    args -> dataBean.get().repositories()));
        }
        var flywayBean = lookup.lazy(flyway, FlywayController.class);
        if (flywayBean != null) {
            registry.add(tool(
                    "get_flyway_migrations",
                    McpToolDescriptions.spring("get_flyway_migrations"),
                    args -> flywayBean.get().migrations()));
        }
        var liquibaseBean = lookup.lazy(liquibase, LiquibaseController.class);
        if (liquibaseBean != null) {
            registry.add(tool(
                    "get_liquibase_changesets",
                    McpToolDescriptions.spring("get_liquibase_changesets"),
                    args -> liquibaseBean.get().changeSets()));
        }
        var springSecurityBean = lookup.lazy(springSecurity, SpringSecurityController.class);
        if (springSecurityBean != null) {
            registry.add(tool(
                    "get_spring_security",
                    McpToolDescriptions.spring("get_spring_security"),
                    args -> springSecurityBean.get().security()));
        }
        var restClientTraceBean = lookup.lazy(restClientTrace, RestClientTraceController.class);
        if (restClientTraceBean != null) {
            registry.add(tool(
                    "get_rest_client_traces",
                    McpToolDescriptions.spring("get_rest_client_traces"),
                    args -> McpAgentViews.restClientTraces(
                            restClientTraceBean.get().trace(), args.query(), args.limit())));
            registry.add(tool(
                    "clear_rest_client_traces",
                    McpToolDescriptions.spring("clear_rest_client_traces"),
                    args -> McpControlAcks.restClientTrace(
                            McpControlAcks.CLEARED, restClientTraceBean.get().clear())));
            registry.add(tool(
                    "pause_rest_client_recording",
                    McpToolDescriptions.spring("pause_rest_client_recording"),
                    args -> McpControlAcks.restClientTrace(
                            McpControlAcks.PAUSED,
                            restClientTraceBean.get().recording(new RestClientTraceRecordingRequest(false)))));
            registry.add(tool(
                    "resume_rest_client_recording",
                    McpToolDescriptions.spring("resume_rest_client_recording"),
                    args -> McpControlAcks.restClientTrace(
                            McpControlAcks.RESUMED,
                            restClientTraceBean.get().recording(new RestClientTraceRecordingRequest(true)))));
        }
        var aiBean = lookup.lazy(ai, AiController.class);
        if (aiBean != null) {
            registry.add(tool(
                    "get_ai_overview",
                    McpToolDescriptions.spring("get_ai_overview"),
                    args -> aiBean.get().overview()));
        }
        var emailBean = lookup.lazy(email, EmailController.class);
        if (emailBean != null) {
            registry.add(tool(
                    "get_emails",
                    McpToolDescriptions.spring("get_emails"),
                    args -> emailBean.get().list()));
        }
        var kafkaBean = lookup.lazy(kafka, KafkaController.class);
        if (kafkaBean != null) {
            registry.add(tool(
                    "get_kafka_activity",
                    McpToolDescriptions.spring("get_kafka_activity"),
                    args -> kafkaBean.get().list()));
        }
        var rabbitBean = lookup.lazy(rabbit, RabbitController.class);
        if (rabbitBean != null) {
            registry.add(tool(
                    "get_rabbitmq_activity",
                    McpToolDescriptions.spring("get_rabbitmq_activity"),
                    args -> rabbitBean.get().list()));
        }
        var jmsBean = lookup.lazy(jms, JmsController.class);
        if (jmsBean != null) {
            registry.add(tool(
                    "get_jms_activity",
                    McpToolDescriptions.spring("get_jms_activity"),
                    args -> jmsBean.get().list()));
        }
        var devToolsBean = lookup.lazy(devTools, DevToolsController.class);
        if (devToolsBean != null) {
            registry.add(tool(
                    "get_devtools_status",
                    McpToolDescriptions.spring("get_devtools_status"),
                    args -> devToolsBean.get().status()));
        }
        var devServicesBean = lookup.lazy(devServices, DevServicesController.class);
        if (devServicesBean != null) {
            registry.add(tool(
                    "get_dev_services",
                    McpToolDescriptions.spring("get_dev_services"),
                    args -> devServicesBean.get().list()));
        }
        var hibernateStatisticsBean = lookup.lazy(hibernateStatistics, HibernateStatisticsController.class);
        if (hibernateStatisticsBean != null) {
            registry.add(tool(
                    "get_hibernate_statistics",
                    McpToolDescriptions.spring("get_hibernate_statistics"),
                    args -> hibernateStatisticsBean.get().statistics()));
        }
        var webSocketsBean = lookup.lazy(webSockets, WebSocketController.class);
        if (webSocketsBean != null) {
            registry.add(tool(
                    "get_websockets",
                    McpToolDescriptions.spring("get_websockets"),
                    args -> webSocketsBean.get().report()));
        }
    }

    /** Test/extensibility hook that builds the registry from an explicit tool list. */
    BootUiMcpTools(List<McpTool> tools) {
        this.coreRegistration = null;
        this.panelsController = null;
        this.tools = List.copyOf(tools);
    }

    /**
     * Why a panel is unavailable in this application, in the panel manifest's own words, or {@code null} when it is
     * available or not known, so a call to a tool this registry does not advertise can say why.
     */
    private PanelsController resolvePanelsController() {
        PanelsController resolved = this.panelsController;
        if (resolved == null && this.panels != null) {
            resolved = this.panels.getIfAvailable();
            this.panelsController = resolved;
        }
        return resolved;
    }

    private List<McpTool> registeredTools() {
        List<McpTool> current = this.tools;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = this.tools;
            if (current != null) {
                return current;
            }
            SpringMcpBeanLookup lookup = SpringMcpBeanLookup.forBeanFactory(this.beanFactory);
            List<McpTool> registry = new ArrayList<>();
            if (this.coreRegistration != null) {
                this.coreRegistration.register(lookup, registry);
            }
            ToolRegistration passive = this.passiveRegistration;
            if (passive != null) {
                passive.register(lookup, registry);
            }
            Supplier<LowFootprintService> footprint =
                    this.lowFootprint == null ? null : lookup.lazy(this.lowFootprint, LowFootprintService.class);
            if (footprint != null) {
                registry.addAll(McpLowFootprint.tools(footprint, McpToolCatalog.Stack.SPRING_MVC));
            }
            current = footprint == null
                    ? List.copyOf(registry)
                    : registry.stream()
                            .map(tool -> McpLowFootprint.decorate(tool, footprint))
                            .toList();
            this.tools = current;
            return current;
        }
    }

    public String panelUnavailableReason(String panelId) {
        PanelsController controller = resolvePanelsController();
        if (controller == null) {
            return null;
        }
        return controller.panels().panels().stream()
                .filter(panel -> panel.id().equals(panelId) && !panel.available())
                .map(panel -> panel.unavailableReason() == null ? "" : panel.unavailableReason())
                .findFirst()
                .orElse(null);
    }

    /** All tools in advertised order. */
    public List<McpTool> tools() {
        List<McpTool> registered = registeredTools();
        PanelsController controller = resolvePanelsController();
        if (controller == null) {
            return registered;
        }
        Set<String> availablePanelIds = controller.panels().panels().stream()
                .filter(panel -> panel.available())
                .map(panel -> panel.id())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return registered.stream()
                .filter(tool -> availablePanelIds.contains(tool.panelId()))
                .toList();
    }

    /**
     * Builds one advertised tool from the shared {@link McpToolCatalog}.
     *
     * <p>Only the name, description, and handler are adapter-specific. The argument schema, backing panel,
     * and action flag are read back from the catalog, so they cannot be spelled differently here than in the
     * other stacks, and a name this stack is not supposed to advertise fails fast at startup.
     *
     * <p>Every handler is wrapped by {@link SpringMcpToolFailures} at this single point, so a tool that
     * delegates to a controller method cannot report its client error as a server fault by being registered
     * through a path that forgot to translate.
     */
    private static McpTool tool(String name, String description, Function<McpArguments, Object> handler) {
        McpToolCatalog.Entry entry = McpToolCatalog.require(name, McpToolCatalog.Stack.SPRING_MVC);
        return new McpTool(
                name,
                description,
                entry.schema(),
                entry.panelId(),
                entry.action(),
                SpringMcpToolFailures.translating(handler));
    }
}
