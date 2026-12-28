package io.github.jdubois.bootui.standalone;

import static io.github.jdubois.bootui.engine.safety.BootUiInternalMount.isUnder;

import io.github.jdubois.bootui.core.BootUiPathNormalizer;
import io.github.jdubois.bootui.core.dto.PanelDto;
import io.github.jdubois.bootui.core.dto.PanelsReport;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.support.RelaxedNames;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

record StandaloneSettings(
        boolean enabled, boolean showBanner, int port, String path, String apiPath, PanelsReport manifest) {
    static StandaloneSettings system() {
        return read(System::getProperty, System.getenv());
    }

    static StandaloneSettings read(Function<String, String> properties, Map<String, String> environment) {
        var value = new Source(properties, environment);
        String mode = value.get("bootui.enabled", "OFF");
        if (mode.strip().equalsIgnoreCase("auto") || !parseFlag(mode, "bootui.enabled")) {
            return new StandaloneSettings(false, false, 0, null, null, null);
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
        var panels = BootUiPanels.all().stream()
                .map(panel -> panelStatus(panel, value, global))
                .toList();
        return new StandaloneSettings(
                true,
                value.flag("bootui.show-banner", true),
                Integer.parseInt(port),
                path,
                api,
                new PanelsReport(PanelsReport.PLATFORM_STANDALONE, panels));
    }

    private static PanelDto panelStatus(BootUiPanels.Panel panel, Source source, boolean globalReadOnly) {
        String key = "bootui.panels." + panel.id();
        boolean enabled = source.flag(key + ".enabled", true);
        boolean readOnly = panel.actionCapable() && (source.flag(key + ".read-only", false) || globalReadOnly);
        String reason = globalReadOnly
                ? "BootUI is read-only via bootui.read-only=true"
                : "Panel is read-only via " + key + ".read-only=true";
        String unavailable =
                switch (panel.id()) {
                    case BootUiPanels.OVERVIEW -> null;
                    case BootUiPanels.BEANS, BootUiPanels.CONDITIONS -> "Plain Java has no managed bean container.";
                    case BootUiPanels.MAPPINGS,
                            BootUiPanels.HTTP_EXCHANGES,
                            BootUiPanels.HTTP_SESSIONS,
                            BootUiPanels.HTTP_PROBE ->
                        "The standalone console is not connected to an application HTTP server.";
                    default -> panel.title() + " is not supported by the standalone console yet.";
                };
        return new PanelDto(
                panel.id(),
                panel.title(),
                unavailable == null,
                unavailable,
                enabled,
                readOnly,
                readOnly ? reason : null);
    }

    private record Source(Function<String, String> properties, Map<String, String> environment) {
        String get(String key, String fallback) {
            String property = properties.apply(key);
            if (property != null) return property;
            String name =
                    RelaxedNames.canonicalize(key).toUpperCase(Locale.ROOT).replace('.', '_');
            return environment.getOrDefault(name, fallback);
        }

        boolean flag(String key, boolean fallback) {
            return parseFlag(get(key, Boolean.toString(fallback)), key);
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
