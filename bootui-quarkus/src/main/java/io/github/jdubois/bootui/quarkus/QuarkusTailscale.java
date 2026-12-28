package io.github.jdubois.bootui.quarkus;

import io.github.jdubois.bootui.engine.safety.TailnetIdentity;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import io.github.jdubois.bootui.quarkus.cli.QuarkusRun;
import io.vertx.core.http.HttpServerRequest;
import java.util.List;
import org.eclipse.microprofile.config.Config;

final class QuarkusTailscale {
    private QuarkusTailscale() {}

    static TailscaleAccessState state(Config config, boolean jvm) {
        String key = "bootui.tailscale.enabled";
        String mode = config.getOptionalValue(key, String.class)
                .orElseGet(() -> config.getConfigValue(key).getRawValue() == null ? "OFF" : "");
        var launch = QuarkusRun.current();
        return new TailscaleAccessState(
                mode,
                config.getOptionalValues("bootui.tailscale.allowed-users", String.class)
                        .orElse(List.of()),
                launch == null ? null : launch.tailscale(),
                config.getOptionalValues("bootui.allowed-hosts", String.class).orElse(List.of()),
                new QuarkusExposurePolicy(config)::valueExposure,
                jvm && protectApplication(config),
                jvm
                        ? config.getOptionalValues("bootui.tailscale.application-only-users", String.class)
                                .orElse(List.of())
                        : List.of());
    }

    private static boolean protectApplication(Config config) {
        String key = "bootui.tailscale.protect-application";
        String value = config.getOptionalValue(key, String.class)
                .orElseGet(() -> config.getConfigValue(key).getRawValue() == null ? "false" : "");
        if ("true".equalsIgnoreCase(value.trim())) {
            String root = QuarkusRootPath.normalize(config.getOptionalValue(QuarkusRootPath.ROOT_PATH_KEY, String.class)
                    .orElse("/"));
            String nonApp = config.getOptionalValue("quarkus.http.non-application-root-path", String.class)
                    .orElse("q")
                    .strip();
            // A separate absolute router is outside the application Filters chain, even on the same port.
            if (!root.isEmpty()
                    && (nonApp.contains("..")
                            || (nonApp.startsWith("/") && !nonApp.equals(root) && !nonApp.startsWith(root + "/")))) {
                throw new IllegalArgumentException(
                        "bootui.tailscale.protect-application requires quarkus.http.non-application-root-path under quarkus.http.root-path. Use a relative path such as q.");
            }
            return true;
        }
        if ("false".equalsIgnoreCase(value.trim())) return false;
        throw new IllegalArgumentException(key + " must be true or false");
    }

    static TailnetIdentity identity(HttpServerRequest request) {
        var headers = request.headers();
        return headers == null ? TailnetIdentity.UNKNOWN : TailnetIdentity.from(headers.names(), headers::getAll);
    }
}
