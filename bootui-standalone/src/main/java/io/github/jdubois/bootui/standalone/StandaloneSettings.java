package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.safety.BootUiInternalMount.isUnder;

import io.github.jdubois.bootui.core.BootUiPathNormalizer;
import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.ValueExposure;
import io.github.jdubois.bootui.core.dto.PanelDto;
import io.github.jdubois.bootui.core.dto.PanelsReport;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import io.github.jdubois.bootui.engine.heapdump.HeapDumpService;
import io.github.jdubois.bootui.engine.mcp.McpToolAllowlist;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.support.InternalPackageMatcher;
import io.github.jdubois.bootui.engine.support.RelaxedNames;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.github.jdubois.bootui.spi.McpPanelPolicy;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

record StandaloneSettings(
        boolean enabled,
        boolean showBanner,
        int port,
        String path,
        String apiPath,
        PanelsReport manifest,
        Source source,
        ValueExposure valueExposure,
        String basePackage,
        String applicationName)
        implements ExposurePolicy, McpPanelPolicy {
    static StandaloneSettings system() {
        return system(false);
    }

    static StandaloneSettings system(boolean servlet) {
        String caller = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                .walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                        .filter(type -> type != StandaloneSettings.class && type != BootUi.class)
                        .map(Class::getPackageName)
                        .findFirst()
                        .orElse(""));
        var settings = read(
                System::getProperty,
                System.getenv(),
                InternalPackageMatcher.BOOTUI.matchesName(caller) ? "" : caller,
                servlet,
                null);
        if (settings.enabled()) rejectNestedAllowlist(System.getProperties().stringPropertyNames());
        return settings;
    }

    static StandaloneSettings read(Function<String, String> properties, Map<String, String> environment) {
        return read(properties, environment, "", false, null);
    }

    static StandaloneSettings launched(LaunchSignal launch) {
        var settings = read(System::getProperty, System.getenv(), "", false, launch);
        if (settings.enabled()) rejectNestedAllowlist(System.getProperties().stringPropertyNames());
        return settings;
    }

    private static StandaloneSettings read(
            Function<String, String> properties,
            Map<String, String> environment,
            String caller,
            boolean servlet,
            LaunchSignal launch) {
        var value = new Source(properties, environment::get, launch);
        String mode = value.get("bootui.enabled", launch == null ? "OFF" : "ON");
        if (mode.strip().equalsIgnoreCase("auto") || !parseFlag(mode, "bootui.enabled")) {
            return new StandaloneSettings(
                    false, false, 0, null, null, null, value, ValueExposure.METADATA_ONLY, "", "");
        }
        rejectNestedAllowlist(environment.keySet());
        String appName = value.get("bootui.standalone.application-name", "Java application")
                .strip();
        if (appName.isBlank()
                || appName.length() > 128
                || appName.chars().anyMatch(Character::isISOControl)
                || new SecretMasker().shouldMask("applicationName", appName)) {
            throw new IllegalArgumentException(
                    "bootui.standalone.application-name must be a non-sensitive name of 1 to 128 characters.");
        }
        if (value.flag("bootui.allow-non-localhost", false)
                || value.flag("bootui.trust-container-gateway", false)
                || !value.get("bootui.trusted-proxies", "").isBlank()
                || !value.get("bootui.allowed-hosts", "").isBlank()) {
            throw new IllegalArgumentException(
                    "Standalone BootUI allows loopback only, without proxies or extra hosts");
        }
        String path = BootUiPathNormalizer.normalize(value.get("bootui.path", BootUiPathNormalizer.DEFAULT_PATH));
        String api = BootUiPathNormalizer.normalizeApiPath(value.get("bootui.api-path", path + "/api"));
        if (isUnder(path, api)
                || isUnder(api, path + "/assets")
                || (isUnder(api, path) && StandaloneHandler.isFile(api.substring(path.length() + 1)))) {
            throw new IllegalArgumentException("bootui.api-path conflicts with the BootUI shell");
        }
        String port = value.get("bootui.standalone.port", "0");
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) > 65535) {
            throw new IllegalArgumentException("bootui.standalone.port must be between 0 and 65535");
        }
        boolean global = value.flag("bootui.read-only", false);
        ValueExposure exposure =
                switch (value.get("bootui.expose-values", "MASKED").strip().toUpperCase(Locale.ROOT)) {
                    case "MASKED" -> ValueExposure.MASKED;
                    case "METADATA_ONLY" -> ValueExposure.METADATA_ONLY;
                    default ->
                        throw new IllegalArgumentException(
                                "Standalone bootui.expose-values must be MASKED or METADATA_ONLY.");
                };
        if (!value.flag("bootui.mask-secrets", true))
            throw new IllegalArgumentException("Standalone BootUI requires secret masking.");
        String basePackage = value.get("bootui.standalone.base-package", caller).strip();
        if (!basePackage.isEmpty()
                && (!basePackage.matches(
                                "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*(?:\\.\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*)*+")
                        || InternalPackageMatcher.BOOTUI.matchesName(basePackage)
                        || basePackage.equals("io.github.jdubois.bootui"))) {
            throw new IllegalArgumentException("bootui.standalone.base-package must name an application package.");
        }
        String architectureReason = architectureUnavailable(basePackage);
        var panels = BootUiPanels.all().stream()
                .map(panel -> panelStatus(panel, value, global, architectureReason, servlet))
                .toList();
        return new StandaloneSettings(
                true,
                value.flag("bootui.show-banner", true),
                Integer.parseInt(port),
                path,
                api,
                new PanelsReport(PanelsReport.PLATFORM_STANDALONE, panels),
                value,
                exposure,
                basePackage,
                appName);
    }

    private static void rejectNestedAllowlist(Iterable<String> names) {
        for (String name : names) {
            String key = RelaxedNames.canonicalize(name);
            if (key.startsWith(McpToolAllowlist.PROPERTY + ".") || key.startsWith(McpToolAllowlist.PROPERTY + "[")) {
                throw McpToolAllowlist.invalidShape();
            }
        }
    }

    PanelDto panel(String id) {
        return manifest.panels().stream()
                .filter(panel -> panel.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    @Override
    public boolean isEnabled(String id) {
        return panel(id).enabled();
    }

    @Override
    public String disabledReason(String id) {
        return "Panel is disabled via bootui.panels." + id + ".enabled=false";
    }

    @Override
    public boolean isReadOnly(String id) {
        return panel(id).readOnly();
    }

    @Override
    public String readOnlyReason(String id) {
        return panel(id).readOnlyReason();
    }

    @Override
    public boolean maskSecrets() {
        return true;
    }

    static boolean isolated() {
        return "bootui-standalone".equals(BootUi.class.getClassLoader().getName());
    }

    private static String architectureUnavailable(String basePackage) {
        // The agent's platform-parent loader cannot resolve application-only dependency bytecode.
        if (isolated())
            return "Architecture requires BootUi.start() on the application classpath, not an isolated launch.";
        if (basePackage.isEmpty()) return "Set bootui.standalone.base-package to the application's Java package.";
        try {
            Class.forName("com.tngtech.archunit.core.importer.ClassFileImporter", false, BootUi.class.getClassLoader());
            return null;
        } catch (ClassNotFoundException | LinkageError missing) {
            return "Architecture requires ArchUnit on the application classpath.";
        }
    }

    private static PanelDto panelStatus(
            BootUiPanels.Panel panel,
            Source source,
            boolean globalReadOnly,
            String architectureReason,
            boolean servlet) {
        String key = "bootui.panels." + panel.id();
        boolean enabled = source.flag(key + ".enabled", true);
        String restriction =
                switch (panel.id()) {
                    case BootUiPanels.MCP_SERVER ->
                        source.mcpVetoed() ? "MCP is disabled by bootui run --no-mcp." : null;
                    case BootUiPanels.CONFIG ->
                        "Standalone configuration comes from system properties and environment variables.";
                    case BootUiPanels.VULNERABILITIES -> "Standalone provides a local dependency inventory only.";
                    case BootUiPanels.JAVA_AGENT ->
                        "Standalone reports agent status without claiming the agent or changing sensors.";
                    default -> null;
                };
        boolean readOnly = panel.actionCapable()
                && (source.flag(key + ".read-only", false) || globalReadOnly || restriction != null);
        String reason = globalReadOnly
                ? "BootUI is read-only via bootui.read-only=true"
                : "Panel is read-only via " + key + ".read-only=true";
        String unavailable =
                switch (panel.id()) {
                    case BootUiPanels.OVERVIEW,
                            BootUiPanels.CLI,
                            BootUiPanels.MCP_SERVER,
                            BootUiPanels.MEMORY,
                            BootUiPanels.LIVE_MEMORY,
                            BootUiPanels.JVM_TUNING,
                            BootUiPanels.CONFIG,
                            BootUiPanels.JAVA_AGENT,
                            BootUiPanels.VULNERABILITIES -> null;
                    case BootUiPanels.THREADS ->
                        java.lang.management.ManagementFactory.getThreadMXBean() == null
                                ? "ThreadMXBean is not available on this JVM"
                                : null;
                    case BootUiPanels.HEAP_DUMP ->
                        HeapDumpService.hotspotAvailable() ? null : "Heap dumps require a HotSpot diagnostic MXBean.";
                    case BootUiPanels.ARCHITECTURE -> architectureReason;
                    case BootUiPanels.BEANS, BootUiPanels.CONDITIONS -> "Plain Java has no managed bean container.";
                    case BootUiPanels.HTTP_EXCHANGES ->
                        servlet ? null : "HTTP Exchanges requires the BootUI Jakarta Servlet filter.";
                    case BootUiPanels.MAPPINGS, BootUiPanels.HTTP_SESSIONS, BootUiPanels.HTTP_PROBE ->
                        servlet
                                ? "The Servlet filter records exchange metadata only."
                                : "The standalone console is not connected to an application HTTP server.";
                    default -> panel.title() + " is not supported by the standalone console yet.";
                };
        return new PanelDto(
                panel.id(),
                panel.title(),
                unavailable == null,
                unavailable,
                enabled,
                readOnly,
                restriction != null ? restriction : readOnly ? reason : null);
    }

    record Source(Function<String, String> properties, Function<String, String> environment, LaunchSignal launch) {
        boolean mcpVetoed() {
            return launch != null && !launch.mcp();
        }

        String get(String key, String fallback) {
            String property = properties.apply(key);
            if (property != null) return property;
            String name =
                    RelaxedNames.canonicalize(key).toUpperCase(Locale.ROOT).replace('.', '_');
            String variable = environment.apply(name);
            return variable == null ? fallback : variable;
        }

        boolean flag(String key, boolean fallback) {
            return parseFlag(get(key, Boolean.toString(fallback)), key);
        }

        long longValue(String key, long fallback) {
            try {
                return Long.parseLong(get(key, Long.toString(fallback)).strip());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException(key + " must be an integer.");
            }
        }

        int integer(String key, int fallback) {
            long raw = longValue(key, fallback);
            if (raw < Integer.MIN_VALUE || raw > Integer.MAX_VALUE)
                throw new IllegalArgumentException(key + " is out of range.");
            return (int) raw;
        }

        int positive(String key, int fallback) {
            int raw = integer(key, fallback);
            if (raw <= 0) throw new IllegalArgumentException(key + " must be positive.");
            return raw;
        }

        long timeoutMillis(String key, long fallback) {
            String raw = get(key, fallback + "ms").strip().toLowerCase(Locale.ROOT);
            try {
                long millis;
                if (raw.matches("[0-9]+ms")) {
                    millis = Long.parseLong(raw.substring(0, raw.length() - 2));
                } else {
                    millis = Duration.parse(raw.startsWith("p") ? raw : "PT" + raw)
                            .toMillis();
                }
                if (millis > 0 && millis <= Long.MAX_VALUE - 10_000) return millis;
            } catch (DateTimeParseException | ArithmeticException | NumberFormatException invalid) {
                throw new IllegalArgumentException(key + " must be a positive duration such as 30s.");
            }
            throw new IllegalArgumentException(key + " is out of range.");
        }
    }

    private static boolean parseFlag(String raw, String key) {
        return switch (raw.strip().toLowerCase(Locale.ROOT)) {
            case "true", "on" -> true;
            case "false", "off" -> false;
            default -> throw new IllegalArgumentException("Expected ON, OFF, true or false for " + key);
        };
    }
}
