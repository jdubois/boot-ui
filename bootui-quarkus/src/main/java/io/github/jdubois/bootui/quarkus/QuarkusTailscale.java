package io.github.jdubois.bootui.quarkus;

import io.github.jdubois.bootui.engine.safety.TailnetIdentity;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import io.vertx.core.http.HttpServerRequest;
import java.util.List;
import org.eclipse.microprofile.config.Config;

final class QuarkusTailscale {
    private QuarkusTailscale() {}

    static TailscaleAccessState state(Config config) {
        String key = "bootui.tailscale.enabled";
        String mode = config.getOptionalValue(key, String.class)
                .orElseGet(() -> config.getConfigValue(key).getRawValue() == null ? "OFF" : "");
        return new TailscaleAccessState(
                mode,
                config.getOptionalValues("bootui.tailscale.allowed-users", String.class)
                        .orElse(List.of()));
    }

    static TailnetIdentity identity(HttpServerRequest request) {
        var headers = request.headers();
        return headers == null ? TailnetIdentity.UNKNOWN : TailnetIdentity.from(headers.names(), headers::getAll);
    }
}
