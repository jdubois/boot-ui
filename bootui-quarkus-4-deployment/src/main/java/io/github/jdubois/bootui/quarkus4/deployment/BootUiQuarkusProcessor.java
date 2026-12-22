package io.github.jdubois.bootui.quarkus4.deployment;

import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import io.github.jdubois.bootui.engine.javaagent.AgentClaim;
import io.github.jdubois.bootui.engine.javaagent.AgentPackages;
import io.github.jdubois.bootui.engine.javaagent.AgentRequestValues;
import io.github.jdubois.bootui.engine.javaagent.AgentSensorSettings;
import io.github.jdubois.bootui.engine.mcp.McpScanSummaries;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyLicenseStore;
import io.github.jdubois.bootui.engine.vulnerabilities.LocalLicenseEvidence;
import io.github.jdubois.bootui.quarkus4.BootUiEngineProducer;
import io.github.jdubois.bootui.quarkus4.BootUiNativeConsoleBuildTimeConfig;
import io.github.jdubois.bootui.quarkus4.BootUiPathRewriteFilter;
import io.github.jdubois.bootui.quarkus4.BootUiProdShellGuardFilter;
import io.github.jdubois.bootui.quarkus4.BootUiQuarkusAuthenticationFilter;
import io.github.jdubois.bootui.quarkus4.BootUiQuarkusRuntimeDiagnostics;
import io.github.jdubois.bootui.quarkus4.BootUiQuarkusSafetyFilter;
import io.github.jdubois.bootui.quarkus4.BootUiQuarkusStartupBanner;
import io.github.jdubois.bootui.quarkus4.BootUiTelemetryProducer;
import io.github.jdubois.bootui.quarkus4.QuarkusApplicationInfo;
import io.github.jdubois.bootui.quarkus4.QuarkusBasePackageProvider;
import io.github.jdubois.bootui.quarkus4.QuarkusDependencyProvider;
import io.github.jdubois.bootui.quarkus4.QuarkusExposurePolicy;
import io.github.jdubois.bootui.quarkus4.QuarkusMemoryRuntimeConfig;
import io.github.jdubois.bootui.quarkus4.QuarkusPanelAccessFilter;
import io.github.jdubois.bootui.quarkus4.QuarkusPanelAvailability;
import io.github.jdubois.bootui.quarkus4.QuarkusRunStart;
import io.github.jdubois.bootui.quarkus4.QuarkusServerPortSupplier;
import io.github.jdubois.bootui.quarkus4.QuarkusTelemetrySettings;
import io.github.jdubois.bootui.quarkus4.activity.QuarkusActivityCapture;
import io.github.jdubois.bootui.quarkus4.beans.QuarkusBeanDependencies;
import io.github.jdubois.bootui.quarkus4.cli.BootUiCliProducer;
import io.github.jdubois.bootui.quarkus4.cli.QuarkusRun;
import io.github.jdubois.bootui.quarkus4.config.QuarkusConfigProvider;
import io.github.jdubois.bootui.quarkus4.devservices.CapturedDevServices;
import io.github.jdubois.bootui.quarkus4.devservices.QuarkusDevServicesProvider;
import io.github.jdubois.bootui.quarkus4.devservices.RawDevService;
import io.github.jdubois.bootui.quarkus4.errorcontract.QuarkusErrorContract;
import io.github.jdubois.bootui.quarkus4.errorcontract.QuarkusErrorContractProvider;
import io.github.jdubois.bootui.quarkus4.errorcontract.RawErrorHandler;
import io.github.jdubois.bootui.quarkus4.exceptions.QuarkusExceptionCapture;
import io.github.jdubois.bootui.quarkus4.exceptions.QuarkusPreMappingExceptionCaptureHandler;
import io.github.jdubois.bootui.quarkus4.faulttolerance.QuarkusFaultToleranceCapture;
import io.github.jdubois.bootui.quarkus4.faulttolerance.QuarkusFaultTolerancePolicies;
import io.github.jdubois.bootui.quarkus4.faulttolerance.QuarkusFaultTolerancePolicyProvider;
import io.github.jdubois.bootui.quarkus4.faulttolerance.RawFaultTolerancePolicy;
import io.github.jdubois.bootui.quarkus4.faulttolerance.RawFaultToleranceSetting;
import io.github.jdubois.bootui.quarkus4.hibernate.QuarkusHibernateFetchDefaults;
import io.github.jdubois.bootui.quarkus4.javaagent.QuarkusAgentClaim;
import io.github.jdubois.bootui.quarkus4.javaagent.QuarkusAgentClaimLifecycle;
import io.github.jdubois.bootui.quarkus4.logging.QuarkusLogTailCapture;
import io.github.jdubois.bootui.quarkus4.mappings.QuarkusMappingProvider;
import io.github.jdubois.bootui.quarkus4.mappings.QuarkusMappings;
import io.github.jdubois.bootui.quarkus4.mappings.RawMapping;
import io.github.jdubois.bootui.quarkus4.mcp.BootUiMcpProducer;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpEnvelope;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpFailureReporter;
import io.github.jdubois.bootui.quarkus4.mcp.QuarkusMcpTools;
import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.github.jdubois.bootui.quarkus4.quarkusapp.QuarkusAppMetadataStore;
import io.github.jdubois.bootui.quarkus4.scheduled.QuarkusScheduledTaskProvider;
import io.github.jdubois.bootui.quarkus4.scheduled.QuarkusScheduledTasks;
import io.github.jdubois.bootui.quarkus4.scheduled.RawScheduledTask;
import io.github.jdubois.bootui.quarkus4.web.BootUiCliResource;
import io.github.jdubois.bootui.quarkus4.web.BuildAdvisorResource;
import io.github.jdubois.bootui.quarkus4.web.BuildResource;
import io.github.jdubois.bootui.quarkus4.web.CodeInventoryResource;
import io.github.jdubois.bootui.quarkus4.web.CodePathsResource;
import io.github.jdubois.bootui.quarkus4.web.DevServicesResource;
import io.github.jdubois.bootui.quarkus4.web.ExceptionsResource;
import io.github.jdubois.bootui.quarkus4.web.HttpExchangesResource;
import io.github.jdubois.bootui.quarkus4.web.JavaAgentResource;
import io.github.jdubois.bootui.quarkus4.web.LiveActivityResource;
import io.github.jdubois.bootui.quarkus4.web.LiveServiceMapResource;
import io.github.jdubois.bootui.quarkus4.web.McpBridgeResource;
import io.github.jdubois.bootui.quarkus4.web.McpServerResource;
import io.github.jdubois.bootui.quarkus4.web.QuarkusExceptionCaptureFilter;
import io.github.jdubois.bootui.quarkus4.web.QuarkusHttpExchangeCaptureFilter;
import io.github.jdubois.bootui.quarkus4.web.QuarkusPentestPersonaFilter;
import io.github.jdubois.bootui.quarkus4.web.RuntimeInsightsResource;
import io.github.jdubois.bootui.quarkus4.web.SecurityLogsResource;
import io.github.jdubois.bootui.quarkus4.web.SideEffectsResource;
import io.github.jdubois.bootui.quarkus4.web.SqlTraceResource;
import io.github.jdubois.bootui.quarkus4.web.TransactionsResource;
import io.github.jdubois.bootui.quarkus4.websocket.QuarkusWebSockets;
import io.github.jdubois.bootui.quarkus4.websocket.RawWebSocketCallback;
import io.github.jdubois.bootui.quarkus4.websocket.RawWebSocketEndpoint;
import io.github.jdubois.bootui.spi.ErrorHandlerDescriptor;
import io.quarkus.arc.deployment.AdditionalBeanBuildItem;
import io.quarkus.arc.deployment.AnnotationsTransformerBuildItem;
import io.quarkus.arc.deployment.BeanArchiveIndexBuildItem;
import io.quarkus.arc.deployment.ExcludedTypeBuildItem;
import io.quarkus.arc.deployment.SyntheticBeanBuildItem;
import io.quarkus.arc.deployment.ValidationPhaseBuildItem;
import io.quarkus.arc.processor.BeanInfo;
import io.quarkus.arc.processor.BuildExtension;
import io.quarkus.arc.processor.InjectionPointInfo;
import io.quarkus.bootstrap.classloading.QuarkusClassLoader;
import io.quarkus.builder.Version;
import io.quarkus.core.Phase;
import io.quarkus.core.deployment.service.ServiceRegistrar;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.deployment.annotations.BuildProducer;
import io.quarkus.deployment.annotations.BuildStep;
import io.quarkus.deployment.builditem.ApplicationArchivesBuildItem;
import io.quarkus.deployment.builditem.ApplicationIndexBuildItem;
import io.quarkus.deployment.builditem.ApplicationInfoBuildItem;
import io.quarkus.deployment.builditem.CombinedIndexBuildItem;
import io.quarkus.deployment.builditem.DevServicesResultBuildItem;
import io.quarkus.deployment.builditem.FeatureBuildItem;
import io.quarkus.deployment.builditem.GeneratedResourceBuildItem;
import io.quarkus.deployment.builditem.IndexDependencyBuildItem;
import io.quarkus.deployment.builditem.LaunchModeBuildItem;
import io.quarkus.deployment.builditem.RunTimeConfigurationDefaultBuildItem;
import io.quarkus.deployment.builditem.ServiceStartBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageProxyDefinitionBuildItem;
import io.quarkus.deployment.builditem.nativeimage.NativeImageResourceBuildItem;
import io.quarkus.deployment.builditem.nativeimage.ReflectiveClassBuildItem;
import io.quarkus.deployment.builditem.nativeimage.RuntimeInitializedClassBuildItem;
import io.quarkus.deployment.pkg.NativeConfig;
import io.quarkus.deployment.pkg.builditem.CurateOutcomeBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.HibernateOrmIntegrationStaticConfiguredBuildItem;
import io.quarkus.hibernate.orm.deployment.spi.PersistenceUnitDefinedBuildItem;
import io.quarkus.maven.dependency.ResolvedDependency;
import io.quarkus.resteasy.reactive.server.deployment.ResteasyReactiveResourceMethodEntriesBuildItem;
import io.quarkus.resteasy.reactive.server.deployment.SetupEndpointsResultBuildItem;
import io.quarkus.resteasy.reactive.server.spi.PreExceptionMapperHandlerBuildItem;
import io.quarkus.runtime.LaunchMode;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.eclipse.microprofile.config.Config;
import org.eclipse.microprofile.config.ConfigProvider;
import org.eclipse.microprofile.config.ConfigValue;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.AnnotationTransformation;
import org.jboss.jandex.AnnotationValue;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.DotName;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.MethodInfo;
import org.jboss.jandex.ParameterizedType;
import org.jboss.jandex.Type;

/**
 * Build-time wiring for the BootUI Quarkus extension — the analogue of the Spring adapter's
 * {@code BootUiAutoConfiguration}.
 *
 * <p>It indexes the extension runtime jar (so Arc discovers the CDI beans/producer and the Vert.x safety
 * filter, and RESTEasy discovers the {@code @Path} resources) and pins those beans as unremovable. Packaged JVM
 * {@link LaunchMode#NORMAL} stays dark. A native build may explicitly include the console; its runtime activation
 * still requires literal ON/local selection from a standard process source and excludes production parents.
 * {@code @QuarkusTest} runs in {@link LaunchMode#TEST}, so conformance still exercises the JVM console.</p>
 *
 * <p>One thing is <em>not</em> gated by that early return: the shared Vue bundle under
 * {@code META-INF/resources/bootui/} is served by Quarkus' built-in static-resource handler regardless of
 * launch mode — that handler is wired unconditionally by {@code quarkus-vertx-http} for any classpath
 * resource under {@code META-INF/resources/**}, completely independently of this processor, and Quarkus
 * offers no build-time mechanism to exclude a single path from that scan
 * ({@code AdditionalStaticResourceBuildItem}/{@code StaticResourcesBuildItem} are additive-only). Left
 * alone this would leave the empty SPA shell's {@code index.html}/JS/CSS reachable in production, just
 * with no working API behind it. {@link #registerProdShellGuard} closes that gap: it registers
 * {@code BootUiProdShellGuardFilter}, a global Vert.x route filter, via its own build step that is
 * deliberately <strong>not</strong> gated by launch mode — the opposite polarity from every build step
 * above, so the filter is present in {@link LaunchMode#NORMAL} too. The launch-mode decision instead lives
 * inside the filter itself (see its Javadoc): in {@link LaunchMode#NORMAL} it answers a plain 404 for
 * {@code /bootui} and any {@code /bootui/**} path (the static shell, {@code /bootui/api/**}, everything);
 * in every other launch mode it is an immediate no-op pass-through, so dev/{@code @QuarkusTest} behavior is
 * entirely unaffected. Net effect: {@code /bootui}/{@code /bootui/**} is a plain 404 in production, at
 * parity with the Spring adapter, whose {@code BootUiShellGuardAutoConfiguration} answers the same 404 for
 * the same reserved mount whenever BootUI's activation condition resolves to disabled (#856: Spring Boot's
 * default static-resource handling served the packaged shell there too, for exactly the same reason).</p>
 *
 * <p>In dev/test, the static handler only answers the directory index {@code /bootui/} (trailing slash);
 * {@code /bootui} without the trailing slash previously 404'd, so {@code QuarkusIndexResource} — a
 * {@code @Path("/bootui")} JAX-RS resource discovered from the same indexed jar and therefore gated
 * identically to the rest of the console — answers it directly instead of redirecting (see its Javadoc).</p>
 */
class BootUiQuarkusProcessor {

    @BuildStep
    void initializeNativeProcessState(
            NativeConfig nativeConfig, BuildProducer<RuntimeInitializedClassBuildItem> initialized) {
        if (!nativeConfig.enabled()) {
            return;
        }
        // Process entropy and VM handles must never be retained from the image builder.
        initialized.produce(
                new RuntimeInitializedClassBuildItem("io.github.jdubois.bootui.engine.activity.ActivityInstanceIds"));
        initialized.produce(
                new RuntimeInitializedClassBuildItem("io.github.jdubois.bootui.engine.websocket.WebSocketSessionIds"));
        initialized.produce(
                new RuntimeInitializedClassBuildItem("io.github.jdubois.bootui.engine.javaagent.RequestInputSinks"));
        initialized.produce(
                new RuntimeInitializedClassBuildItem("io.github.jdubois.bootui.engine.resources.PauseCollectors"));
        initialized.produce(
                new RuntimeInitializedClassBuildItem("io.github.jdubois.bootui.engine.resources.ThreadReadings"));
    }

    @BuildStep
    BootUiConsoleBuildItem consoleInclusion(
            LaunchModeBuildItem launchMode, NativeConfig nativeConfig, BootUiNativeConsoleBuildTimeConfig config) {
        return new BootUiConsoleBuildItem(launchMode.getLaunchMode(), nativeConfig.enabled(), config.enabled());
    }

    @BuildStep
    BootUiNativeInitializedBuildItem initializeNativeActivation(
            BootUiConsoleBuildItem console, ServiceRegistrar services) {
        boolean included = console.nativeIncluded();
        services.forService("bootui-native-inclusion")
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> BootUiNativeActivation.initialize(included));
        return new BootUiNativeInitializedBuildItem();
    }

    @BuildStep
    ServiceStartBuildItem freezeNativeActivation(
            BootUiNativeInitializedBuildItem initialized, ServiceRegistrar services) {
        services.forService("bootui-native-activation")
                .atPhase(Phase.CONFIG)
                .after("bootui-native-inclusion")
                .onStart(context -> BootUiNativeActivation.freeze());
        return new ServiceStartBuildItem("bootui-native-activation");
    }

    private static final DotName JAX_RS_HTTP_METHOD = DotName.createSimple("jakarta.ws.rs.HttpMethod");
    private static final Set<DotName> STANDARD_JAX_RS_HTTP_METHODS = Set.of(
            DotName.createSimple("jakarta.ws.rs.GET"),
            DotName.createSimple("jakarta.ws.rs.POST"),
            DotName.createSimple("jakarta.ws.rs.PUT"),
            DotName.createSimple("jakarta.ws.rs.DELETE"),
            DotName.createSimple("jakarta.ws.rs.PATCH"),
            DotName.createSimple("jakarta.ws.rs.HEAD"),
            DotName.createSimple("jakarta.ws.rs.OPTIONS"));

    // BootUI's own resources are filtered out of the captured Mappings inventory by package and by path,
    // mirroring the Spring BootUiSelfDataFilter (which inspects the handler class and the request path).
    // Scoped to the Quarkus adapter's own JAX-RS resource package (`...quarkus.web`), not the whole
    // `io.github.jdubois.bootui` root: a bare root-package prefix would also swallow any application code
    // that happens to be packaged under that root (for example a sample/demo app using
    // `io.github.jdubois.bootui.sample`), exactly the boundary the shared engine `InternalPackageMatcher`
    // already draws for the Quarkus adapter (`io.github.jdubois.bootui.quarkus4` + `...core`).
    private static final String BOOTUI_PACKAGE_PREFIX = "io.github.jdubois.bootui.quarkus4";

    /** {@code ACC_SYNTHETIC}, as defined by the JVM class-file format (not exposed by {@link Modifier}). */
    private static final int SYNTHETIC = 0x1000;

    /** {@code ACC_BRIDGE}, as defined by the JVM class-file format (not exposed by {@link Modifier}). */
    private static final int BRIDGE = 0x0040;

    private static final String BOOTUI_PATH_PREFIX = "/bootui";

    // Referenced by class name only: this is the sole OpenTelemetry-importing type in the extension, and
    // the deployment classloader must never load it while augmenting an application that has no
    // quarkus-opentelemetry on its classpath (loading it would resolve its SpanProcessor return type and
    // link the OTel SDK that must stay absent — R2/BF2).
    private static final String OTEL_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiOtelProducer";

    // Referenced by class name only: this is the sole OpenTelemetry-importing type added for Live Activity
    // correlation. Like OTEL_PRODUCER_CLASS, the deployment classloader must never load it while augmenting
    // an application that has no quarkus-opentelemetry on its classpath (loading it would resolve its
    // io.opentelemetry.api.trace.Span reference and link the OTel API that must stay absent — R2/BF2).
    private static final String OTEL_TRACE_ID_PROVIDER_CLASS =
            "io.github.jdubois.bootui.quarkus4.QuarkusOtelTraceIdSource";

    // Referenced by class name only: this is the sole SmallRye-Health-importing type in the extension, and the
    // deployment classloader must never load it while augmenting an application that has no
    // quarkus-smallrye-health on its classpath (loading it would resolve its SmallRyeHealthReporter parameter
    // type and link a type that must stay absent — R2).
    private static final String HEALTH_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiHealthProducer";

    // Referenced by class name only: this is the sole jakarta.persistence-importing type in the extension, and
    // the deployment classloader must never load it while augmenting an application that has no
    // quarkus-hibernate-orm on its classpath (loading it would resolve its EntityManagerFactory parameter type
    // and link the JPA API that must stay absent — R2).
    private static final String HIBERNATE_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiHibernateProducer";

    private static final String CACHE_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiCacheProducer";

    private static final String FLYWAY_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiFlywayProducer";
    private static final String LIQUIBASE_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiLiquibaseProducer";

    // Referenced by class name only: BootUiAgroalProducer @Produces a ConnectionPoolProvider whose
    // implementation (QuarkusAgroalConnectionPoolProvider) imports io.agroal.*; the deployment classloader must
    // never load it while augmenting an application without a JDBC datasource extension on its classpath
    // (loading it would link the Agroal API that must stay absent — R2).
    private static final String AGROAL_PRODUCER_CLASS = "io.github.jdubois.bootui.quarkus4.BootUiAgroalProducer";

    // Referenced by class name only: QuarkusSecurityEventCapture observes io.quarkus.security.spi.runtime
    // .SecurityEvent, so the deployment classloader must never load it while augmenting an application without a
    // security extension (loading it would link the security SPI that must stay absent — R2). The SECURITY
    // capability gate registers it only when present.
    private static final String SECURITY_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.web.QuarkusSecurityEventCapture";

    // Referenced by class name only: QuarkusKafkaProducerCapture / QuarkusKafkaConsumerCapture implement
    // SmallRye Reactive Messaging's io.smallrye.reactive.messaging.OutgoingInterceptor / IncomingInterceptor
    // and read io.smallrye.reactive.messaging.kafka.api metadata, so the deployment classloader must never load
    // them while augmenting an application without quarkus-messaging-kafka (loading them would link the messaging
    // API that must stay absent — R2). The Kafka connector, not the low-level client, supplies these types.
    private static final String KAFKA_CONNECTOR_CLASS = "io.smallrye.reactive.messaging.kafka.KafkaConnector";
    private static final String KAFKA_PRODUCER_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.kafka.QuarkusKafkaProducerCapture";
    private static final String KAFKA_CONSUMER_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.kafka.QuarkusKafkaConsumerCapture";

    // Referenced by class name only: QuarkusRabbitProducerCapture/QuarkusRabbitConsumerCapture observe
    // SmallRye RabbitMQ types, so the deployment classloader must never load them while augmenting an
    // application without quarkus-messaging-rabbitmq. The RABBITMQ capability gate registers them only
    // when present.
    private static final String RABBIT_PRODUCER_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.rabbit.QuarkusRabbitProducerCapture";
    private static final String RABBIT_CONSUMER_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.rabbit.QuarkusRabbitConsumerCapture";

    // Referenced by class name only: QuarkusWebSocketSessionProvider and QuarkusWebSocketConnectionCapture
    // import io.quarkus.websockets.next, so the deployment classloader must never load them while augmenting
    // an application without quarkus-websockets-next (loading them would link an API that must stay absent —
    // R2). registerWebSocketBeans gates them on runtime class presence of WEBSOCKET_CONNECTION_CLASS.
    private static final String WEBSOCKET_SESSION_PROVIDER_CLASS =
            "io.github.jdubois.bootui.quarkus4.websocket.QuarkusWebSocketSessionProvider";
    private static final String WEBSOCKET_CONNECTION_CAPTURE_CLASS =
            "io.github.jdubois.bootui.quarkus4.websocket.QuarkusWebSocketConnectionCapture";

    // The runtime type whose presence tells registerWebSocketBeans that quarkus-websockets-next is on the
    // application's classpath. There is no dedicated WEBSOCKETS_NEXT Capability constant in Quarkus core, so
    // this mirrors the Email and RabbitMQ class-presence pattern. The provided-scope quarkus-websockets-next
    // dependency adds this class transitively, but only when the application itself declares that extension —
    // the provided scope is not transitive (R2).
    private static final String WEBSOCKET_CONNECTION_CLASS = "io.quarkus.websockets.next.WebSocketConnection";

    /** LangChain4j's listener contract, whose presence gates the AI call listener (M3-9). */
    private static final String CHAT_MODEL_LISTENER_CLASS = "dev.langchain4j.model.chat.listener.ChatModelListener";

    private static final String AI_CALL_LISTENER_CLASS = "io.github.jdubois.bootui.quarkus4.ai.QuarkusAiCallListener";

    private static final DotName WEBSOCKET_ANNOTATION = DotName.createSimple("io.quarkus.websockets.next.WebSocket");

    /**
     * The WebSockets Next callback annotations, in the order the panel lists them. Read from the Jandex index
     * by name only, so the deployment classloader never loads the annotation classes themselves.
     */
    private static final List<DotName> WEBSOCKET_CALLBACK_ANNOTATIONS = List.of(
            DotName.createSimple("io.quarkus.websockets.next.OnOpen"),
            DotName.createSimple("io.quarkus.websockets.next.OnTextMessage"),
            DotName.createSimple("io.quarkus.websockets.next.OnBinaryMessage"),
            DotName.createSimple("io.quarkus.websockets.next.OnPingMessage"),
            DotName.createSimple("io.quarkus.websockets.next.OnPongMessage"),
            DotName.createSimple("io.quarkus.websockets.next.OnClose"),
            DotName.createSimple("io.quarkus.websockets.next.OnError"));

    private static final String ORM_SESSION_LISTENER_CLASS =
            "io.github.jdubois.bootui.quarkus4.orm.BootUiHibernateSessionListener";

    private static final String WEBSOCKET_MESSAGE_INTERCEPTOR_CLASS =
            "io.github.jdubois.bootui.quarkus4.websocket.QuarkusWebSocketMessageInterceptor";

    private static final DotName WEBSOCKET_MESSAGE_BINDING =
            DotName.createSimple("io.github.jdubois.bootui.quarkus4.websocket.BootUiWebSocketMessage");

    /** The WebSockets Next callbacks that receive an application message, each of which becomes an execution. */
    private static final List<DotName> WEBSOCKET_MESSAGE_ANNOTATIONS = List.of(
            DotName.createSimple("io.quarkus.websockets.next.OnTextMessage"),
            DotName.createSimple("io.quarkus.websockets.next.OnBinaryMessage"));

    private static final String SCHEDULED_TASK_RUN_RECORDER_CLASS =
            "io.github.jdubois.bootui.quarkus4.scheduled.QuarkusScheduledTaskRunRecorder";

    private static final String SCHEDULED_EXECUTION_INTERCEPTOR_CLASS =
            "io.github.jdubois.bootui.quarkus4.scheduled.QuarkusScheduledExecutionInterceptor";

    private static final String OBSERVER_INTERCEPTOR_CLASS =
            "io.github.jdubois.bootui.quarkus4.appevent.QuarkusObserverInterceptor";

    private static final DotName OBSERVED_EVENT_BINDING =
            DotName.createSimple("io.github.jdubois.bootui.quarkus4.appevent.BootUiObservedEvent");

    private static final DotName OBSERVES = DotName.createSimple("jakarta.enterprise.event.Observes");

    private static final DotName OBSERVES_ASYNC = DotName.createSimple("jakarta.enterprise.event.ObservesAsync");

    private static final DotName SCHEDULED_EXECUTION_BINDING =
            DotName.createSimple("io.github.jdubois.bootui.quarkus4.scheduled.BootUiScheduledExecution");

    /** {@code io.quarkus.scheduler.Scheduled} and its repeatable container, named so no scheduler type is loaded. */
    private static final List<DotName> SCHEDULED_ANNOTATIONS = List.of(
            DotName.createSimple("io.quarkus.scheduler.Scheduled"),
            DotName.createSimple("io.quarkus.scheduler.Scheduled$Schedules"));

    // Referenced by class name only: QuarkusEmailCapture observes io.quarkus.mailer.SentMail, so the deployment
    // classloader must never load it while augmenting an application without quarkus-mailer (loading it would link
    // the mailer API that must stay absent — R2). There is no MAILER capability, so registerEmail gates on
    // runtime class presence of io.quarkus.mailer.reactive.ReactiveMailer instead.
    private static final String EMAIL_CAPTURE_CLASS = "io.github.jdubois.bootui.quarkus4.web.QuarkusEmailCapture";

    // The runtime type whose presence tells registerEmail that quarkus-mailer is on the application's classpath.
    private static final String REACTIVE_MAILER_CLASS = "io.quarkus.mailer.reactive.ReactiveMailer";

    // The runtime type whose presence tells registerRabbitCapture that quarkus-messaging-rabbitmq is on the
    // application's classpath. There is no dedicated RABBITMQ Capability constant in Quarkus core, so we gate
    // on a SmallRye RabbitMQ connector class, matching the Email-panel pattern. The provided-scope
    // quarkus-messaging-rabbitmq dependency adds this class transitively, but only when the application
    // itself declares that extension — the provided scope is not transitive (R2).
    private static final String INCOMING_RABBITMQ_METADATA_CLASS =
            "io.smallrye.reactive.messaging.rabbitmq.IncomingRabbitMQMetadata";

    // The MicroProfile REST Client Listener that hooks BootUI's filter into every @RegisterRestClient proxy.
    // Referenced by string name only so the deployment classloader never loads it in an app without
    // quarkus-rest-client (it implements RestClientListener from microprofile-rest-client-api,
    // which is absent when the REST Client extension is absent — R2).
    private static final String REST_CLIENT_TRACE_LISTENER_CLASS =
            "io.github.jdubois.bootui.quarkus4.restclienttrace.QuarkusRestClientTraceListener";
    private static final String REST_CLIENT_LISTENER_SERVICE =
            "org.eclipse.microprofile.rest.client.spi.RestClientListener";

    // Referenced by class name only: BootUiSqlTraceProducer @Produces an Alternative DataSource that wraps the
    // default Agroal pool, and imports io.agroal.*; the deployment classloader must never load it without a JDBC
    // datasource extension on the classpath. Gated identically to AGROAL_PRODUCER_CLASS (AGROAL, dev/test).
    private static final String SQL_TRACE_PRODUCER_CLASS =
            "io.github.jdubois.bootui.quarkus4.sqltrace.BootUiSqlTraceProducer";

    // Referenced by class name only: BootUiHibernateStatementInspector implements org.hibernate.resource.jdbc
    // .spi.StatementInspector and is marked io.quarkus.hibernate.orm.PersistenceUnitExtension, so the deployment
    // classloader must never load it while augmenting an application without quarkus-hibernate-orm (loading it
    // would link the Hibernate SPI that must stay absent — R2). Gated on HIBERNATE_ORM, dev/test.
    private static final String SQL_TRACE_INSPECTOR_CLASS =
            "io.github.jdubois.bootui.quarkus4.sqltrace.BootUiHibernateStatementInspector";

    @BuildStep
    void registerConsole(
            BootUiConsoleBuildItem console,
            BuildProducer<IndexDependencyBuildItem> indexDependency,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans) {
        if (!console.included()) {
            return; // production: do not expose the console
        }
        // The extension runtime jar is not part of the application index by default; index it so Arc and
        // RESTEasy discover the annotated console types within it.
        indexDependency.produce(new IndexDependencyBuildItem("com.julien-dubois.bootui", "bootui-quarkus-4"));
        if (console.nativeIncluded()) {
            indexDependency.produce(new IndexDependencyBuildItem("com.julien-dubois.bootui", "bootui-engine"));
        }
        // Register the producer (which has @Produces methods) and the SPI-backed beans, and keep them even
        // if Arc's unused-bean analysis can't see the RESTEasy-mediated injection points. The telemetry read
        // services (Traces + AI Framework) are produced unconditionally here — they hold no OpenTelemetry types,
        // so they wire (and render empty) whether or not the app has quarkus-opentelemetry. The OTel-importing
        // capture producer is gated separately in {@link #registerOpenTelemetryCapture}.
        additionalBeans.produce(AdditionalBeanBuildItem.builder()
                .addBeanClasses(
                        BootUiEngineProducer.class,
                        BootUiTelemetryProducer.class,
                        QuarkusTelemetrySettings.class,
                        QuarkusExposurePolicy.class,
                        QuarkusMemoryRuntimeConfig.class,
                        QuarkusServerPortSupplier.class,
                        QuarkusApplicationInfo.class,
                        QuarkusRunStart.class,
                        QuarkusBasePackageProvider.class,
                        QuarkusDependencyProvider.class,
                        QuarkusConfigProvider.class,
                        QuarkusScheduledTaskProvider.class,
                        QuarkusFaultTolerancePolicyProvider.class,
                        QuarkusFaultToleranceCapture.class,
                        QuarkusMappingProvider.class,
                        QuarkusErrorContractProvider.class,
                        QuarkusDevServicesProvider.class,
                        DevServicesResource.class,
                        BuildResource.class,
                        BuildAdvisorResource.class,
                        QuarkusPanelAvailability.class,
                        QuarkusLogTailCapture.class,
                        QuarkusExceptionCapture.class,
                        QuarkusExceptionCaptureFilter.class,
                        ExceptionsResource.class,
                        QuarkusHttpExchangeCaptureFilter.class,
                        QuarkusPentestPersonaFilter.class,
                        HttpExchangesResource.class,
                        LiveActivityResource.class,
                        LiveServiceMapResource.class,
                        RuntimeInsightsResource.class,
                        JavaAgentResource.class,
                        CodeInventoryResource.class,
                        CodePathsResource.class,
                        SideEffectsResource.class,
                        QuarkusAgentClaimLifecycle.class,
                        QuarkusActivityCapture.class,
                        SecurityLogsResource.class,
                        SqlTraceResource.class,
                        TransactionsResource.class,
                        McpServerResource.class,
                        McpBridgeResource.class,
                        BootUiMcpProducer.class,
                        BootUiCliProducer.class,
                        BootUiCliResource.class,
                        QuarkusMcpTools.class,
                        QuarkusMcpEnvelope.class,
                        QuarkusMcpFailureReporter.class,
                        BootUiQuarkusSafetyFilter.class,
                        BootUiPathRewriteFilter.class,
                        BootUiQuarkusAuthenticationFilter.class,
                        QuarkusPanelAccessFilter.class,
                        BootUiQuarkusRuntimeDiagnostics.class,
                        BootUiQuarkusStartupBanner.class)
                .setUnremovable()
                .build());
    }

    /**
     * Registers {@link QuarkusPreMappingExceptionCaptureHandler} as a {@code PreExceptionMapperHandlerBuildItem}
     * — the RESTEasy Reactive extension point Quarkus' own OpenTelemetry extension uses ({@code
     * AttachExceptionHandler}) to observe an exception before it is resolved to a response. This is what
     * closes the one capture gap {@code QuarkusExceptionLogHandler} (feeds on logged throwables) and {@code
     * QuarkusExceptionCaptureFilter} (feeds on {@code RoutingContext.failure()}) cannot reach on their own: an
     * exception resolved by the application's own {@code ExceptionMapper}/{@code @ServerExceptionMapper} that
     * does not itself log the throwable — RESTEasy Reactive never sets {@code RoutingContext.failure()} for a
     * mapper-handled exception, so neither existing feeder ever sees it. Quarkus guarantees this handler runs
     * for every exception about to be mapped, mapped or not, so it also covers the already-handled unhandled-
     * exception case; that overlap is harmless because {@code ExceptionStore.record} dedups by throwable
     * identity — whichever feeder observes a given throwable first simply wins the race, same as the existing
     * two-feeder overlap.
     *
     * <p>The handler is a plain object with no CDI dependencies (see its Javadoc for why), so — unlike {@link
     * #registerConsole} — this needs no {@link AdditionalBeanBuildItem}, just the build item itself. Gated to
     * non-production launch modes, matching every other capture build step: in {@link LaunchMode#NORMAL} the
     * whole console is dark, so there is nothing to feed.</p>
     */
    @BuildStep
    void registerExceptionPreMappingCapture(
            BootUiConsoleBuildItem console,
            BuildProducer<PreExceptionMapperHandlerBuildItem> preExceptionMapperHandlers) {
        if (!console.included()) {
            return; // production: console is dark, no capture
        }
        preExceptionMapperHandlers.produce(
                new PreExceptionMapperHandlerBuildItem(new QuarkusPreMappingExceptionCaptureHandler()));
    }

    /**
     * Registers {@link BootUiProdShellGuardFilter}, the global Vert.x route filter that keeps
     * {@code /bootui}/{@code /bootui/**} a plain 404 in production even though Quarkus' built-in
     * static-resource handler serves the shared Vue bundle under {@code META-INF/resources/bootui/}
     * unconditionally (see the class Javadoc for the full story). Deliberately a <strong>separate,
     * always-on</strong> build step with no {@link LaunchModeBuildItem} parameter and no early return —
     * the opposite polarity from {@link #registerConsole} above, which is skipped entirely in
     * {@link LaunchMode#NORMAL}. If this bean were folded into {@code registerConsole} instead, it would be
     * skipped in production right along with everything else, and the whole point is for it to be present
     * there.
     *
     * <p>No {@link IndexDependencyBuildItem} is needed for this: unlike JAX-RS {@code @Path} resource
     * discovery, an {@link AdditionalBeanBuildItem}'s classes are ad-hoc Jandex-indexed by Arc's own
     * {@code BeanArchiveProcessor} regardless of whether the containing jar was separately indexed, so the
     * filter and its {@code @Observes Filters} registration method are discovered in every launch mode from
     * this build step alone.
     */
    @BuildStep
    AdditionalBeanBuildItem registerProdShellGuard() {
        return AdditionalBeanBuildItem.builder()
                .addBeanClasses(BootUiProdShellGuardFilter.class)
                .setUnremovable()
                .build();
    }

    /**
     * Exposes the Quarkus core version to runtime config as {@code bootui.internal.quarkus-version} so
     * {@code QuarkusApplicationInfo} can report it as the overview {@code frameworkVersion}.
     *
     * <p>The version is only reliably available at build time via {@link Version#getVersion()}; the
     * runtime {@code Package#getImplementationVersion()} returns {@code null} under the Quarkus
     * classloader in dev/test. This default is harmless in production (the console is not wired, so the
     * key is simply never read).</p>
     */
    @BuildStep
    RunTimeConfigurationDefaultBuildItem quarkusVersion() {
        return new RunTimeConfigurationDefaultBuildItem(
                QuarkusApplicationInfo.QUARKUS_VERSION_KEY, Version.getVersion());
    }

    /**
     * Discovers the host application's own base packages at build time and exposes them to runtime config as
     * {@code bootui.internal.base-packages} (a comma-separated list) so {@link QuarkusBasePackageProvider}
     * can hand them to the engine's ArchUnit advisors — the Quarkus analogue of the Spring adapter resolving
     * {@code AutoConfigurationPackages}.
     *
     * <p>The roots are read from {@link ApplicationIndexBuildItem} — the Jandex index of the application root
     * archive, which contains the application's <em>own</em> classes only and excludes dependency jars (so
     * the discovered roots never leak BootUI's own or third-party packages into the scan). Each class's
     * package name is reduced to a minimal, bounded antichain by {@link BasePackageRoots#reduce}, which drops
     * the default and single-segment packages that would otherwise make ArchUnit scan the whole classpath.</p>
     *
     * <p>The step is gated to non-production launch modes: in {@link LaunchMode#NORMAL} the console is never
     * wired, so iterating the index would be wasted build work and the key would never be read. Because the
     * key is a runtime <em>default</em>, an application split across sibling modules (which the application
     * root index does not span) can override it explicitly in {@code application.properties}.</p>
     */
    @BuildStep
    void registerBasePackages(
            BootUiConsoleBuildItem console,
            ApplicationIndexBuildItem applicationIndex,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included()) {
            return; // production: the console is dark, so nothing reads the key
        }
        Set<String> packageNames = new HashSet<>();
        for (ClassInfo classInfo : applicationIndex.getIndex().getKnownClasses()) {
            String fqn = classInfo.name().toString();
            int lastDot = fqn.lastIndexOf('.');
            packageNames.add(lastDot < 0 ? "" : fqn.substring(0, lastDot));
        }
        List<String> roots = BasePackageRoots.reduce(packageNames);
        if (!roots.isEmpty()) {
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                    QuarkusBasePackageProvider.BASE_PACKAGES_KEY, String.join(",", roots)));
        }
    }

    /**
     * Determines whether the application declares any JAX-RS resources and exposes the decision to runtime
     * config as {@link QuarkusPanelAvailability#REST_API_PRESENT_KEY} (default {@code false}) so the REST API
     * advisor panel is available only when there are application controllers to analyse. Counts standard and
     * custom {@code @HttpMethod} annotations on methods in {@link ApplicationIndexBuildItem} (the app's own
     * classes only — never BootUI's or dependency jars), resolving custom annotation metadata through the
     * combined index. A capability gate would be tautological because BootUI itself depends on quarkus-rest.
     * Dev/test only; in {@link LaunchMode#NORMAL} the console is dark.
     */
    @BuildStep
    void registerRestApi(
            BootUiConsoleBuildItem console,
            ApplicationIndexBuildItem applicationIndex,
            CombinedIndexBuildItem combinedIndex,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included()) {
            return;
        }
        IndexView index = applicationIndex.getIndex();
        boolean present = hasRestApiEndpoint(index, combinedIndex.getComputingIndex());
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem(QuarkusPanelAvailability.REST_API_PRESENT_KEY, "" + present));
    }

    static boolean hasRestApiEndpoint(IndexView index) {
        return hasRestApiEndpoint(index, index);
    }

    static boolean hasRestApiEndpoint(IndexView applicationIndex, IndexView annotationIndex) {
        for (ClassInfo classInfo : applicationIndex.getKnownClasses()) {
            if (classInfo.declaredAnnotation(REGISTER_REST_CLIENT) != null) {
                continue;
            }
            for (MethodInfo method : classInfo.methods()) {
                for (AnnotationInstance annotation : method.annotations()) {
                    if (isJaxRsHttpMethod(annotationIndex, annotation.name())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isJaxRsHttpMethod(IndexView index, DotName annotationName) {
        if (STANDARD_JAX_RS_HTTP_METHODS.contains(annotationName)) {
            return true;
        }
        ClassInfo annotationType = index.getClassByName(annotationName);
        return annotationType != null && annotationType.declaredAnnotation(JAX_RS_HTTP_METHOD) != null;
    }

    /**
     * Captures build-time authorization-annotation counts for the Quarkus Security advisor: how many
     * standard Jakarta annotations, {@code @Authenticated}, {@code @PermissionsAllowed}, and
     * {@code @AuthorizationPolicy} sites and JAX-RS endpoints the application declares, emitted as runtime
     * config defaults the advisor reads. Dev/test only.
     */
    @BuildStep
    void registerSecurityAnnotations(
            BootUiConsoleBuildItem console,
            ApplicationIndexBuildItem applicationIndex,
            CombinedIndexBuildItem combinedIndex,
            io.quarkus.arc.deployment.ValidationPhaseBuildItem validation,
            List<io.quarkus.security.spi.AdditionalSecuredMethodsBuildItem> additionalSecurity,
            BuildProducer<io.quarkus.arc.deployment.ValidationPhaseBuildItem.ValidationErrorBuildItem> validationErrors,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included()) {
            return;
        }
        IndexView index = applicationIndex.getIndex();
        // The validation-error producer keeps this observation ordered before Arc finishes validation.
        // Read only bindings already materialized by initialization, never the lazy annotation store.
        var capture = SecurityDeclarationCapture.capture(
                index,
                combinedIndex.getIndex(),
                SecurityDeclarationCapture.materializedMetadata(
                        index, validation.getContext().beans(), additionalSecurity));
        int secured = (int) capture.endpoints().stream()
                .filter(endpoint ->
                        endpoint.access() == io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint.Access.RESTRICTED)
                .count();
        int permit = (int) capture.endpoints().stream()
                .filter(endpoint ->
                        endpoint.access() == io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint.Access.PERMIT)
                .count();
        emit(runtimeDefaults, "bootui.internal.sec.roles-allowed", secured);
        emit(runtimeDefaults, "bootui.internal.sec.permit-all", permit);
        emit(runtimeDefaults, "bootui.internal.sec.deny-all", 0);
        emit(runtimeDefaults, "bootui.internal.sec.authenticated", 0);
        emit(runtimeDefaults, "bootui.internal.sec.quarkus-authz", 0);
        emit(
                runtimeDefaults,
                "bootui.internal.sec.endpoints",
                capture.endpoints().size());
        emit(runtimeDefaults, "bootui.internal.sec.secured-endpoints", secured);
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem("bootui.internal.sec.endpoint-metadata", "true"));
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem("bootui.internal.sec.incomplete", "" + capture.incomplete()));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.custom-authorization", "" + capture.customAuthorization()));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.custom-identity", "" + capture.customIdentity()));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.grpc-services", "" + capture.grpcServices()));
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem("bootui.internal.sec.custom-tls", "" + capture.customTls()));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.custom-headers", "" + capture.customHeaders()));
        for (int i = 0; i < capture.endpoints().size(); i++) {
            var endpoint = capture.endpoints().get(i);
            String prefix = "bootui.internal.sec.endpoint." + i;
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(prefix + ".path", endpoint.path()));
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(prefix + ".method", endpoint.method()));
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                    prefix + ".access", endpoint.access().name()));
            runtimeDefaults.produce(
                    new RunTimeConfigurationDefaultBuildItem(prefix + ".document", "" + endpoint.document()));
        }
    }

    /**
     * Detects whether the {@code io.quarkus:quarkus-rest-csrf} extension is active by checking the build's
     * registered {@link FeatureBuildItem}s for its feature name ({@code "rest-csrf"}) — fixing a previously dead
     * {@code bootui.internal.sec.csrf-present} key that no build step ever populated (QS-CSRF-001 bug fix). The
     * provider additionally reads the live {@code quarkus.rest-csrf.enabled} config flag (default {@code true}),
     * since the extension can be present but explicitly disabled.
     */
    @BuildStep
    void registerCsrfDetection(
            BootUiConsoleBuildItem console,
            List<FeatureBuildItem> features,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included()) {
            return;
        }
        boolean present = features.stream().anyMatch(f -> "rest-csrf".equals(f.getName()));
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem("bootui.internal.sec.csrf-present", "" + present));
    }

    /**
     * Emits build-time presence flags for two Quarkus-specific optional capabilities the Security advisor
     * checks: gRPC server reflection (QS-GRPC-001) and SmallRye GraphQL introspection (QS-GRAPHQL-001). Both
     * are pure presence checks — no optional {@code io.quarkus.grpc.*}/{@code io.smallrye.graphql.*} type is
     * imported at runtime — so unlike the Cache/Flyway/Liquibase/Hibernate ports, no {@link ExcludedTypeBuildItem}
     * gate is needed.
     */
    @BuildStep
    void registerQuarkusSpecificCapabilityFlags(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            List<FeatureBuildItem> features,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included()) {
            return;
        }
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.grpc-present", "" + capabilities.isPresent(Capability.GRPC)));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.graphql-present", "" + capabilities.isPresent(Capability.SMALLRYE_GRAPHQL)));
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec.security-present", "" + capabilities.isPresent(Capability.SECURITY)));
        Map<String, String> securityFeatures = Map.of(
                "oidc",
                "oidc",
                "oidc-client",
                "oidc-client",
                "jwt",
                "smallrye-jwt",
                "jdbc",
                "security-jdbc",
                "properties",
                "security-properties-file",
                "kafka",
                "messaging-kafka",
                "openapi",
                "swagger-ui",
                "health",
                "smallrye-health");
        securityFeatures.forEach((flag, feature) -> runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.sec." + flag + "-present",
                ""
                        + features.stream()
                                .anyMatch(item -> feature.equals(item.getName())
                                        || ("oidc-client".equals(feature)
                                                && ("oidc-client-reactive-filter".equals(item.getName())
                                                        || "oidc-client-filter".equals(item.getName())))
                                        || ("messaging-kafka".equals(feature)
                                                && "smallrye-reactive-messaging-kafka".equals(item.getName()))))));
    }

    private static final List<String> QUARKUS_AUTHORIZATION_ANNOTATIONS =
            List.of("io.quarkus.security.PermissionsAllowed", "io.quarkus.vertx.http.security.AuthorizationPolicy");

    private static final List<String> ENDPOINT_SECURITY_ANNOTATIONS = List.of(
            "jakarta.annotation.security.RolesAllowed",
            "jakarta.annotation.security.PermitAll",
            "jakarta.annotation.security.DenyAll",
            "io.quarkus.security.Authenticated",
            "io.quarkus.security.PermissionsAllowed",
            "io.quarkus.vertx.http.security.AuthorizationPolicy");

    static int quarkusAuthorizationAnnotationCount(IndexView index) {
        return QUARKUS_AUTHORIZATION_ANNOTATIONS.stream()
                .mapToInt(annotation ->
                        index.getAnnotations(DotName.createSimple(annotation)).size())
                .sum();
    }

    static boolean isSecuredEndpoint(MethodInfo method) {
        for (String sec : ENDPOINT_SECURITY_ANNOTATIONS) {
            DotName name = DotName.createSimple(sec);
            if (method.hasAnnotation(name) || method.declaringClass().declaredAnnotation(name) != null) {
                return true;
            }
        }
        return false;
    }

    private static void emit(
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults, String key, int value) {
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(key, Integer.toString(value)));
    }

    static boolean hasJdbcDatasource(Capabilities capabilities) {
        return capabilities.isPresent(Capability.AGROAL);
    }

    private static final DotName PATH = DotName.createSimple("jakarta.ws.rs.Path");
    private static final DotName REGISTER_REST_CLIENT =
            DotName.createSimple("org.eclipse.microprofile.rest.client.inject.RegisterRestClient");

    /** The seven JAX-RS HTTP-method annotations ({@code @GET}, {@code @POST}, …) by fully-qualified name. */
    private static final List<String> JAXRS_HTTP_METHODS = List.of(
            "jakarta.ws.rs.GET",
            "jakarta.ws.rs.POST",
            "jakarta.ws.rs.PUT",
            "jakarta.ws.rs.DELETE",
            "jakarta.ws.rs.PATCH",
            "jakarta.ws.rs.HEAD",
            "jakarta.ws.rs.OPTIONS");

    private static final DotName PRODUCES = DotName.createSimple("jakarta.ws.rs.Produces");

    /** The Jakarta REST provider SPI implemented by a global exception mapper. */
    private static final DotName EXCEPTION_MAPPER = DotName.createSimple("jakarta.ws.rs.ext.ExceptionMapper");

    /** Quarkus REST's per-method exception mapper, usable globally or on a {@code @Path} resource. */
    private static final DotName SERVER_EXCEPTION_MAPPER =
            DotName.createSimple("org.jboss.resteasy.reactive.server.ServerExceptionMapper");

    /** {@code @Priority} — the Jakarta REST provider ordering signal (lower wins). */
    private static final DotName PRIORITY = DotName.createSimple("jakarta.annotation.Priority");

    private static final DotName PROVIDER = DotName.createSimple("jakarta.ws.rs.ext.Provider");

    /** Quarkus REST's declarative status override on an exception-mapping method. */
    private static final DotName RESPONSE_STATUS = DotName.createSimple("org.jboss.resteasy.reactive.ResponseStatus");

    private static final DotName JAKARTA_RESPONSE = DotName.createSimple("jakarta.ws.rs.core.Response");
    private static final DotName REST_RESPONSE = DotName.createSimple("org.jboss.resteasy.reactive.RestResponse");

    /**
     * Async carriers unwrapped (by name, one level at a time) to reach the declared payload of an
     * exception-mapping method. Matching on the name keeps the deployment module free of any hard reference
     * to Mutiny or the JDK concurrency types.
     */
    private static final Set<DotName> ERROR_CONTRACT_ASYNC_WRAPPERS = Set.of(
            DotName.createSimple("io.smallrye.mutiny.Uni"),
            DotName.createSimple("java.util.concurrent.CompletionStage"),
            DotName.createSimple("java.util.concurrent.CompletableFuture"));

    private static final DotName CONSUMES = DotName.createSimple("jakarta.ws.rs.Consumes");

    /** Captures resolved, surviving Arc beans and registered REST methods without a late synthetic-bean cycle. */
    @BuildStep
    void registerAppIdioms(
            BootUiConsoleBuildItem console,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ApplicationIndexBuildItem applicationIndex,
            ValidationPhaseBuildItem validationPhase,
            Optional<ResteasyReactiveResourceMethodEntriesBuildItem> resourceMethods,
            Optional<SetupEndpointsResultBuildItem> endpoints,
            Capabilities capabilities,
            BuildProducer<GeneratedResourceBuildItem> generatedResources) {
        if (!console.included()) {
            return;
        }
        var metadata = QuarkusAppMetadataCollector.collect(
                applicationIndex.getIndex(),
                beanArchiveIndex.getIndex(),
                validationPhase.getContext().beans(),
                validationPhase.getContext().getInjectionPoints(),
                resourceMethods,
                endpoints,
                capabilities,
                validationPhase.getContext().get(BuildExtension.Key.ANNOTATION_STORE));
        generatedResources.produce(new GeneratedResourceBuildItem(
                QuarkusAppMetadataStore.RESOURCE_NAME, QuarkusAppMetadataStore.encode(metadata)));
    }

    /**
     * Captures the host application's resolved Maven dependency inventory at build time and exposes it to
     * runtime config as {@code bootui.internal.dependencies} (a comma-separated list of
     * {@code groupId:artifactId:version} coordinates) so {@link QuarkusDependencyProvider} can feed the
     * Dependencies advisor — the Quarkus analogue of the Spring adapter's {@code DependencyCatalog}
     * classpath scan, which is unreliable under the Quarkus runtime classloader.
     *
     * <p>The coordinates are read from {@link CurateOutcomeBuildItem#getApplicationModel()}'s
     * {@code getRuntimeDependencies()} — the fully-resolved runtime classpath of the application, in every
     * packaging layout (jar / fast-jar / native), filtered to {@code jar} artifacts. The application's own
     * artifact is intentionally excluded (it is not an OSV-published package). Each coordinate is
     * defensively skipped if it contains a comma, {@code $} or whitespace, so the comma-delimited channel
     * (split back as a plain {@code String}, never a config list) can never be corrupted nor trip SmallRye
     * {@code ${...}} expression expansion — such characters do not occur in real Maven coordinates.</p>
     *
     * <p>This mirrors {@link #registerBasePackages} exactly: build-time discovery surfaced as a runtime
     * config <em>default</em>. The step is gated to non-production launch modes (in {@link LaunchMode#NORMAL}
     * the console is never wired, so the key is never read). For a typical application this is a few KB,
     * well within the generated default config source's string-constant ceiling; a pathological app with
     * thousands of runtime dependencies could instead use a service-backed synthetic bean like the Mappings panel.</p>
     */
    @BuildStep
    void registerDependencyInventory(
            BootUiConsoleBuildItem console,
            CurateOutcomeBuildItem curateOutcome,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults,
            BuildProducer<GeneratedResourceBuildItem> generatedResources)
            throws IOException {
        if (!console.included()) {
            return; // production: the console is dark, so nothing reads the key
        }
        Set<String> coordinates = new LinkedHashSet<>();
        int skipped =
                collectRuntimeDependencies(curateOutcome.getApplicationModel().getRuntimeDependencies(), coordinates);
        if (!coordinates.isEmpty()) {
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                    QuarkusDependencyProvider.DEPENDENCIES_KEY, String.join(",", coordinates)));
        }
        if (skipped > 0) {
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                    QuarkusDependencyProvider.SKIPPED_KEY, Integer.toString(skipped)));
        }
        DependencyLicenseStore.Capture licenses =
                collectRuntimeLicenses(curateOutcome.getApplicationModel().getRuntimeDependencies(), coordinates);
        generatedResources.produce(new GeneratedResourceBuildItem(
                DependencyLicenseStore.RESOURCE_NAME, DependencyLicenseStore.encode(licenses)));
    }

    static DependencyLicenseStore.Capture collectRuntimeLicenses(
            Iterable<ResolvedDependency> dependencies, Set<String> coordinates) {
        Map<String, DependencyLicensesDto> result = new TreeMap<>();
        int omitted = 0;
        for (ResolvedDependency dependency : dependencies) {
            if (!"jar".equals(dependency.getType()) || dependency.isWorkspaceModule()) {
                continue;
            }
            String coordinate =
                    dependency.getGroupId() + ":" + dependency.getArtifactId() + ":" + dependency.getVersion();
            if (!coordinates.contains(coordinate)) {
                continue;
            }
            if (!result.containsKey(coordinate) && result.size() >= DependencyLicenseStore.MAX_DEPENDENCIES) {
                omitted++;
                continue;
            }
            DependencyLicensesDto evidence = null;
            if (dependency.getResolvedPaths() != null) {
                for (Path path : dependency.getResolvedPaths()) {
                    DependencyLicensesDto current = Files.isRegularFile(path)
                            ? LocalLicenseEvidence.readJar(
                                    path, dependency.getGroupId(), dependency.getArtifactId(), dependency.getVersion())
                            : new DependencyLicensesDto(List.of(), true);
                    evidence = evidence == null ? current : LocalLicenseEvidence.merge(evidence, current);
                }
            }
            if (evidence == null) {
                evidence = new DependencyLicensesDto(List.of(), true);
            }
            result.merge(coordinate, evidence, LocalLicenseEvidence::merge);
        }
        if (omitted > 0) {
            System.getLogger(BootUiQuarkusProcessor.class.getName())
                    .log(System.Logger.Level.WARNING, "Licence capture omitted {0} runtime dependencies", omitted);
        }
        return new DependencyLicenseStore.Capture(result, omitted > 0);
    }

    static int collectRuntimeDependencies(Iterable<ResolvedDependency> dependencies, Set<String> coordinates) {
        int skipped = 0;
        for (ResolvedDependency dependency : dependencies) {
            if (!"jar".equals(dependency.getType()) || dependency.isWorkspaceModule()) {
                continue;
            }
            String coordinate =
                    dependency.getGroupId() + ":" + dependency.getArtifactId() + ":" + dependency.getVersion();
            if (coordinate.indexOf(',') >= 0
                    || coordinate.indexOf('$') >= 0
                    || coordinate.chars().anyMatch(Character::isWhitespace)) {
                // Would corrupt the comma channel or trip ${...} expansion; counted so coverage is not claimed.
                skipped++;
                continue;
            }
            coordinates.add(coordinate);
        }
        return skipped;
    }

    /**
     * Registers the in-process span-capture producer ({@code BootUiOtelProducer}) <strong>only when
     * OpenTelemetry tracing is on the application classpath</strong> and not in production, and otherwise
     * <strong>excludes it from bean discovery entirely</strong>.
     *
     * <p>{@code BootUiOtelProducer} has a {@code @Produces SpanProcessor} method, and the extension runtime
     * jar is Jandex-indexed (so Arc discovers the always-on beans). Arc treats a producer method as
     * bean-defining, so the indexed producer would be discovered <em>unconditionally</em> — and Arc would
     * fail to resolve its {@code io.opentelemetry.sdk.trace.SpanProcessor} return type in an application
     * without {@code quarkus-opentelemetry}, linking the SDK that must stay absent (R2/BF2). A missing CDI
     * scope on the class is therefore <em>not</em> enough; the producer must be actively
     * {@linkplain ExcludedTypeBuildItem excluded} from discovery when OTel is absent. When OTel is present,
     * it is registered (and pinned unremovable, since its {@code SpanProcessor} is consumed by Quarkus
     * OpenTelemetry through a build step Arc's usage analysis cannot see). Quarkus then auto-discovers the
     * produced {@code SpanProcessor} and feeds finished spans through the engine exporter into the shared
     * {@code TelemetryStore}, lighting up the Traces and AI Framework panels with real data.</p>
     */
    @BuildStep
    void registerOpenTelemetryCapture(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean enableCapture = console.included() && capabilities.isPresent(Capability.OPENTELEMETRY_TRACER);
        // The run's start records whether tracing is on (docs/PLAN-v2.md §5.18), without loading an OTel type.
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem(QuarkusRunStart.OTEL_TRACER_PRESENT_KEY, "" + enableCapture));
        // No OpenTelemetry tracing (or production): keep the OTel-importing producer out of bean
        // discovery so Arc never tries to resolve its SpanProcessor return type. Traces/AI still wire
        // via BootUiTelemetryProducer and render empty.
        registerCapabilityGatedBeans(enableCapture, additionalBeans, excludedTypes, OTEL_PRODUCER_CLASS);
    }

    /**
     * Registers the OpenTelemetry-backed {@code QuarkusOtelTraceIdSource} <strong>only when OpenTelemetry
     * tracing is on the application classpath</strong> and not in production, and otherwise
     * <strong>excludes it from bean discovery entirely</strong>. This is the seam that lets the Live Activity
     * timeline correlate signals on Quarkus: the provider reads the active server span's trace id (whose
     * context propagates across the Vert.x event-loop→worker hops), and the HTTP / exception / SQL capture
     * points stamp it so the engine assembler can nest each signal under its owning request.
     *
     * <p>The mechanism mirrors {@link #registerOpenTelemetryCapture} exactly. {@code QuarkusOtelTraceIdSource}
     * has a {@code @Produces TraceIdSource} method and the extension runtime jar is Jandex-indexed, so the
     * indexed producer would be discovered <em>unconditionally</em> — and Arc would fail to resolve the
     * {@code io.opentelemetry.api.trace.Span} it references in an application without
     * {@code quarkus-opentelemetry}, linking the API that must stay absent (R2/BF2). A missing CDI scope is
     * therefore not enough; the producer must be actively {@linkplain ExcludedTypeBuildItem excluded} from
     * discovery when OpenTelemetry is absent. When present it is registered (and pinned unremovable, since its
     * consumers resolve it through {@code Instance<TraceIdSource>} and degrade silently when it is absent).
     * When excluded, no {@code TraceIdSource} bean exists, every capture point stamps {@code null}, and the
     * feed renders flat.</p>
     */
    @BuildStep
    void registerOpenTelemetryCorrelation(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean enableCorrelation = console.included() && capabilities.isPresent(Capability.OPENTELEMETRY_TRACER);
        // No OpenTelemetry tracing (or production): keep the OTel-importing provider out of bean discovery
        // so Arc never tries to resolve the Span it references. The capture points then resolve no
        // TraceIdSource and stamp null, so Live Activity stays flat (the honest status quo).
        registerCapabilityGatedBeans(enableCorrelation, additionalBeans, excludedTypes, OTEL_TRACE_ID_PROVIDER_CLASS);
    }

    /**
     * Registers the in-process health-capture producer ({@code BootUiHealthProducer}) <strong>only when SmallRye
     * Health is on the application classpath</strong> and not in production, and otherwise <strong>excludes it
     * from bean discovery entirely</strong>.
     *
     * <p>The mechanism mirrors {@link #registerOpenTelemetryCapture} exactly. {@code BootUiHealthProducer} has a
     * {@code @Produces HealthProvider} method whose parameter is SmallRye's {@code SmallRyeHealthReporter}, and
     * the extension runtime jar is Jandex-indexed (so Arc discovers the always-on beans). Arc treats a producer
     * method as bean-defining, so the indexed producer would be discovered <em>unconditionally</em> — and Arc
     * would fail to resolve its {@code SmallRyeHealthReporter} parameter in an application without
     * {@code quarkus-smallrye-health}, linking a type that must stay absent (R2). A missing CDI scope on the
     * class is therefore <em>not</em> enough; the producer must be actively {@linkplain ExcludedTypeBuildItem
     * excluded} from discovery when SmallRye Health is absent. When it is present, the producer is registered
     * (and pinned unremovable, since the engine {@code HealthService} that consumes its {@code HealthProvider}
     * is itself injected into the RESTEasy-mediated {@code HealthResource}, which Arc's usage analysis cannot
     * see). The always-produced {@code HealthService} (see {@link io.github.jdubois.bootui.quarkus4
     * .BootUiEngineProducer}) then receives a {@code null} provider when absent and renders the DISABLED root
     * with setup guidance, so the Health panel works on every Quarkus app.</p>
     */
    @BuildStep
    void registerSmallRyeHealthCapture(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean enableCapture = console.included() && capabilities.isPresent(Capability.SMALLRYE_HEALTH);
        // No SmallRye Health (or production): keep the SmallRye-importing producer out of bean discovery so
        // Arc never tries to resolve its SmallRyeHealthReporter parameter. The Health panel still wires via
        // the always-produced HealthService and renders setup guidance.
        registerCapabilityGatedBeans(enableCapture, additionalBeans, excludedTypes, HEALTH_PRODUCER_CLASS);
    }

    /**
     * Class-presence-gated registration of the {@code ChatModelListener} that records Quarkus LangChain4j's model calls
     * in the runtime journal ({@code docs/PLAN-v2.md} §5.18, M3-9). Without LangChain4j, the listener is excluded, so
     * its types are never linked (R2).
     */
    @BuildStep
    void registerAiCalls(
            BootUiConsoleBuildItem console,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        registerCapabilityGatedBeans(
                console.included() && QuarkusClassLoader.isClassPresentAtRuntime(CHAT_MODEL_LISTENER_CLASS),
                additionalBeans,
                excludedTypes,
                AI_CALL_LISTENER_CLASS);
    }

    /**
     * Shared implementation of the R2 capability/class-presence-gated bean registration pattern repeated
     * throughout this processor (e.g. {@link #registerOpenTelemetryCapture}, {@link #registerHibernateAdvisor},
     * {@link #registerCacheAdvisor}, {@link #registerFlyway}, {@link #registerLiquibase},
     * {@link #registerConnectionPools}, {@link #registerSecurityLogs}, {@link #registerKafkaCapture},
     * {@link #registerEmail}): when {@code present} — a non-production launch with the gating capability or
     * class on the application classpath — the optional-dependency-importing bean class(es) are registered
     * (pinned unremovable, since each is reached only through a CDI {@code Instance}/event lookup that Arc's
     * static usage analysis cannot see); otherwise each bean class is actively {@linkplain ExcludedTypeBuildItem
     * excluded} from discovery instead of merely left unannotated. A missing CDI scope alone is not enough: the
     * extension runtime jar is Jandex-indexed, so Arc would discover an annotated producer/observer/interceptor
     * <em>unconditionally</em> regardless of whether its optional dependency is on the classpath (R2) — the
     * exclusion is what keeps that dependency's types unlinked.
     */
    private static void registerCapabilityGatedBeans(
            boolean present,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            String... beanClasses) {
        if (present) {
            additionalBeans.produce(AdditionalBeanBuildItem.builder()
                    .addBeanClasses(beanClasses)
                    .setUnremovable()
                    .build());
        } else {
            for (String beanClass : beanClasses) {
                excludedTypes.produce(new ExcludedTypeBuildItem(beanClass));
            }
        }
    }

    /**
     * Variant of {@link #registerCapabilityGatedBeans(boolean, BuildProducer, BuildProducer, String...)} for
     * build steps that also publish a {@code bootui.internal.*-present=true} runtime-config default when
     * present, so a dynamically-available panel lights up in the {@code /bootui/api/panels} manifest (see
     * {@link QuarkusPanelAvailability}).
     */
    private static void registerCapabilityGatedBeans(
            boolean present,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults,
            String presentKey,
            String... beanClasses) {
        registerCapabilityGatedBeans(present, additionalBeans, excludedTypes, beanClasses);
        if (present) {
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(presentKey, "true"));
        }
    }

    /** Bounded native JSON metadata for the shared contract, plus the adapter's generated inventories. */
    @BuildStep
    void registerNativeSerialization(
            BootUiConsoleBuildItem console,
            CombinedIndexBuildItem combinedIndex,
            BuildProducer<ReflectiveClassBuildItem> reflection,
            BuildProducer<NativeImageResourceBuildItem> resources) {
        if (!console.nativeIncluded()) {
            return;
        }
        String[] dtos = combinedIndex.getIndex().getKnownClasses().stream()
                .filter(info -> info.name().toString().startsWith("io.github.jdubois.bootui.core.dto.")
                        && (info.isRecord() || info.isEnum()))
                .map(info -> info.name().toString())
                .sorted()
                .toArray(String[]::new);
        reflection.produce(ReflectiveClassBuildItem.builder(dtos)
                .constructors()
                .methods()
                .fields()
                .reason("BootUI annotation-free shared JSON DTOs")
                .build());
        reflection.produce(ReflectiveClassBuildItem.builder(McpScanSummaries.Finding.class.getName())
                .constructors()
                .methods()
                .fields()
                .reason("BootUI compact MCP finding rows")
                .build());
        resources.produce(new NativeImageResourceBuildItem(
                QuarkusAppMetadataStore.RESOURCE_NAME,
                QuarkusBeanDependencies.RESOURCE_NAME,
                DependencyLicenseStore.RESOURCE_NAME));
    }

    @BuildStep
    void deferNativeResources(
            BootUiConsoleBuildItem console, BuildProducer<AnnotationsTransformerBuildItem> transformers) {
        if (!console.nativeIncluded()) {
            return;
        }
        DotName applicationScope = DotName.createSimple("jakarta.enterprise.context.ApplicationScoped");
        Set<DotName> explicitScopes = Set.of(
                applicationScope,
                DotName.createSimple("jakarta.enterprise.context.RequestScoped"),
                DotName.createSimple("jakarta.enterprise.context.SessionScoped"),
                DotName.createSimple("jakarta.enterprise.context.ConversationScoped"),
                DotName.createSimple("jakarta.enterprise.context.Dependent"),
                DotName.createSimple("jakarta.inject.Singleton"));
        // The MCP catalog holds resource references. Native-unavailable resources must remain uninstantiated.
        transformers.produce(new AnnotationsTransformerBuildItem(AnnotationTransformation.forClasses()
                .when(context -> {
                    ClassInfo type = context.declaration().asClass();
                    return !type.isInterface()
                            && type.name().toString().startsWith(BOOTUI_PACKAGE_PREFIX + ".web.")
                            && type.hasDeclaredAnnotation(DotName.createSimple("jakarta.ws.rs.Path"))
                            && explicitScopes.stream().noneMatch(type::hasDeclaredAnnotation);
                })
                .transform(context -> context.add(
                        AnnotationInstance.builder(applicationScope).buildWithTarget(context.declaration())))));
    }

    /**
     * Registers Hibernate discovery only for an included console with Hibernate ORM. The producer imports JPA
     * and has an EntityManagerFactory injection point, so merely omitting its additional-bean registration is
     * insufficient: it must be excluded from indexed bean discovery when the optional API is absent.
     */
    @BuildStep
    void registerHibernateAdvisor(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.HIBERNATE_ORM);
        // No Hibernate ORM (or production): keep the jakarta.persistence-importing producer out of bean
        // discovery so Arc never tries to resolve its EntityManagerFactory parameter. The Hibernate scanner
        // still wires via the always-produced HibernateScanner and renders a not-configured report; the panel
        // is reported unavailable in the manifest (HIBERNATE_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.HIBERNATE_PRESENT_KEY,
                HIBERNATE_PRODUCER_CLASS);
    }

    @BuildStep
    void registerHibernateFetchDefaults(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            List<PersistenceUnitDefinedBuildItem> units,
            BuildProducer<HibernateOrmIntegrationStaticConfiguredBuildItem> integrations) {
        if (!console.included() || !capabilities.isPresent(Capability.HIBERNATE_ORM)) return;
        for (PersistenceUnitDefinedBuildItem unit : units) {
            integrations.produce(HibernateOrmIntegrationStaticConfiguredBuildItem.builder(
                            "BootUI fetch defaults", unit.getPersistenceUnitName())
                    .initListener(new QuarkusHibernateFetchDefaults())
                    .build());
        }
    }

    @BuildStep
    void registerHibernatePanacheFacts(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            CurateOutcomeBuildItem curateOutcome,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!console.included() || !capabilities.isPresent(Capability.HIBERNATE_ORM)) return;
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "bootui.internal.hibernate-panache-enhancement",
                Boolean.toString(
                        hasPanacheExtension(curateOutcome.getApplicationModel().getRuntimeDependencies()))));
    }

    static boolean hasPanacheExtension(Iterable<ResolvedDependency> dependencies) {
        for (ResolvedDependency dependency : dependencies) {
            // Only a resolved Quarkus extension proves the platform transformation is installed.
            // A matching API class on the runtime classpath does not.
            if (dependency.isRuntimeExtensionArtifact()
                    && "io.quarkus".equals(dependency.getGroupId())
                    && Set.of("quarkus-hibernate-orm-panache", "quarkus-hibernate-orm-panache-kotlin")
                            .contains(dependency.getArtifactId())) return true;
        }
        return false;
    }

    /**
     * Wires the Quarkus SQL Trace ORM-capture path: a Hibernate {@code StatementInspector}
     * ({@code BootUiHibernateStatementInspector}) Quarkus registers into the persistence unit so
     * Hibernate-issued SQL — which bypasses the wrapped CDI {@code DataSource} that
     * {@code BootUiSqlTraceProducer} traces — is recorded into the same shared engine {@code SqlTraceRecorder}
     * the panel and SSE stream serve. This brings the Quarkus panel to parity with Spring (whose Hibernate
     * uses the wrapped {@code DataSource} bean) for ORM SQL.
     *
     * <p>Gated exactly like {@link #registerHibernateAdvisor}: the inspector statically references
     * {@code org.hibernate.resource.jdbc.spi.StatementInspector} and
     * {@code io.quarkus.hibernate.orm.PersistenceUnitExtension}, optional types that must stay absent without
     * {@code quarkus-hibernate-orm} (R2). When the {@code HIBERNATE_ORM} capability is present (dev/test) it is
     * pinned unremovable so Quarkus discovers it as a persistence-unit extension; otherwise it is
     * {@linkplain ExcludedTypeBuildItem excluded} from discovery so Arc never links the Hibernate SPI. The
     * recorder it feeds is the AGROAL-gated {@code BootUiSqlTraceProducer} bean — always present when Hibernate
     * is (an ORM needs a datasource) — and the inspector resolves it through an {@code Instance}, no-opping if
     * absent.</p>
     */
    @BuildStep
    void registerHibernateSqlTrace(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean present = console.included() && capabilities.isPresent(Capability.HIBERNATE_ORM);
        registerCapabilityGatedBeans(present, additionalBeans, excludedTypes, SQL_TRACE_INSPECTOR_CLASS);
    }

    /**
     * Captures the host application's {@code @io.quarkus.scheduler.Scheduled} methods at build time and exposes
     * them to the runtime as a synthetic {@link QuarkusScheduledTasks} bean,
     * plus a {@code bootui.internal.scheduled-present=true} runtime-config default that lights up the Scheduled
     * Tasks panel in the manifest. This is the build-time-capture pattern (like Architecture base packages and
     * the Vulnerabilities dependency inventory), chosen because the {@code ScheduledTaskDto} contract carries
     * only the static cron/every/initial-delay configuration and target method — all known at build time —
     * whereas the runtime {@code io.quarkus.scheduler.Scheduler} exposes only trigger ids and next-fire times,
     * which the contract does not carry. So no runtime class imports {@code io.quarkus.scheduler.*} (no R2
     * classloading trap, no provided-scope dependency, no {@link ExcludedTypeBuildItem}); the
     * {@link Capability#SCHEDULER} capability gate is the entire safety mechanism.
     *
     * <p>Gated to a non-production launch with {@code quarkus-scheduler} present: when absent (or in
     * {@link LaunchMode#NORMAL}) the synthetic bean is not produced, so {@link QuarkusScheduledTaskProvider}'s
     * {@code Instance} is unsatisfied and the panel is reported unavailable ({@code SCHEDULED_PRESENT_KEY}
     * defaults to {@code false}). The annotation metadata is read from the {@link BeanArchiveIndexBuildItem}
     * Jandex index (the bean archives, which span the application beans the scheduler enhances), and only
     * annotation-discovered jobs are captured — programmatic {@code Scheduler.newJob()} jobs are not, matching
     * the panel's documented scope.</p>
     */
    @BuildStep
    void registerScheduledTasks(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.SCHEDULER);
        if (!present) {
            return; // no scheduler (or production): the panel stays unavailable (key defaults to false)
        }
        List<RawScheduledTask> tasks = scanScheduledTasks(beanArchiveIndex.getIndex());
        services.forService(QuarkusScheduledTasks.class)
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> new QuarkusScheduledTasks(tasks));
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusScheduledTasks.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusScheduledTasks.class)
                .unremovable()
                .done());
        runtimeDefaults.produce(
                new RunTimeConfigurationDefaultBuildItem(QuarkusPanelAvailability.SCHEDULED_PRESENT_KEY, "true"));
    }

    /**
     * Claims the BootUI Java agent at static init in dev and test launch modes ({@code docs/PLAN-v2.md} D34), so
     * startup's first class loads and executors are already the claim's, and a live reload claims again in the same
     * slot. Everything the claim needs is read here, at build time: the application name, the mode (test launch mode
     * claims as {@code test}, which a dev application takes over), the application archive's packages reduced to their
     * common prefixes without BootUI's own modules, and the build-time {@code bootui.agent.*} properties. With
     * {@code bootui.agent.enabled=false} the service releases the agent instead. The synthetic
     * {@link QuarkusAgentClaim} bean keeps the claim reachable for the run; production claims nothing.
     */
    @BuildStep
    void claimJavaAgent(
            LaunchModeBuildItem launchMode,
            ApplicationInfoBuildItem applicationInfo,
            ApplicationArchivesBuildItem archives,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        if (launchMode.getLaunchMode() == LaunchMode.NORMAL) {
            return; // production: BootUI is dark and never claims the agent
        }
        Config config = ConfigProvider.getConfig();
        String application = applicationInfo.getName();
        String mode = agentMode(
                config.getOptionalValue("bootui.agent.mode", String.class).orElse("auto"), launchMode.getLaunchMode());
        boolean enabled = QuarkusRun.agentAllowed(launchMode.getLaunchMode(), config)
                && config.getOptionalValue("bootui.agent.enabled", Boolean.class)
                        .orElse(true);
        AgentSensorSettings defaults = AgentSensorSettings.defaults();
        IndexView rootIndex = archives.getRootArchive().getIndex();
        List<String> packages = agentPackages(
                rootIndex,
                config.getOptionalValues("bootui.agent.packages", String.class).orElse(List.of()));
        var service = services.forService(QuarkusAgentClaim.class).atPhase(Phase.STATIC_INIT);
        if (enabled) {
            var sensors = listOrDefaults(config, "bootui.agent.sensors", defaults.sensors());
            var skipTasks = listOrDefaults(config, "bootui.agent.executors.skip-tasks", defaults.skipTasks());
            var skipThreads = listOrDefaults(config, "bootui.agent.executors.skip-threads", defaults.skipThreads());
            long maxHandoff = config.getOptionalValue("bootui.agent.executors.max-handoff", Duration.class)
                    .orElse(defaults.maxHandoff())
                    .toMillis();
            int capacity = config.getOptionalValue("bootui.agent.ring-capacity", Integer.class)
                    .orElse(defaults.ringCapacity());
            var beanClasses = agentBeanClasses(rootIndex, packages);
            boolean requestValues = config.getOptionalValue("bootui.agent.security-sinks.request-values", Boolean.class)
                    .orElse(false);
            service.onStart(context -> {
                var claim = QuarkusAgentClaim.start(
                        application,
                        mode,
                        packages,
                        sensors,
                        skipTasks,
                        skipThreads,
                        maxHandoff,
                        capacity,
                        beanClasses);
                AgentRequestValues.configure(requestValues);
                return claim;
            });
        } else {
            service.onStart(context -> {
                var released = QuarkusAgentClaim.release(application, mode);
                AgentRequestValues.configure(false);
                return released;
            });
        }
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusAgentClaim.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusAgentClaim.class)
                .unremovable()
                .done());
    }

    /**
     * A list property, its defaults when it is not set, and an empty list when it is set to an empty value, as
     * {@code bootui.agent.sensors=} asks for no sensor ({@code docs/PROPERTIES.md}). MicroProfile Config reads an empty
     * value as no value, so the raw value tells the two apart.
     */
    static List<String> listOrDefaults(Config config, String name, List<String> defaults) {
        Optional<List<String>> values = config.getOptionalValues(name, String.class);
        if (values.isPresent()) {
            // Startup services can only capture immutable collections, not the config provider's mutable lists.
            return List.copyOf(values.get());
        }
        ConfigValue raw = config.getConfigValue(name);
        return raw != null && raw.getRawValue() != null ? List.of() : defaults;
    }

    /** {@code bootui.agent.mode}, or with {@code auto}, test in the test launch mode and dev otherwise. */
    static String agentMode(String configured, LaunchMode launchMode) {
        String mode = configured == null ? "auto" : configured.trim().toLowerCase(Locale.ROOT);
        if (mode.equals(AgentClaim.DEV) || mode.equals(AgentClaim.TEST)) {
            return mode;
        }
        return launchMode == LaunchMode.TEST ? AgentClaim.TEST : AgentClaim.DEV;
    }

    /**
     * Annotations that make a class an ArC bean, or a Quarkus REST resource, read for the agent's {@code code-paths}
     * sensor from the root archive's index, which this build step already consumes, rather than from ArC's bean
     * discovery, so no build-step cycle arises.
     */
    static final List<DotName> AGENT_BEAN_ANNOTATIONS = List.of(
            DotName.createSimple("jakarta.enterprise.context.ApplicationScoped"),
            DotName.createSimple("jakarta.enterprise.context.RequestScoped"),
            DotName.createSimple("jakarta.enterprise.context.SessionScoped"),
            DotName.createSimple("jakarta.enterprise.context.Dependent"),
            DotName.createSimple("jakarta.inject.Singleton"),
            DotName.createSimple("io.quarkus.runtime.Startup"),
            DotName.createSimple("jakarta.ws.rs.Path"),
            DotName.createSimple("jakarta.ws.rs.ext.Provider"));

    /**
     * The application archive's bean classes in {@code packages} ({@code docs/PLAN-v2.md} M5-4a): the classes carrying
     * a bean-defining annotation or {@code @Path} at class level, interfaces left out. Sorted.
     */
    static List<String> agentBeanClasses(IndexView index, List<String> packages) {
        Set<String> names = new TreeSet<>();
        for (DotName annotation : AGENT_BEAN_ANNOTATIONS) {
            for (AnnotationInstance instance : index.getAnnotations(annotation)) {
                if (instance.target() == null || instance.target().kind() != AnnotationTarget.Kind.CLASS) {
                    continue;
                }
                ClassInfo type = instance.target().asClass();
                String name = type.name().toString();
                if (!type.isInterface() && !type.isAnnotation() && inAgentPackages(name, packages)) {
                    names.add(name);
                }
            }
        }
        return List.copyOf(names);
    }

    private static boolean inAgentPackages(String className, List<String> packages) {
        for (String name : packages) {
            if (className.startsWith(name + ".")) {
                return true;
            }
        }
        return false;
    }

    /** The packages of the application archive's classes, reduced, then the configured extra packages. */
    static List<String> agentPackages(IndexView index, List<String> extra) {
        Set<String> packages = new TreeSet<>();
        for (ClassInfo type : index.getKnownClasses()) {
            String name = AgentPackages.packageOf(type.name().toString());
            if (name != null) {
                packages.add(name);
            }
        }
        List<String> claimed = new ArrayList<>(AgentPackages.reduce(packages));
        for (String name : extra == null ? List.<String>of() : extra) {
            if (name != null && !name.isBlank() && !claimed.contains(name.trim())) {
                claimed.add(name.trim());
            }
        }
        return List.copyOf(claimed);
    }

    /**
     * Captures the host application's JAX-RS route mappings at build time and replays them into a synthetic
     * {@link QuarkusMappings} bean for the Mappings panel. The per-route method/produces/consumes detail this
     * panel needs has no clean Quarkus <em>runtime</em> enumeration API, so the routes are read from the
     * {@link BeanArchiveIndexBuildItem} Jandex index (the bean archives, which span the application's own
     * {@code @Path} resources) — the same build-time-capture strategy the Scheduled Tasks, Architecture and
     * Dependencies panels use. {@code quarkus-rest} is a hard dependency of the BootUI extension, so the
     * Mappings panel is statically available (see {@code QuarkusPanelAvailability}); no capability gate or
     * present-key is needed.
     *
     * <p>The deployment {@code ResteasyReactiveResourceMethodEntriesBuildItem} carries the same per-route
     * detail pre-resolved, but it is produced <em>after</em> the Arc bean container is built, so consuming it
     * here while producing a {@link SyntheticBeanBuildItem} (which Arc must see <em>before</em> it builds the
     * container) forms a build-step cycle. Reading the Jandex index — available early, before bean
     * registration — avoids that cycle, exactly as {@link #registerScheduledTasks} does for {@code @Scheduled}.
     * Only annotation-discovered JAX-RS resources are captured; programmatic Vert.x routes and non-bean
     * resource classes are not, matching the panel's documented scope.</p>
     *
     * <p>BootUI's own {@code /bootui} routes are filtered out here at build time, where both the request path
     * <em>and</em> the resource class FQN are available — the two things the Spring
     * {@code BootUiSelfDataFilter} inspects when it filters the Mappings panel. The step runs only in a
     * non-production launch mode (in {@link LaunchMode#NORMAL} the whole BootUI API is dark, so the captured
     * mappings would be unused); when it does not run, the runtime {@code QuarkusMappingProvider} sees an
     * unsatisfied {@code Instance} and the engine renders an empty report.</p>
     */
    @BuildStep
    void registerMappings(
            BootUiConsoleBuildItem console,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        if (!console.included()) {
            return; // production: the BootUI API is not wired, so the captured mappings would be unused
        }
        List<RawMapping> mappings = scanMappings(beanArchiveIndex.getIndex());
        services.forService(QuarkusMappings.class)
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> new QuarkusMappings(mappings));
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusMappings.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusMappings.class)
                .unremovable()
                .done());
    }

    /**
     * Captures the host application's <em>declared</em> exception handlers at build time and replays them
     * into a synthetic {@link QuarkusErrorContract} bean for the REST API panel's error-contract catalogue.
     *
     * <p>Two declaration families are indexed: Jakarta REST {@code ExceptionMapper} implementations (global
     * providers) and Quarkus REST {@code @ServerExceptionMapper} methods (global when declared on a plain
     * bean, resource-local when declared on a {@code @Path} resource). Discovery has to happen here because
     * Quarkus exposes no runtime enumeration of resolved mappers, and because only the Jandex index carries
     * the generic signature ({@code ExceptionMapper<X>}) and the annotations the catalogue reports. Nothing
     * is instantiated or invoked: this reads declarations only, so exception handling itself is unchanged.</p>
     *
     * <p>BootUI's own mappers are filtered out by package, mirroring {@code registerMappings} and the Spring
     * provider. The step only runs in a non-production launch mode (in {@link LaunchMode#NORMAL} the whole
     * BootUI API is dark); when it does not run, the runtime {@code QuarkusErrorContractProvider} sees an
     * unsatisfied {@code Instance} and the engine renders an explicitly unavailable report rather than a
     * misleading empty one.</p>
     */
    @BuildStep
    void registerErrorContract(
            BootUiConsoleBuildItem console,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        if (!console.included()) {
            return; // production: the BootUI API is not wired, so the captured declarations would be unused
        }
        List<RawErrorHandler> handlers = scanErrorHandlers(beanArchiveIndex.getIndex());
        services.forService(QuarkusErrorContract.class)
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> new QuarkusErrorContract(handlers));
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusErrorContract.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusErrorContract.class)
                .unremovable()
                .done());
    }

    /**
     * Captures Arc's resolved injection graph after validation and exposes it to the runtime adapter as a
     * generated classpath resource. Arc intentionally keeps this model at build time; a generated resource
     * avoids a late synthetic-bean cycle and is loaded into Quarkus' dev/test runtime classloader.
     */
    @BuildStep
    void captureBeanDependencies(
            BootUiConsoleBuildItem console,
            ValidationPhaseBuildItem validationPhase,
            BuildProducer<GeneratedResourceBuildItem> generatedResources) {
        if (!console.included()) {
            return;
        }
        // BeanSummary and the shared graph intentionally aggregate duplicate definitions by display name.
        Map<String, Set<String>> graph = new TreeMap<>();
        for (BeanInfo bean : validationPhase.getContext().beans()) {
            String source = arcBeanName(bean);
            if (source == null) {
                continue;
            }
            for (InjectionPointInfo injectionPoint : bean.getAllInjectionPoints()) {
                BeanInfo resolved = injectionPoint.getResolvedBean();
                String dependency = resolved == null ? null : arcBeanName(resolved);
                if (dependency != null && !dependency.equals(source)) {
                    graph.computeIfAbsent(source, ignored -> new LinkedHashSet<>())
                            .add(dependency);
                }
            }
        }
        generatedResources.produce(new GeneratedResourceBuildItem(
                QuarkusBeanDependencies.RESOURCE_NAME, QuarkusBeanDependencies.encode(graph)));
    }

    private static String arcBeanName(BeanInfo bean) {
        if (bean.getName() != null && !bean.getName().isBlank()) {
            return bean.getName();
        }
        if (bean.getBeanClass() == null) {
            return null;
        }
        String className = bean.getBeanClass().toString();
        int separator = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$'));
        String simpleName = className.substring(separator + 1);
        if (simpleName.isEmpty()) {
            return null;
        }
        return simpleName.substring(0, 1).toLowerCase(Locale.ROOT) + simpleName.substring(1);
    }

    /**
     * Builds the raw JAX-RS route list from the Jandex index: every method on a class-level {@code @Path}
     * resource (including JAX-RS annotations inherited from superclasses and implemented interfaces, or concrete
     * beans implementing a {@code @Path}-annotated interface) that carries an HTTP-method annotation or method-level
     * {@code @Path} becomes one {@link RawMapping}. BootUI's own resources are skipped by class FQN and by path.
     */
    static List<RawMapping> scanMappings(IndexView index) {
        Set<RawMapping> mappings = new LinkedHashSet<>();
        for (AnnotationInstance pathAnnotation : index.getAnnotations(PATH)) {
            if (pathAnnotation.target() == null || pathAnnotation.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue; // method-level @Path is handled per-method against its declaring class below
            }
            ClassInfo resource = pathAnnotation.target().asClass();
            if (isBootUiClass(resource)) {
                continue;
            }
            String classPath = annotationString(pathAnnotation);
            if (resource.isInterface()) {
                List<ClassInfo> concreteImpls = index.getAllKnownImplementations(resource.name()).stream()
                        .filter(impl ->
                                !impl.isInterface() && !Modifier.isAbstract(impl.flags()) && !isBootUiClass(impl))
                        .toList();
                if (concreteImpls.isEmpty()) {
                    if (resource.declaredAnnotation(DotName.createSimple(
                                    "org.eclipse.microprofile.rest.client.inject.RegisterRestClient"))
                            == null) {
                        collectResourceMappings(index, resource, resource.name().toString(), classPath, mappings);
                    }
                } else {
                    for (ClassInfo implementor : concreteImpls) {
                        if (implementor.declaredAnnotation(PATH) == null) {
                            collectResourceMappings(
                                    index, implementor, implementor.name().toString(), classPath, mappings);
                        }
                    }
                }
            } else if (Modifier.isAbstract(resource.flags())) {
                for (ClassInfo sub : index.getAllKnownSubclasses(resource.name())) {
                    if (!sub.isInterface()
                            && !Modifier.isAbstract(sub.flags())
                            && !isBootUiClass(sub)
                            && sub.declaredAnnotation(PATH) == null) {
                        collectResourceMappings(index, sub, sub.name().toString(), classPath, mappings);
                    }
                }
            } else {
                collectResourceMappings(index, resource, resource.name().toString(), classPath, mappings);
            }
        }
        return List.copyOf(mappings);
    }

    private static void collectResourceMappings(
            IndexView index, ClassInfo resource, String handlerClass, String classPath, Set<RawMapping> mappings) {
        List<ClassInfo> hierarchy = jaxRsHierarchy(index, resource);
        String classProduces = inheritedClassMediaTypes(hierarchy, PRODUCES);
        String classConsumes = inheritedClassMediaTypes(hierarchy, CONSUMES);
        List<MethodInfo> seenMethods = new ArrayList<>();
        for (ClassInfo owner : hierarchy) {
            for (MethodInfo candidate : owner.methods()) {
                if (candidate.isSynthetic()
                        || Modifier.isStatic(candidate.flags())
                        || "<init>".equals(candidate.name())
                        || "<clinit>".equals(candidate.name())) {
                    continue;
                }
                if (seenMethods.stream().anyMatch(existing -> sameErasedMethod(existing, candidate))) {
                    continue;
                }
                seenMethods.add(candidate);
                // JAX-RS §3.6: annotations on a super-method are inherited all-or-nothing; once an overriding method
                // declares any JAX-RS method annotation, superclass/interface JAX-RS method annotations are ignored.
                MethodInfo annotatedDecl = findJaxRsAnnotatedMethod(hierarchy, candidate);
                if (annotatedDecl == null) {
                    continue;
                }
                String httpMethod = httpMethodOf(annotatedDecl);
                AnnotationInstance methodPath = annotatedDecl.annotation(PATH);
                if (httpMethod == null && methodPath == null) {
                    continue;
                }
                String pattern = joinPaths(classPath, methodPath == null ? null : annotationString(methodPath));
                if (pattern.equals(BOOTUI_PATH_PREFIX) || pattern.startsWith(BOOTUI_PATH_PREFIX + "/")) {
                    continue;
                }
                String produces = firstNonNull(mediaTypes(annotatedDecl.annotation(PRODUCES)), classProduces);
                String consumes = firstNonNull(mediaTypes(annotatedDecl.annotation(CONSUMES)), classConsumes);
                String handler = handlerClass + "#" + candidate.name();
                mappings.add(
                        new RawMapping(httpMethod == null ? "ANY" : httpMethod, pattern, handler, produces, consumes));
            }
        }
    }

    private static List<ClassInfo> jaxRsHierarchy(IndexView index, ClassInfo root) {
        List<ClassInfo> ordered = new ArrayList<>();
        Set<DotName> seen = new HashSet<>();
        ClassInfo cls = root;
        while (cls != null && seen.add(cls.name())) {
            ordered.add(cls);
            DotName superName = cls.superName();
            cls = superName != null && !DotName.OBJECT_NAME.equals(superName) ? index.getClassByName(superName) : null;
        }
        java.util.Deque<ClassInfo> ifaceQueue = new java.util.ArrayDeque<>();
        for (ClassInfo classNode : List.copyOf(ordered)) {
            for (DotName iface : classNode.interfaceNames()) {
                if (seen.add(iface)) {
                    ClassInfo ifaceInfo = index.getClassByName(iface);
                    if (ifaceInfo != null) {
                        ifaceQueue.add(ifaceInfo);
                    }
                }
            }
        }
        while (!ifaceQueue.isEmpty()) {
            ClassInfo current = ifaceQueue.poll();
            ordered.add(current);
            for (DotName superIface : current.interfaceNames()) {
                if (seen.add(superIface)) {
                    ClassInfo ifaceInfo = index.getClassByName(superIface);
                    if (ifaceInfo != null) {
                        ifaceQueue.add(ifaceInfo);
                    }
                }
            }
        }
        return ordered;
    }

    private static String inheritedClassMediaTypes(List<ClassInfo> hierarchy, DotName annotationName) {
        for (ClassInfo owner : hierarchy) {
            String value = mediaTypes(owner.declaredAnnotation(annotationName));
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static MethodInfo findJaxRsAnnotatedMethod(List<ClassInfo> hierarchy, MethodInfo target) {
        for (ClassInfo owner : hierarchy) {
            MethodInfo match = matchingMethod(owner, target);
            if (match != null && hasAnyJaxRsMethodAnnotation(match)) {
                return match;
            }
        }
        return null;
    }

    private static boolean hasAnyJaxRsMethodAnnotation(MethodInfo method) {
        return httpMethodOf(method) != null
                || method.hasAnnotation(PATH)
                || method.hasAnnotation(PRODUCES)
                || method.hasAnnotation(CONSUMES);
    }

    private static MethodInfo matchingMethod(ClassInfo owner, MethodInfo target) {
        for (MethodInfo candidate : owner.methods()) {
            if (!candidate.isSynthetic()
                    && !Modifier.isStatic(candidate.flags())
                    && sameErasedMethod(candidate, target)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean sameErasedMethod(MethodInfo a, MethodInfo b) {
        if (!a.name().equals(b.name()) || a.parametersCount() != b.parametersCount()) {
            return false;
        }
        List<Type> paramsA = a.parameterTypes();
        List<Type> paramsB = b.parameterTypes();
        for (int i = 0; i < paramsA.size(); i++) {
            Type ta = paramsA.get(i);
            Type tb = paramsB.get(i);
            if (ta.kind() == Type.Kind.TYPE_VARIABLE || tb.kind() == Type.Kind.TYPE_VARIABLE) {
                continue;
            }
            if (!ta.name().equals(tb.name())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Builds the raw declared-exception-handler list from the Jandex index: every concrete
     * {@code @Provider} {@code ExceptionMapper} implementation plus every {@code @ServerExceptionMapper}
     * method. An {@code ExceptionMapper} that carries no {@code @Provider} is never consulted at runtime, so
     * reporting it would claim a contract the application does not have. BootUI's own classes are skipped by
     * FQN.
     */
    static List<RawErrorHandler> scanErrorHandlers(IndexView index) {
        List<RawErrorHandler> handlers = new ArrayList<>();
        for (ClassInfo mapper : index.getAllKnownImplementations(EXCEPTION_MAPPER)) {
            if (mapper.isInterface() || Modifier.isAbstract(mapper.flags()) || isBootUiClass(mapper)) {
                continue;
            }
            if (mapper.declaredAnnotation(PROVIDER) == null) {
                continue; // not registered as a provider, so it never participates in exception resolution
            }
            MethodInfo toResponse = exceptionMapperMethod(index, mapper);
            List<String> exceptionTypes = exceptionMapperTypes(index, mapper, toResponse);
            if (exceptionTypes.isEmpty()) {
                continue; // an ExceptionMapper whose handled type cannot be read is not reportable
            }
            Type returnType = declaredReturnType(toResponse);
            List<String> methodProduces =
                    toResponse == null ? List.of() : mediaTypeList(toResponse.annotation(PRODUCES));
            handlers.add(new RawErrorHandler(
                    ErrorHandlerDescriptor.JAKARTA_REST_EXCEPTION_MAPPER,
                    mapper.name().toString(),
                    toResponse == null ? "toResponse" : toResponse.name(),
                    exceptionTypes,
                    ErrorHandlerDescriptor.SCOPE_GLOBAL,
                    null,
                    priorityOf(mapper.declaredAnnotation(PRIORITY)),
                    null,
                    isDynamicStatus(returnType),
                    returnType == null ? null : returnType.name().toString(),
                    bodyTypeOf(returnType),
                    methodProduces.isEmpty() ? mediaTypeList(mapper.declaredAnnotation(PRODUCES)) : methodProduces));
        }
        for (AnnotationInstance annotation : index.getAnnotations(SERVER_EXCEPTION_MAPPER)) {
            if (annotation.target() == null || annotation.target().kind() != AnnotationTarget.Kind.METHOD) {
                continue;
            }
            MethodInfo method = annotation.target().asMethod();
            ClassInfo declaringClass = method.declaringClass();
            if (isBootUiClass(declaringClass)) {
                continue;
            }
            List<String> exceptionTypes = serverExceptionMapperTypes(index, annotation, method);
            if (exceptionTypes.isEmpty()) {
                continue; // no declared exception type is readable, so there is nothing honest to report
            }
            boolean resourceLocal = isJaxRsResourceClass(declaringClass);
            Type returnType = declaredReturnType(method);
            AnnotationInstance status = method.annotation(RESPONSE_STATUS);
            List<String> produces = mediaTypeList(method.annotation(PRODUCES));
            handlers.add(new RawErrorHandler(
                    ErrorHandlerDescriptor.QUARKUS_SERVER_EXCEPTION_MAPPER,
                    declaringClass.name().toString(),
                    method.name(),
                    exceptionTypes,
                    resourceLocal ? ErrorHandlerDescriptor.SCOPE_CONTROLLER : ErrorHandlerDescriptor.SCOPE_GLOBAL,
                    resourceLocal ? declaringClass.name().toString() : null,
                    declaredPriority(annotation),
                    statusOf(status),
                    isDynamicStatus(returnType),
                    returnType.name().toString(),
                    bodyTypeOf(returnType),
                    produces.isEmpty() ? mediaTypeList(declaringClass.declaredAnnotation(PRODUCES)) : produces));
        }
        return List.copyOf(handlers);
    }

    private static boolean isJaxRsResourceClass(ClassInfo classInfo) {
        if (classInfo.declaredAnnotation(PATH) != null) {
            return true;
        }
        for (MethodInfo method : classInfo.methods()) {
            if (method.hasAnnotation(PATH) || httpMethodOf(method) != null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the declared return type of {@code method}, unwrapping the trailing
     * {@code kotlin.coroutines.Continuation<? super T>} parameter of a Kotlin {@code suspend fun}.
     */
    private static Type declaredReturnType(MethodInfo method) {
        if (method == null) {
            return null;
        }
        int count = method.parametersCount();
        if (count > 0
                && "kotlin.coroutines.Continuation"
                        .equals(method.parameterType(count - 1).name().toString())) {
            Type continuation = method.parameterType(count - 1);
            if (continuation.kind() == Type.Kind.PARAMETERIZED_TYPE) {
                List<Type> args = continuation.asParameterizedType().arguments();
                if (!args.isEmpty()) {
                    Type arg = args.get(0);
                    if (arg.kind() == Type.Kind.WILDCARD_TYPE) {
                        Type superBound = arg.asWildcardType().superBound();
                        return superBound != null
                                ? superBound
                                : arg.asWildcardType().extendsBound();
                    }
                    return arg;
                }
            }
        }
        return method.returnType();
    }

    /** {@code true} when the class belongs to BootUI's own Quarkus adapter (mirrors the mappings filter). */
    private static boolean isBootUiClass(ClassInfo classInfo) {
        String name = classInfo.name().toString();
        return name.equals(BOOTUI_PACKAGE_PREFIX) || name.startsWith(BOOTUI_PACKAGE_PREFIX + ".");
    }

    /**
     * The {@code toResponse(X)} implementation of an {@code ExceptionMapper}, skipping compiler-generated
     * bridge methods.
     *
     * <p>Bridge methods are matched on their {@code SYNTHETIC}/{@code BRIDGE} class-file flags rather than
     * on an erased parameter type: {@code ExceptionMapper<E extends Throwable>} erases {@code E} to
     * {@code java.lang.Throwable}, not to {@code java.lang.Object}, so a parameter-name check would let the
     * bridge through and report {@code Throwable} as the handled type.</p>
     */
    private static MethodInfo exceptionMapperMethod(IndexView index, ClassInfo mapper) {
        MethodInfo fallback = null;
        for (ClassInfo current = mapper; current != null; current = superClass(index, current)) {
            for (MethodInfo method : current.methods()) {
                if (!"toResponse".equals(method.name()) || method.parametersCount() != 1) {
                    continue;
                }
                if (isBridgeMethod(method)) {
                    fallback = fallback == null ? method : fallback;
                    continue;
                }
                return method;
            }
        }
        return fallback;
    }

    /** The indexed superclass, or {@code null} at {@code Object} or when the superclass is not indexed. */
    private static ClassInfo superClass(IndexView index, ClassInfo classInfo) {
        DotName superName = classInfo.superName();
        if (superName == null || DotName.OBJECT_NAME.equals(superName)) {
            return null;
        }
        return index.getClassByName(superName);
    }

    /** Whether a method is compiler-generated (synthetic or a generics bridge). */
    private static boolean isBridgeMethod(MethodInfo method) {
        return (method.flags() & (SYNTHETIC | BRIDGE)) != 0;
    }

    /**
     * The handled exception type of an {@code ExceptionMapper}, read from the {@code ExceptionMapper<X>}
     * generic signature — walking the superclass chain, because a mapper may inherit the interface — and
     * falling back to the {@code toResponse} parameter when the signature is not readable.
     */
    private static List<String> exceptionMapperTypes(IndexView index, ClassInfo mapper, MethodInfo toResponse) {
        for (ClassInfo current = mapper; current != null; current = superClass(index, current)) {
            for (Type interfaceType : current.interfaceTypes()) {
                if (!interfaceType.name().equals(EXCEPTION_MAPPER)
                        || interfaceType.kind() != Type.Kind.PARAMETERIZED_TYPE) {
                    continue;
                }
                List<Type> arguments = interfaceType.asParameterizedType().arguments();
                if (!arguments.isEmpty() && arguments.get(0).kind() == Type.Kind.CLASS) {
                    return List.of(arguments.get(0).name().toString());
                }
            }
        }
        if (toResponse != null && !isBridgeMethod(toResponse)) {
            return List.of(toResponse.parameterType(0).name().toString());
        }
        return List.of();
    }

    /**
     * The handled exception types of a {@code @ServerExceptionMapper} method: the annotation's explicit
     * {@code value()} when present, otherwise the method's {@code Throwable} parameters (Quarkus' own rule).
     */
    private static List<String> serverExceptionMapperTypes(
            IndexView index, AnnotationInstance annotation, MethodInfo method) {
        AnnotationValue declared = annotation.value();
        if (declared != null) {
            List<String> types = Arrays.stream(declared.asClassArray())
                    .map(type -> type.name().toString())
                    .distinct()
                    .toList();
            if (!types.isEmpty()) {
                return types;
            }
        }
        List<String> fromParameters = new ArrayList<>();
        for (Type parameter : method.parameterTypes()) {
            if (isThrowable(index, parameter.name())
                    && !fromParameters.contains(parameter.name().toString())) {
                fromParameters.add(parameter.name().toString());
            }
        }
        return List.copyOf(fromParameters);
    }

    /**
     * Whether a parameter type is an exception. The class hierarchy is walked in the index when it is
     * present; JDK and library exceptions are not in the application's bean archive, so the walk falls back
     * to the universally-followed {@code …Exception}/{@code …Error}/{@code Throwable} naming convention. A
     * false positive here can only ever add an over-reported declaration, never invoke anything.
     */
    private static boolean isThrowable(IndexView index, DotName typeName) {
        DotName current = typeName;
        for (int depth = 0; depth < 20 && current != null; depth++) {
            String name = current.toString();
            if (name.equals("java.lang.Throwable")) {
                return true;
            }
            ClassInfo classInfo = index.getClassByName(current);
            if (classInfo == null) {
                return name.endsWith("Exception") || name.endsWith("Error") || name.endsWith("Throwable");
            }
            current = classInfo.superName();
        }
        return false;
    }

    /** The {@code @Priority} value, or {@code null} when the declaration carries none. */
    private static Integer priorityOf(AnnotationInstance priority) {
        if (priority == null || priority.value() == null) {
            return null;
        }
        return priority.value().asInt();
    }

    /**
     * The priority declared on {@code @ServerExceptionMapper} itself, which is the only ordering signal
     * Quarkus REST consults for these methods. {@code null} when the declaration relies on the default.
     */
    private static Integer declaredPriority(AnnotationInstance serverExceptionMapper) {
        AnnotationValue priority = serverExceptionMapper.value("priority");
        return priority == null ? null : priority.asInt();
    }

    /** The statically declared status, or {@code null} when the annotation carries no readable value. */
    private static String statusOf(AnnotationInstance responseStatus) {
        if (responseStatus == null || responseStatus.value() == null) {
            return null;
        }
        return String.valueOf(responseStatus.value().asInt());
    }

    /**
     * Whether the response status is only decided at runtime, which is the case when the method hands back a
     * {@code Response} or {@code RestResponse} (possibly wrapped in an async carrier) that carries its own
     * status.
     */
    private static boolean isDynamicStatus(Type returnType) {
        Type payload = unwrapAsync(returnType);
        return payload != null
                && (payload.name().equals(JAKARTA_RESPONSE) || payload.name().equals(REST_RESPONSE));
    }

    /**
     * The declared response-body type where the signature exposes it: the {@code RestResponse<T>} argument,
     * the plain returned type, or {@code null} for {@code void} and for the opaque {@code Response}.
     */
    private static String bodyTypeOf(Type returnType) {
        Type payload = unwrapAsync(returnType);
        if (payload == null
                || payload.kind() == Type.Kind.VOID
                || payload.name().equals(JAKARTA_RESPONSE)) {
            return null;
        }
        if (payload.name().equals(REST_RESPONSE)) {
            if (payload.kind() != Type.Kind.PARAMETERIZED_TYPE) {
                return null;
            }
            List<Type> arguments = payload.asParameterizedType().arguments();
            if (arguments.isEmpty()) {
                return null;
            }
            Type arg = arguments.get(0);
            if (arg.kind() == Type.Kind.WILDCARD_TYPE
                    && arg.asWildcardType().superBound() == null
                    && !DotName.OBJECT_NAME.equals(
                            arg.asWildcardType().extendsBound().name())) {
                return arg.asWildcardType().extendsBound().name().toString();
            }
            return arg.name().toString();
        }
        return payload.name().toString();
    }

    /** Peels {@code Uni}/{@code CompletionStage}/{@code CompletableFuture} wrappers off a return type. */
    private static Type unwrapAsync(Type type) {
        Type current = type;
        for (int depth = 0; depth < 3; depth++) {
            if (current == null || current.kind() != Type.Kind.PARAMETERIZED_TYPE) {
                return current;
            }
            ParameterizedType parameterized = current.asParameterizedType();
            if (!ERROR_CONTRACT_ASYNC_WRAPPERS.contains(parameterized.name())
                    || parameterized.arguments().isEmpty()) {
                return current;
            }
            current = parameterized.arguments().get(0);
        }
        return current;
    }

    /** The declared media types of a {@code @Produces} annotation as a sorted list, empty when unset. */
    private static List<String> mediaTypeList(AnnotationInstance annotation) {
        if (annotation == null || annotation.value() == null) {
            return List.of();
        }
        return Arrays.stream(annotation.value().asStringArray())
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .distinct()
                .sorted()
                .toList();
    }

    /** The simple HTTP verb ({@code GET}, {@code POST}, …) of a JAX-RS method, or {@code null} if it has none. */
    private static String httpMethodOf(MethodInfo method) {
        for (String httpMethod : JAXRS_HTTP_METHODS) {
            if (method.hasAnnotation(DotName.createSimple(httpMethod))) {
                return httpMethod.substring(httpMethod.lastIndexOf('.') + 1);
            }
        }
        return null;
    }

    /** Combines a class- and method-level {@code @Path} into a single slash-normalized, leading-slash path. */
    private static String joinPaths(String classPath, String methodPath) {
        String combined = (classPath == null ? "" : classPath) + "/" + (methodPath == null ? "" : methodPath);
        combined = combined.replaceAll("/{2,}", "/");
        if (combined.length() > 1 && combined.endsWith("/")) {
            combined = combined.substring(0, combined.length() - 1);
        }
        if (!combined.startsWith("/")) {
            combined = "/" + combined;
        }
        return combined;
    }

    /** Sorted, comma-joined media types from a {@code @Produces}/{@code @Consumes} annotation, or null. */
    private static String mediaTypes(AnnotationInstance annotation) {
        if (annotation == null) {
            return null;
        }
        String[] values = stringArray(annotation.value());
        if (values.length == 0) {
            return null;
        }
        return Arrays.stream(values).sorted().collect(Collectors.joining(", "));
    }

    /** The {@code value} of a single-string annotation member (e.g. {@code @Path}), or "" when absent. */
    private static String annotationString(AnnotationInstance annotation) {
        AnnotationValue value = annotation.value();
        return value == null ? "" : value.asString();
    }

    /** Reads an annotation member as a string array, tolerating the single-string form. */
    private static String[] stringArray(AnnotationValue value) {
        if (value == null) {
            return new String[0];
        }
        return value.kind() == AnnotationValue.Kind.ARRAY ? value.asStringArray() : new String[] {value.asString()};
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }

    /**
     * Lights up the Dev Services panel from the build-time {@code DevServicesResultBuildItem}s. Quarkus exposes
     * Dev Services only at build time (no runtime container-listing API), so each result's name, description,
     * container id and injected config map is recorded into the runtime {@code CapturedDevServices} snapshot;
     * {@code QuarkusDevServicesProvider} masks the config values and {@code QuarkusPanelAvailability} lights the
     * panel when the snapshot exists. The build step runs only in non-production launch modes (Dev Services
     * never start in production). It records even an empty list, which clears the snapshot, so a dev-mode
     * restart without Dev Services does not keep the previous start's services; the panel then reports an
     * honest hint.
     *
     * <p>This step must only register a startup service: no {@code SyntheticBeanBuildItem}, no
     * {@code RunTimeConfigurationDefaultBuildItem}, nothing else the bean container consumes. Dev Services wait
     * for logging setup, and logging setup waits for the bean container when a CDI-backed log handler is
     * installed (OpenTelemetry logs), so feeding Dev Services results into ArC is a build-step cycle that stops
     * the application from starting.</p>
     */
    @BuildStep
    void captureDevServices(
            LaunchModeBuildItem launchMode, List<DevServicesResultBuildItem> devServices, ServiceRegistrar services) {
        if (launchMode.getLaunchMode() == LaunchMode.NORMAL) {
            return; // Dev Services never start in production: the panel stays unavailable
        }
        var captured = devServices.stream()
                .map(item -> new RawDevService(
                        item.getName(), item.getDescription(), item.getContainerId(), item.getConfig()))
                .toList();
        services.forService("bootui-dev-services")
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> CapturedDevServices.capture(captured));
    }

    private static final String CIRCUIT_BREAKER_STATES_CLASS =
            "io.github.jdubois.bootui.quarkus4.faulttolerance.SmallRyeCircuitBreakerStates";

    private static final DotName FT_CIRCUIT_BREAKER =
            DotName.createSimple("org.eclipse.microprofile.faulttolerance.CircuitBreaker");

    private static final DotName FT_RETRY = DotName.createSimple("org.eclipse.microprofile.faulttolerance.Retry");

    private static final DotName FT_TIMEOUT = DotName.createSimple("org.eclipse.microprofile.faulttolerance.Timeout");

    private static final DotName FT_BULKHEAD = DotName.createSimple("org.eclipse.microprofile.faulttolerance.Bulkhead");

    private static final DotName FT_FALLBACK = DotName.createSimple("org.eclipse.microprofile.faulttolerance.Fallback");

    private static final DotName FT_RATE_LIMIT = DotName.createSimple("io.smallrye.faulttolerance.api.RateLimit");

    private static final DotName FT_CIRCUIT_BREAKER_NAME =
            DotName.createSimple("io.smallrye.faulttolerance.api.CircuitBreakerName");

    /**
     * Captures the host application's MicroProfile / SmallRye Fault Tolerance policies at build time and
     * replays them into a synthetic {@link QuarkusFaultTolerancePolicies} bean for the Fault Tolerance panel, mirroring
     * {@link #registerScheduledTasks} exactly. SmallRye keeps no runtime registry of guarded methods — its only
     * runtime API, {@code CircuitBreakerMaintenance}, can answer for a breaker only when the developer gave it
     * a {@code @CircuitBreakerName} — so the declared policies are read from the
     * {@link BeanArchiveIndexBuildItem} Jandex index, which spans the application beans the fault-tolerance
     * interceptors enhance.
     *
     * <p>The same capability gate also decides two other things. It lights the Fault Tolerance panel up in the
     * manifest ({@link QuarkusPanelAvailability#FAULT_TOLERANCE_PRESENT_KEY}), true even with zero annotated
     * methods, and it registers {@code SmallRyeCircuitBreakerStates} — the one BootUI class that imports
     * {@code io.smallrye.faulttolerance} — or {@linkplain ExcludedTypeBuildItem excludes} it from discovery
     * otherwise, so Arc never links the fault-tolerance API in an application that does not have it (R2).</p>
     *
     * <p>When the gate is closed the synthetic bean is not produced, so
     * {@code QuarkusFaultTolerancePolicyProvider}'s {@code Instance} is unsatisfied, the panel is reported
     * unavailable, and the always-produced {@code FaultToleranceEventRecorder} simply stays empty — Live Activity
     * renders no {@code FAULT_TOLERANCE} entries. Only annotation-discovered policies are captured; programmatic
     * {@code Guard}/{@code FaultTolerance} builders are not, matching the panel's documented scope.</p>
     */
    @BuildStep
    void registerFaultToleranceBeans(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        // No quarkus-smallrye-fault-tolerance (or production): keep the io.smallrye.faulttolerance-importing
        // state port out of bean discovery so Arc never links the fault-tolerance API, and leave the panel
        // unavailable (FAULT_TOLERANCE_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                faultTolerancePresent(console, capabilities),
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.FAULT_TOLERANCE_PRESENT_KEY,
                CIRCUIT_BREAKER_STATES_CLASS);
    }

    /**
     * Second half of the Fault Tolerance build-time wiring: the Jandex scan and the synthetic policy bean.
     *
     * <p>This is deliberately a separate build step from {@link #registerFaultToleranceBeans}. Arc's own
     * {@code BeanArchiveProcessor} consumes {@link AdditionalBeanBuildItem} to produce the
     * {@link BeanArchiveIndexBuildItem}, so a single step that both reads the index and registers an
     * additional bean would form a build-chain cycle and fail augmentation.</p>
     */
    @BuildStep
    void registerFaultTolerancePolicies(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans) {
        if (!faultTolerancePresent(console, capabilities)) {
            return;
        }
        List<RawFaultTolerancePolicy> policies = scanFaultTolerancePolicies(beanArchiveIndex.getIndex());
        services.forService(QuarkusFaultTolerancePolicies.class)
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> new QuarkusFaultTolerancePolicies(policies));
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusFaultTolerancePolicies.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusFaultTolerancePolicies.class)
                .unremovable()
                .done());
    }

    /** Both Fault Tolerance build steps gate on exactly the same decision, so they cannot drift apart. */
    private static boolean faultTolerancePresent(BootUiConsoleBuildItem console, Capabilities capabilities) {
        return console.included() && capabilities.isPresent(Capability.SMALLRYE_FAULT_TOLERANCE);
    }

    /**
     * Reads every MicroProfile / SmallRye Fault Tolerance annotation from {@code index} into a
     * {@link RawFaultTolerancePolicy} list. Both method- and class-level annotations are captured (a class-level
     * annotation guards every business method of the bean, which is exactly how SmallRye applies it), and each
     * annotation contributes its own policy row so a method guarded by {@code @Retry} <em>and</em>
     * {@code @CircuitBreaker} shows both protections rather than one merged approximation.
     *
     * <p>Members absent from the Jandex instance fall back to the specification's documented defaults and are
     * reported with {@code DEFAULT} provenance; members written in the annotation are reported as
     * {@code CONFIGURED}. Values overridden through MicroProfile Fault Tolerance configuration keys are
     * resolved later, at request time, by {@code QuarkusFaultTolerancePolicyProvider}.</p>
     */
    static List<RawFaultTolerancePolicy> scanFaultTolerancePolicies(IndexView index) {
        List<RawFaultTolerancePolicy> policies = new ArrayList<>();
        collectFaultTolerancePolicies(index, FT_CIRCUIT_BREAKER, "CIRCUIT_BREAKER", policies);
        collectFaultTolerancePolicies(index, FT_RETRY, "RETRY", policies);
        collectFaultTolerancePolicies(index, FT_RATE_LIMIT, "RATE_LIMITER", policies);
        collectFaultTolerancePolicies(index, FT_BULKHEAD, "BULKHEAD", policies);
        collectFaultTolerancePolicies(index, FT_TIMEOUT, "TIME_LIMITER", policies);
        collectFaultTolerancePolicies(index, FT_FALLBACK, "FALLBACK", policies);
        return List.copyOf(policies);
    }

    private static void collectFaultTolerancePolicies(
            IndexView index, DotName annotationName, String type, List<RawFaultTolerancePolicy> policies) {
        for (AnnotationInstance annotation : index.getAnnotations(annotationName)) {
            AnnotationTarget target = annotation.target();
            if (target == null) {
                continue;
            }
            if (target.kind() == AnnotationTarget.Kind.METHOD) {
                MethodInfo method = target.asMethod();
                policies.add(toRawFaultTolerancePolicy(
                        annotation,
                        type,
                        method.declaringClass(),
                        method.name(),
                        circuitBreakerNameOf(method.annotation(FT_CIRCUIT_BREAKER_NAME))));
            } else if (target.kind() == AnnotationTarget.Kind.CLASS) {
                ClassInfo declaringClass = target.asClass();
                policies.add(toRawFaultTolerancePolicy(
                        annotation,
                        type,
                        declaringClass,
                        "",
                        circuitBreakerNameOf(declaringClass.declaredAnnotation(FT_CIRCUIT_BREAKER_NAME))));
            }
        }
    }

    /** The {@code @CircuitBreakerName} value, or {@code ""} when the breaker is anonymous. */
    private static String circuitBreakerNameOf(AnnotationInstance circuitBreakerName) {
        if (circuitBreakerName == null || circuitBreakerName.value() == null) {
            return "";
        }
        return circuitBreakerName.value().asString();
    }

    /**
     * Maps one scanned annotation onto the raw policy record.
     *
     * <p>A circuit breaker carrying {@code @CircuitBreakerName} is named by that name rather than by the
     * method it guards: the name is what SmallRye's {@code CircuitBreakerMaintenance} is keyed by, what the
     * developer wrote, and what state-transition events report — so naming the policy anything else would
     * split one breaker across two identities in the panel. The guarded method stays visible as
     * {@code target}.</p>
     */
    private static RawFaultTolerancePolicy toRawFaultTolerancePolicy(
            AnnotationInstance annotation,
            String type,
            ClassInfo declaringClass,
            String methodName,
            String circuitBreakerName) {
        String simpleAnnotation = annotation.name().withoutPackagePrefix();
        String className = declaringClass.name().toString();
        String simpleClass = declaringClass.simpleName();
        String label = methodName.isEmpty() ? simpleClass : simpleClass + "#" + methodName;
        String name = "CIRCUIT_BREAKER".equals(type) && !circuitBreakerName.isEmpty() ? circuitBreakerName : label;
        return new RawFaultTolerancePolicy(
                name,
                type,
                simpleAnnotation,
                className,
                methodName,
                circuitBreakerName,
                faultToleranceSettings(annotation, simpleAnnotation));
    }

    /**
     * The annotation members the panel reports, in a fixed per-annotation order. Class-array members
     * ({@code failOn}, {@code retryOn}, …) are deliberately omitted: they are exception-type filters rather
     * than the thresholds and budgets the panel explains, and rendering them adds unbounded identifiers.
     */
    private static List<RawFaultToleranceSetting> faultToleranceSettings(
            AnnotationInstance annotation, String simpleName) {
        List<RawFaultToleranceSetting> settings = new ArrayList<>();
        switch (simpleName) {
            case "CircuitBreaker" -> {
                addFaultToleranceSetting(settings, annotation, "requestVolumeThreshold", "20");
                addFaultToleranceSetting(settings, annotation, "failureRatio", "0.5");
                addFaultToleranceSetting(settings, annotation, "successThreshold", "1");
                addFaultToleranceSetting(settings, annotation, "delay", "5000");
                addFaultToleranceSetting(settings, annotation, "delayUnit", "MILLIS");
            }
            case "Retry" -> {
                addFaultToleranceSetting(settings, annotation, "maxRetries", "3");
                addFaultToleranceSetting(settings, annotation, "delay", "0");
                addFaultToleranceSetting(settings, annotation, "delayUnit", "MILLIS");
                addFaultToleranceSetting(settings, annotation, "maxDuration", "180000");
                addFaultToleranceSetting(settings, annotation, "durationUnit", "MILLIS");
                addFaultToleranceSetting(settings, annotation, "jitter", "200");
                addFaultToleranceSetting(settings, annotation, "jitterDelayUnit", "MILLIS");
            }
            case "RateLimit" -> {
                addFaultToleranceSetting(settings, annotation, "value", "100");
                addFaultToleranceSetting(settings, annotation, "window", "1");
                addFaultToleranceSetting(settings, annotation, "windowUnit", "SECONDS");
                addFaultToleranceSetting(settings, annotation, "minSpacing", "0");
                addFaultToleranceSetting(settings, annotation, "minSpacingUnit", "SECONDS");
                addFaultToleranceSetting(settings, annotation, "type", "FIXED");
            }
            case "Bulkhead" -> {
                addFaultToleranceSetting(settings, annotation, "value", "10");
                addFaultToleranceSetting(settings, annotation, "waitingTaskQueue", "10");
            }
            case "Timeout" -> {
                addFaultToleranceSetting(settings, annotation, "value", "1000");
                addFaultToleranceSetting(settings, annotation, "unit", "MILLIS");
            }
            case "Fallback" -> addFaultToleranceSetting(settings, annotation, "fallbackMethod", "");
            default -> {
                // An annotation BootUI does not model contributes no settings rather than a guessed shape.
            }
        }
        return settings;
    }

    /**
     * Adds one member row: the value written in the annotation ({@code CONFIGURED}) or the specification
     * default ({@code DEFAULT}). A defaulted member with an empty default (an unset {@code fallbackMethod})
     * is omitted entirely rather than rendered as a blank row.
     */
    private static void addFaultToleranceSetting(
            List<RawFaultToleranceSetting> settings,
            AnnotationInstance annotation,
            String member,
            String specificationDefault) {
        AnnotationValue value = annotation.value(member);
        if (value == null) {
            if (!specificationDefault.isEmpty()) {
                settings.add(new RawFaultToleranceSetting(member, specificationDefault, "DEFAULT"));
            }
            return;
        }
        String rendered = renderAnnotationValue(value);
        if (!rendered.isEmpty()) {
            settings.add(new RawFaultToleranceSetting(member, rendered, "CONFIGURED"));
        }
    }

    /**
     * Renders a Jandex annotation value the way a developer wrote it. {@code AnnotationValue#toString()} is
     * deliberately not used: it renders {@code member = value} and quotes strings, so a threshold would reach
     * the panel as {@code requestVolumeThreshold = 4} and a fallback as {@code "recover"}. Typed accessors are
     * used per kind instead, and an unmodelled kind falls back to an empty string so the row is omitted rather
     * than showing Jandex internals.
     */
    private static String renderAnnotationValue(AnnotationValue value) {
        return switch (value.kind()) {
            case ENUM -> value.asEnum();
            case STRING -> value.asString();
            case BOOLEAN -> Boolean.toString(value.asBoolean());
            case BYTE -> Byte.toString(value.asByte());
            case SHORT -> Short.toString(value.asShort());
            case INTEGER -> Integer.toString(value.asInt());
            case LONG -> Long.toString(value.asLong());
            case FLOAT -> Float.toString(value.asFloat());
            case DOUBLE -> Double.toString(value.asDouble());
            case CHARACTER -> Character.toString(value.asChar());
            default -> "";
        };
    }

    private static final DotName SCHEDULED_ANNOTATION = DotName.createSimple("io.quarkus.scheduler.Scheduled");

    private static final DotName SCHEDULES_ANNOTATION =
            DotName.createSimple("io.quarkus.scheduler.Scheduled$Schedules");

    /**
     * Reads every {@code @Scheduled} method from {@code index} into a verbatim {@link RawScheduledTask} list.
     * Both a directly-declared {@code @Scheduled} and the {@code @Schedules} repeatable container (whose nested
     * instances are unwrapped manually — {@code getAnnotationsWithRepeatable} is avoided because the container
     * type is not necessarily indexed) are handled; the nested instances inherit the container's method target.
     * Annotation members absent from the Jandex instance fall back to the annotation defaults ({@code ""} for
     * the strings, {@code 0} for {@code delay}, {@code MINUTES} for {@code delayUnit}).
     */
    /**
     * Captures the host application's {@code @WebSocket} endpoints at build time and exposes them to the
     * runtime as a synthetic {@link QuarkusWebSockets} bean, registers the
     * two {@code io.quarkus.websockets.next}-importing runtime beans, and publishes
     * {@code bootui.internal.websockets-present=true} so the WebSockets panel lights up in the manifest.
     *
     * <p>Build-time capture is used for the same reason as Mappings and Scheduled Tasks: WebSockets Next has
     * no runtime API that enumerates declared endpoints with their callbacks, and reading the Jandex index
     * avoids a build-step cycle with {@link SyntheticBeanBuildItem}. The index is read by
     * {@link DotName} only, so the deployment classloader never loads a WebSockets Next class while
     * augmenting an application that does not have the extension (R2).</p>
     *
     * <p>{@link QuarkusWebSocketSessionProvider} and {@link QuarkusWebSocketConnectionCapture} are
     * {@code @ApplicationScoped} beans in the Jandex-indexed extension runtime jar, so Arc would discover
     * them unconditionally; they are therefore actively {@linkplain ExcludedTypeBuildItem excluded} when the
     * extension is absent, exactly like the Kafka and RabbitMQ capture beans. The present-key is emitted only
     * when an endpoint was actually found, so an application that adds the extension without declaring an
     * endpoint gets an honestly unavailable panel rather than an empty one that looks broken.</p>
     *
     * <p>Capture here is connection lifecycle only. WebSockets Next exposes no message-interception SPI, so
     * the report states {@code frameCaptureSupported=false} with a reason; no message payload is read on any
     * stack.</p>
     */
    @BuildStep
    void registerWebSocketBeans(
            BootUiConsoleBuildItem console,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        registerCapabilityGatedBeans(
                webSocketsPresent(console),
                additionalBeans,
                excludedTypes,
                WEBSOCKET_SESSION_PROVIDER_CLASS,
                WEBSOCKET_CONNECTION_CAPTURE_CLASS);
    }

    /**
     * Companion of {@link #registerWebSocketBeans} that reads the endpoint topology. It is a separate build
     * step because {@link BeanArchiveIndexBuildItem} is produced <em>after</em> the bean archive is assembled
     * from {@link AdditionalBeanBuildItem}s: producing both from one step is a build-chain cycle.
     */
    @BuildStep
    void registerWebSocketEndpoints(
            BootUiConsoleBuildItem console,
            BeanArchiveIndexBuildItem beanArchiveIndex,
            ServiceRegistrar services,
            BuildProducer<SyntheticBeanBuildItem> syntheticBeans,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        if (!webSocketsPresent(console)) {
            return; // no quarkus-websockets-next (or production): the panel stays unavailable
        }
        List<RawWebSocketEndpoint> endpoints = scanWebSocketEndpoints(beanArchiveIndex.getIndex());
        services.forService(QuarkusWebSockets.class)
                .atPhase(Phase.STATIC_INIT)
                .onStart(context -> new QuarkusWebSockets(endpoints));
        syntheticBeans.produce(SyntheticBeanBuildItem.configure(QuarkusWebSockets.class)
                .scope(Singleton.class)
                .serviceValue(QuarkusWebSockets.class)
                .unremovable()
                .done());
        if (!endpoints.isEmpty()) {
            runtimeDefaults.produce(
                    new RunTimeConfigurationDefaultBuildItem(QuarkusPanelAvailability.WEBSOCKETS_PRESENT_KEY, "true"));
        }
    }

    /**
     * Binds {@code QuarkusWebSocketMessageInterceptor} to every {@code @OnTextMessage} and {@code @OnBinaryMessage}
     * method of an {@code @WebSocket} endpoint, so each message is an execution ({@code docs/PLAN-v2.md} §5.18, M4-10).
     * Gated like the rest of the WebSockets panel: WebSockets Next present, outside normal (production) mode. The
     * binding is added at build time, so the application's sources are untouched.
     */
    @BuildStep
    void bindWebSocketMessageInterceptor(
            BootUiConsoleBuildItem console,
            BuildProducer<AnnotationsTransformerBuildItem> transformers,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean present = webSocketsPresent(console);
        registerCapabilityGatedBeans(present, additionalBeans, excludedTypes, WEBSOCKET_MESSAGE_INTERCEPTOR_CLASS);
        if (!present) {
            return;
        }
        transformers.produce(new AnnotationsTransformerBuildItem(AnnotationTransformation.forMethods()
                .when(context -> {
                    MethodInfo method = context.declaration().asMethod();
                    return method.declaringClass().hasDeclaredAnnotation(WEBSOCKET_ANNOTATION)
                            && WEBSOCKET_MESSAGE_ANNOTATIONS.stream().anyMatch(method::hasDeclaredAnnotation);
                })
                .transform(context -> context.add(AnnotationInstance.builder(WEBSOCKET_MESSAGE_BINDING)
                        .buildWithTarget(context.declaration())))));
    }

    /**
     * Makes Hibernate create BootUI's session listener for every session of the default persistence unit, the {@code
     * orm} journal source ({@code docs/PLAN-v2.md} §5.18, M4-9), through Hibernate's {@code hibernate.session.events.auto}
     * property passed as a runtime configuration default, for the default unit and each named unit the build configuration
     * declares, so an application's own value wins. Gated on the Hibernate ORM
     * capability, outside normal (production) mode; the listener class is named, never loaded, here.
     */
    @BuildStep
    void registerOrmSessionListener(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults,
            BuildProducer<ReflectiveClassBuildItem> reflection) {
        if (!console.included() || !capabilities.isPresent(Capability.HIBERNATE_ORM)) {
            return;
        }
        if (console.nativeIncluded()) {
            reflection.produce(ReflectiveClassBuildItem.builder(ORM_SESSION_LISTENER_CLASS)
                    .constructors()
                    .reason("Hibernate constructs the configured session event listener reflectively")
                    .build());
        }
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                "quarkus.hibernate-orm.unsupported-properties.\"hibernate.session.events.auto\"",
                ORM_SESSION_LISTENER_CLASS));
        for (String unit : namedPersistenceUnits(
                org.eclipse.microprofile.config.ConfigProvider.getConfig().getPropertyNames())) {
            runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                    "quarkus.hibernate-orm.\"" + unit + "\".unsupported-properties.\"hibernate.session.events.auto\"",
                    ORM_SESSION_LISTENER_CLASS));
        }
    }

    /**
     * The named persistence units the build configuration declares, from their {@code datasource} or {@code packages}
     * property, such as {@code quarkus.hibernate-orm."users".datasource}; the default unit's own keys have no name segment.
     */
    static java.util.Set<String> namedPersistenceUnits(Iterable<String> propertyNames) {
        java.util.regex.Pattern named = java.util.regex.Pattern.compile(
                "^quarkus\\.hibernate-orm\\.(?:\"([^\"]+)\"|([^.\"]+))\\.(?:datasource|packages)$");
        java.util.Set<String> units = new TreeSet<>();
        for (String name : propertyNames) {
            java.util.regex.Matcher matcher = named.matcher(name);
            if (matcher.matches()) {
                String unit = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
                if (!"<default>".equals(unit)) {
                    units.add(unit);
                }
            }
        }
        return units;
    }

    private static boolean webSocketsPresent(BootUiConsoleBuildItem console) {
        return console.included() && QuarkusClassLoader.isClassPresentAtRuntime(WEBSOCKET_CONNECTION_CLASS);
    }

    /**
     * Reads every {@code @WebSocket} class from the index and renders it, plus its callback methods, into the
     * recordable carriers. Only annotation-declared endpoints are captured, matching the panel's documented
     * scope; nothing about the messages those callbacks handle is read.
     */
    private static List<RawWebSocketEndpoint> scanWebSocketEndpoints(IndexView index) {
        List<RawWebSocketEndpoint> endpoints = new ArrayList<>();
        for (AnnotationInstance annotation : index.getAnnotations(WEBSOCKET_ANNOTATION)) {
            if (annotation.target() == null || annotation.target().kind() != AnnotationTarget.Kind.CLASS) {
                continue;
            }
            ClassInfo endpointClass = annotation.target().asClass();
            String handlerClass = endpointClass.name().toString();
            AnnotationValue endpointId = annotation.value("endpointId");
            AnnotationValue path = annotation.value("path");
            endpoints.add(new RawWebSocketEndpoint(
                    endpointId == null || endpointId.asString().isBlank() ? handlerClass : endpointId.asString(),
                    path == null ? null : path.asString(),
                    handlerClass,
                    enumMemberOrNull(annotation, "inboundProcessingMode"),
                    scanWebSocketCallbacks(endpointClass)));
        }
        endpoints.sort(Comparator.comparing(
                endpoint -> endpoint.path() == null ? "" : endpoint.path(), Comparator.naturalOrder()));
        return List.copyOf(endpoints);
    }

    private static List<RawWebSocketCallback> scanWebSocketCallbacks(ClassInfo endpointClass) {
        List<RawWebSocketCallback> callbacks = new ArrayList<>();
        for (DotName callbackAnnotation : WEBSOCKET_CALLBACK_ANNOTATIONS) {
            for (MethodInfo method : endpointClass.methods()) {
                if (!method.hasAnnotation(callbackAnnotation)) {
                    continue;
                }
                callbacks.add(new RawWebSocketCallback(
                        callbackType(callbackAnnotation),
                        endpointClass.name().toString(),
                        method.name(),
                        method.parametersCount() == 0
                                ? null
                                : method.parameterType(0).name().toString()));
            }
        }
        return callbacks;
    }

    /** Renders {@code io.quarkus.websockets.next.OnTextMessage} as {@code ON_TEXT_MESSAGE}. */
    private static String callbackType(DotName annotation) {
        // DotName.local() only strips the package for componentized names, and Jandex hands these back simple.
        String name = annotation.toString();
        String simpleName = name.substring(name.lastIndexOf('.') + 1);
        StringBuilder rendered = new StringBuilder();
        for (int index = 0; index < simpleName.length(); index++) {
            char character = simpleName.charAt(index);
            if (index > 0 && Character.isUpperCase(character)) {
                rendered.append('_');
            }
            rendered.append(Character.toUpperCase(character));
        }
        return rendered.toString();
    }

    private static String enumMemberOrNull(AnnotationInstance annotation, String name) {
        AnnotationValue value = annotation.value(name);
        return value == null ? null : value.asEnum();
    }

    private static List<RawScheduledTask> scanScheduledTasks(IndexView index) {
        List<RawScheduledTask> tasks = new ArrayList<>();
        for (AnnotationInstance annotation : index.getAnnotations(SCHEDULED_ANNOTATION)) {
            if (annotation.target() != null && annotation.target().kind() == AnnotationTarget.Kind.METHOD) {
                tasks.add(toRawScheduledTask(annotation.target().asMethod(), annotation));
            }
        }
        for (AnnotationInstance container : index.getAnnotations(SCHEDULES_ANNOTATION)) {
            if (container.target() == null || container.target().kind() != AnnotationTarget.Kind.METHOD) {
                continue;
            }
            MethodInfo method = container.target().asMethod();
            AnnotationValue nested = container.value();
            if (nested != null) {
                for (AnnotationInstance scheduled : nested.asNestedArray()) {
                    tasks.add(toRawScheduledTask(method, scheduled));
                }
            }
        }
        return List.copyOf(tasks);
    }

    private static RawScheduledTask toRawScheduledTask(MethodInfo method, AnnotationInstance annotation) {
        String methodDescription = method.declaringClass().name().toString() + "#" + method.name();
        return new RawScheduledTask(
                methodDescription,
                stringMember(annotation, "cron"),
                stringMember(annotation, "every"),
                stringMember(annotation, "delayed"),
                longMember(annotation, "delay"),
                enumMember(annotation, "delayUnit", "MINUTES"));
    }

    private static String stringMember(AnnotationInstance annotation, String name) {
        AnnotationValue value = annotation.value(name);
        return value == null ? "" : value.asString();
    }

    private static long longMember(AnnotationInstance annotation, String name) {
        AnnotationValue value = annotation.value(name);
        return value == null ? 0L : value.asLong();
    }

    private static String enumMember(AnnotationInstance annotation, String name, String defaultValue) {
        AnnotationValue value = annotation.value(name);
        return value == null ? defaultValue : value.asEnum();
    }

    /**
     * Capability-gated registration of the Cache panel's cache-API-importing producer (R2), mirroring
     * {@link #registerHibernateAdvisor} exactly.
     *
     * <p>{@code BootUiCacheProducer} has a {@code @Produces CacheProvider} method whose parameter type is
     * {@code io.quarkus.cache.CacheManager}, and the extension runtime jar is Jandex-indexed (so Arc discovers
     * the always-on beans). Arc treats a producer method as bean-defining, so the indexed producer would be
     * discovered <em>unconditionally</em> — and Arc would fail to resolve its {@code CacheManager} parameter
     * type in an application without {@code quarkus-cache}, linking the {@code io.quarkus.cache} API that must
     * stay absent (R2). A missing CDI scope on the class is therefore <em>not</em> enough; the producer must be
     * actively {@linkplain ExcludedTypeBuildItem excluded} from discovery when the {@code CACHE} capability is
     * absent. When it is present, the producer is registered (and pinned unremovable, since the engine
     * {@code CacheService} that consumes its {@code CacheProvider} is itself injected into the RESTEasy-mediated
     * {@code CacheResource}, which Arc's usage analysis cannot see). The always-produced {@code CacheService}
     * (see {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer}) then receives a {@code null} provider
     * when absent and renders the panel unavailable, so it never fails — it is simply reported unavailable in
     * the manifest until {@code quarkus-cache} is added.</p>
     */
    @BuildStep
    void registerCacheAdvisor(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.CACHE);
        // No quarkus-cache (or production): keep the io.quarkus.cache-importing producer out of bean
        // discovery so Arc never tries to resolve its CacheManager parameter. The cache service still wires
        // via the always-produced CacheService and renders the panel unavailable; the panel is reported
        // unavailable in the manifest (CACHE_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.CACHE_PRESENT_KEY,
                CACHE_PRODUCER_CLASS);
    }

    /**
     * Wires Kafka capture and enables the panel only when the SmallRye Kafka connector is on the application's
     * runtime classpath. {@code quarkus-kafka-client} also provides {@code Capability.KAFKA} but has neither
     * the interceptor SPI nor Kafka connector metadata. Without the connector, exclude both indexed beans
     * from Arc discovery so startup does not link the optional messaging types.
     */
    @BuildStep
    void registerKafkaCapture(
            BootUiConsoleBuildItem console,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && QuarkusClassLoader.isClassPresentAtRuntime(KAFKA_CONNECTOR_CLASS);
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.KAFKA_PRESENT_KEY,
                KAFKA_PRODUCER_CAPTURE_CLASS,
                KAFKA_CONSUMER_CAPTURE_CLASS);
    }

    /**
     * Class-presence-gated registration of the Live Activity RabbitMQ capture interceptors (R2). Like
     * {@link #registerKafkaCapture}, it uses a connector-specific runtime class:
     * {@link #INCOMING_RABBITMQ_METADATA_CLASS}. The always-produced
     * {@link io.github.jdubois.bootui.engine.rabbit.RabbitActivityRecorder} (see
     * {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer}) simply stays empty when no capture
     * interceptor is wired, so both the RabbitMQ panel and {@code LiveActivityResource} render no messages
     * / {@code MESSAGING} entries until {@code quarkus-messaging-rabbitmq} is added.
     */
    @BuildStep
    void registerRabbitCapture(
            BootUiConsoleBuildItem console,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present =
                console.included() && QuarkusClassLoader.isClassPresentAtRuntime(INCOMING_RABBITMQ_METADATA_CLASS);
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.RABBIT_PRESENT_KEY,
                RABBIT_PRODUCER_CAPTURE_CLASS,
                RABBIT_CONSUMER_CAPTURE_CLASS);
    }

    /**
     * Capability-gated registration of the Security Logs capture observer (R2). {@code QuarkusSecurityEventCapture}
     * observes {@code io.quarkus.security.spi.runtime.SecurityEvent}, so it must be excluded from bean discovery
     * when no security extension is present; the {@code SecurityEventBuffer} and {@code SecurityLogsResource} are
     * neutral (no security imports), so they wire unconditionally in dev/test and the resource simply reports the
     * panel unavailable. When {@code SECURITY} is present in dev/test, the observer is registered and
     * {@code SECURITY_LOGS_PRESENT_KEY} is set; the panel lights up only when {@code quarkus.security.events.enabled}
     * is also true (decided by {@link QuarkusPanelAvailability}). Mirrors {@link #registerCacheAdvisor}.
     */
    @BuildStep
    void registerSecurityLogs(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.SECURITY);
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.SECURITY_LOGS_PRESENT_KEY,
                SECURITY_CAPTURE_CLASS);
    }

    /**
     * Capability-gated registration of the Live Activity scheduled-task-run capture observer (R2).
     * {@code QuarkusScheduledTaskRunRecorder} observes {@code io.quarkus.scheduler.SuccessfulExecution}/
     * {@code FailedExecution}, so it must be excluded from bean discovery when no scheduler extension is
     * present; the always-produced engine {@code ScheduledTaskRunStore} (see
     * {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer}) is neutral (no scheduler imports), so
     * it wires unconditionally and the Live Activity panel simply renders no {@code SCHEDULED}
     * entries when the observer is absent. Mirrors {@link #registerSecurityLogs} exactly; unlike
     * {@link #registerScheduledTasks} (the static-definitions capture, which needs no exclusion at all
     * since it imports no {@code io.quarkus.scheduler.*} type), this observer is the first runtime
     * importer of that API in the module.
     */
    @BuildStep
    void registerScheduledTaskRunCapture(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean present = console.included() && capabilities.isPresent(Capability.SCHEDULER);
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                SCHEDULED_TASK_RUN_RECORDER_CLASS,
                SCHEDULED_EXECUTION_INTERCEPTOR_CLASS);
    }

    /**
     * Records the application's CDI events in the runtime journal's {@code app-event} source ({@code docs/PLAN-v2.md}
     * §5.18, M4-8): binds {@code QuarkusObserverInterceptor} at build time to every {@code @Observes} and {@code
     * @ObservesAsync} method of the application's own classes, so its sources are untouched and framework observers are
     * never bound. Outside normal (production) mode only, like every other capture.
     */
    @BuildStep
    void bindObserverInterceptor(
            BootUiConsoleBuildItem console,
            ApplicationIndexBuildItem applicationIndex,
            BuildProducer<AnnotationsTransformerBuildItem> transformers,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes) {
        boolean present = console.included();
        registerCapabilityGatedBeans(present, additionalBeans, excludedTypes, OBSERVER_INTERCEPTOR_CLASS);
        if (!present) {
            return;
        }
        java.util.Set<DotName> applicationClasses = new java.util.HashSet<>();
        applicationIndex.getIndex().getKnownClasses().forEach(type -> applicationClasses.add(type.name()));
        transformers.produce(new AnnotationsTransformerBuildItem(AnnotationTransformation.forMethods()
                .when(context -> {
                    org.jboss.jandex.MethodInfo method = context.declaration().asMethod();
                    return applicationClasses.contains(method.declaringClass().name())
                            && (method.hasAnnotation(OBSERVES) || method.hasAnnotation(OBSERVES_ASYNC));
                })
                .transform(context -> context.add(
                        AnnotationInstance.builder(OBSERVED_EVENT_BINDING).buildWithTarget(context.declaration())))));
    }

    /**
     * Binds {@code QuarkusScheduledExecutionInterceptor} to every {@code @Scheduled} method, so each run gets its own
     * BootUI execution context ({@code docs/PLAN-v2.md} §5.1). Gated exactly like the run recorder it hands the id to:
     * the scheduler capability outside normal (production) mode. The binding is added at build time, so the
     * application's sources are untouched.
     */
    @BuildStep
    void bindScheduledExecutionInterceptor(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AnnotationsTransformerBuildItem> transformers) {
        if (!console.included() || !capabilities.isPresent(Capability.SCHEDULER)) {
            return;
        }
        transformers.produce(new AnnotationsTransformerBuildItem(AnnotationTransformation.forMethods()
                .whenAnyMatch(SCHEDULED_ANNOTATIONS)
                .transform(context -> context.add(AnnotationInstance.builder(SCHEDULED_EXECUTION_BINDING)
                        .buildWithTarget(context.declaration())))));
    }

    /**
     * Class-presence-gated registration of the Email Viewer capture observer (R2), the mailer analogue of
     * {@link #registerSecurityLogs}. {@code QuarkusEmailCapture} observes {@code io.quarkus.mailer.SentMail}, so
     * it must be excluded from bean discovery when {@code quarkus-mailer} is absent; the {@code EmailResource} and
     * the engine {@code EmailCaptureService} are neutral (no mailer imports) and wire unconditionally in dev/test,
     * so the resource simply reports the panel unavailable.
     *
     * <p>Unlike Cache/Flyway/Liquibase there is no {@code MAILER} {@link Capability}, so this gates on the runtime
     * presence of {@link #REACTIVE_MAILER_CLASS} via {@link QuarkusClassLoader#isClassPresentAtRuntime(String)}
     * instead. When present in dev/test the observer is registered (pinned unremovable, since it is only referenced
     * through the CDI event bus that Arc's usage analysis cannot see) and {@code EMAIL_PRESENT_KEY} is set so the
     * panel lights up; otherwise the observer is excluded and the key defaults to {@code false}.</p>
     */
    @BuildStep
    void registerEmail(
            BootUiConsoleBuildItem console,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && QuarkusClassLoader.isClassPresentAtRuntime(REACTIVE_MAILER_CLASS);
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.EMAIL_PRESENT_KEY,
                EMAIL_CAPTURE_CLASS);
    }

    /**
     * Conditionally registers the MicroProfile {@code RestClientListener} SPI implementation that hooks
     * BootUI's {@code QuarkusRestClientTraceFilter} into every {@code @RegisterRestClient} proxy, and emits
     * the {@code REST_CLIENT_TRACE_PRESENT_KEY} runtime default so the panel lights up in the manifest.
     *
     * <p>The listener imports the optional MicroProfile REST Client API, so this build step both omits its
     * service-provider entry and excludes it from Arc discovery when the capability is absent (R2). The
     * framework-neutral recorder and BootUI resource remain wired so an absent extension produces a clear
     * unavailable report rather than a linkage failure.</p>
     */
    @BuildStep
    void registerRestClientTrace(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<GeneratedResourceBuildItem> generatedResources,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.REST_CLIENT_REACTIVE);
        runtimeDefaults.produce(new RunTimeConfigurationDefaultBuildItem(
                QuarkusPanelAvailability.REST_CLIENT_TRACE_PRESENT_KEY, String.valueOf(present)));
        if (!present) {
            excludedTypes.produce(new ExcludedTypeBuildItem(REST_CLIENT_TRACE_LISTENER_CLASS));
            return;
        }
        byte[] descriptor = (REST_CLIENT_TRACE_LISTENER_CLASS + "\n").getBytes(StandardCharsets.UTF_8);
        String path = "META-INF/services/" + REST_CLIENT_LISTENER_SERVICE;
        // Quarkus 3.33 lacks the service-provider build item; newer releases require this explicit resource factory.
        try {
            generatedResources.produce((GeneratedResourceBuildItem) GeneratedResourceBuildItem.class
                    .getMethod("allowingMetaInfServices", String.class, byte[].class)
                    .invoke(null, path, descriptor));
        } catch (NoSuchMethodException e) {
            generatedResources.produce(new GeneratedResourceBuildItem(path, descriptor));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot register REST client trace listener", e);
        }
    }

    /**
     * Capability-gated registration of the Flyway panel's Flyway-API-importing producer (R2), mirroring
     * {@link #registerCacheAdvisor} exactly.
     *
     * <p>{@code BootUiFlywayProducer} has a {@code @Produces FlywayProvider} method whose body constructs
     * {@code QuarkusFlywayProvider}, which imports {@code org.flywaydb.*} and {@code io.quarkus.flyway.*}
     * types, and the extension runtime jar is Jandex-indexed (so Arc discovers the always-on beans). Arc
     * treats a producer method as bean-defining, so the indexed producer would be discovered
     * <em>unconditionally</em> — and loading it in an application without {@code quarkus-flyway} would link the
     * Flyway API that must stay absent (R2). A missing CDI scope on the class is therefore <em>not</em> enough;
     * the producer must be actively {@linkplain ExcludedTypeBuildItem excluded} from discovery when the
     * {@code FLYWAY} capability is absent. When it is present, the producer is registered (and pinned
     * unremovable, since the engine {@code FlywayService} that consumes its {@code FlywayProvider} is itself
     * injected into the RESTEasy-mediated {@code FlywayResource}, which Arc's usage analysis cannot see). The
     * always-produced {@code FlywayService} (see {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer})
     * then receives a {@code null} provider when absent and renders the panel unavailable, so it never fails —
     * it is simply reported unavailable in the manifest until {@code quarkus-flyway} is added.</p>
     */
    @BuildStep
    void registerFlyway(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.FLYWAY);
        // No quarkus-flyway (or production): keep the Flyway-importing producer out of bean discovery so Arc
        // never loads QuarkusFlywayProvider and links the Flyway API. The Flyway service still wires via the
        // always-produced FlywayService and renders the panel unavailable; the panel is reported unavailable
        // in the manifest (FLYWAY_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.FLYWAY_PRESENT_KEY,
                FLYWAY_PRODUCER_CLASS);
    }

    /**
     * Capability-gated registration of the Liquibase panel's liquibase-API-importing producer (R2), mirroring
     * {@link #registerCacheAdvisor} and {@link #registerHibernateAdvisor} exactly.
     *
     * <p>{@code BootUiLiquibaseProducer} has a {@code @Produces LiquibaseProvider} method whose implementation
     * ({@code QuarkusLiquibaseProvider}) statically references {@code io.quarkus.liquibase} / {@code liquibase}
     * types, and the extension runtime jar is Jandex-indexed (so Arc discovers the always-on beans). Arc treats
     * a producer method as bean-defining, so the indexed producer would be discovered <em>unconditionally</em>
     * — and instantiating it would link the {@code io.quarkus.liquibase} API that must stay absent in an
     * application without {@code quarkus-liquibase} (R2). A missing CDI scope on the class is therefore
     * <em>not</em> enough; the producer must be actively {@linkplain ExcludedTypeBuildItem excluded} from
     * discovery when the {@code LIQUIBASE} capability is absent. When it is present, the producer is registered
     * (and pinned unremovable, since the engine {@code LiquibaseService} that consumes its
     * {@code LiquibaseProvider} is itself injected into the RESTEasy-mediated {@code LiquibaseResource}, which
     * Arc's usage analysis cannot see). The always-produced {@code LiquibaseService} (see
     * {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer}) then receives a {@code null} provider when
     * absent and renders the panel unavailable, so it never fails — it is simply reported unavailable in the
     * manifest until {@code quarkus-liquibase} is added.</p>
     */
    @BuildStep
    void registerLiquibase(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.LIQUIBASE);
        // No quarkus-liquibase (or production): keep the io.quarkus.liquibase-importing producer out of bean
        // discovery so Arc never instantiates QuarkusLiquibaseProvider. The liquibase service still wires via
        // the always-produced LiquibaseService and renders the panel unavailable; the panel is reported
        // unavailable in the manifest (LIQUIBASE_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.LIQUIBASE_PRESENT_KEY,
                LIQUIBASE_PRODUCER_CLASS);
    }

    /**
     * Capability-gated registration of the Database Connection Pools panel's Agroal-API-importing producer
     * (R2), mirroring {@link #registerCacheAdvisor} exactly.
     *
     * <p>{@code BootUiAgroalProducer} has a {@code @Produces ConnectionPoolProvider} method that
     * {@code new}-constructs {@code QuarkusAgroalConnectionPoolProvider}, the sole {@code io.agroal}-importing
     * type in the extension, and the extension runtime jar is Jandex-indexed (so Arc discovers the always-on
     * beans). Arc treats a producer method as bean-defining, so the indexed producer would be discovered
     * <em>unconditionally</em> — and loading it in an application without a JDBC datasource extension would link
     * the {@code io.agroal} API that must stay absent (R2). A missing CDI scope on the class is therefore
     * <em>not</em> enough; the producer must be actively {@linkplain ExcludedTypeBuildItem excluded} from
     * discovery when the {@code AGROAL} capability is absent. When it is present, the producer is registered
     * (and pinned unremovable, since the engine {@code ConnectionPoolService} that consumes its
     * {@code ConnectionPoolProvider} is itself injected into the RESTEasy-mediated {@code ConnectionPoolsResource},
     * which Arc's usage analysis cannot see). The always-produced {@code ConnectionPoolService} (see
     * {@link io.github.jdubois.bootui.quarkus4.BootUiEngineProducer}) then receives a {@code null} provider when
     * absent and renders the panel unavailable, so it never fails — it is simply reported unavailable in the
     * manifest until a JDBC datasource extension is added.</p>
     *
     * <p>The {@code AGROAL} capability is present whenever a JDBC datasource extension (e.g.
     * {@code quarkus-jdbc-h2}) is on the classpath, independent of whether a datasource URL is actually
     * configured. The present-key therefore tracks Agroal availability; an application with Agroal present but
     * no datasource configured produces an empty pool list and the panel renders its empty state, matching the
     * Spring adapter (HikariCP on the classpath with zero pools).</p>
     */
    @BuildStep
    void registerConnectionPools(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<AdditionalBeanBuildItem> additionalBeans,
            BuildProducer<ExcludedTypeBuildItem> excludedTypes,
            BuildProducer<RunTimeConfigurationDefaultBuildItem> runtimeDefaults) {
        boolean present = console.included() && capabilities.isPresent(Capability.AGROAL);
        // No JDBC datasource extension (or production): keep the io.agroal-importing producer out of bean
        // discovery so Arc never links the Agroal API. The connection-pool service still wires via the
        // always-produced ConnectionPoolService and renders the panel unavailable; the panel is reported
        // unavailable in the manifest (CONNECTION_POOLS_PRESENT_KEY defaults to false).
        registerCapabilityGatedBeans(
                present,
                additionalBeans,
                excludedTypes,
                runtimeDefaults,
                QuarkusPanelAvailability.CONNECTION_POOLS_PRESENT_KEY,
                AGROAL_PRODUCER_CLASS,
                SQL_TRACE_PRODUCER_CLASS);
    }

    /**
     * Registers the JDK dynamic proxies the SQL Trace capture creates ({@code DataSource}+{@code AgroalDataSource},
     * {@code Connection}, {@code Statement}, {@code PreparedStatement}, {@code CallableStatement}, {@code ResultSet}) as native-image
     * proxy metadata — the Quarkus analogue of the Spring adapter's {@code SqlTraceRuntimeHints}. Without it a
     * native image crashes at runtime building a proxy over an unregistered interface set. Gated dev/test + AGROAL,
     * matching the producer; the interface sets come from the shared engine constants so they cannot drift.
     */
    @BuildStep
    void registerSqlTraceProxies(
            BootUiConsoleBuildItem console,
            Capabilities capabilities,
            BuildProducer<NativeImageProxyDefinitionBuildItem> proxies) {
        if (!console.included() || !capabilities.isPresent(Capability.AGROAL)) {
            return;
        }
        proxies.produce(new NativeImageProxyDefinitionBuildItem(
                "javax.sql.DataSource",
                "java.lang.AutoCloseable",
                "io.github.jdubois.bootui.engine.sqltrace.SqlTracedDataSource",
                "io.agroal.api.AgroalDataSource"));
        proxies.produce(new NativeImageProxyDefinitionBuildItem("java.sql.Connection"));
        proxies.produce(new NativeImageProxyDefinitionBuildItem("java.sql.Statement"));
        proxies.produce(new NativeImageProxyDefinitionBuildItem("java.sql.PreparedStatement"));
        proxies.produce(new NativeImageProxyDefinitionBuildItem("java.sql.CallableStatement"));
        proxies.produce(new NativeImageProxyDefinitionBuildItem("java.sql.ResultSet"));
    }
}
