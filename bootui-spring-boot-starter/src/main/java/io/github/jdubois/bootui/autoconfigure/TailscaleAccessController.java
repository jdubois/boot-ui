package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.config.BootUiExposure;
import io.github.jdubois.bootui.autoconfigure.safety.NativeForwarding;
import io.github.jdubois.bootui.core.dto.TailscaleAccessStatus;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.TailscaleAccessState;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/tailscale-access")
public class TailscaleAccessController {
    private final TailscaleAccessState state;
    private final BootUiProperties properties;
    private final BootUiExposure exposure;
    private final Environment environment;
    private final String apiPath;

    public TailscaleAccessController(
            TailscaleAccessState state,
            BootUiProperties properties,
            BootUiExposure exposure,
            ApplicationContext context) {
        this.state = state;
        this.properties = properties;
        this.exposure = exposure;
        environment = context.getEnvironment();
        apiPath = BootUiEngineConfiguration.resolveMappingsBasePath(context, environment) + properties.getApiPath();
    }

    @GetMapping
    public TailscaleAccessStatus status(
            @RequestAttribute(TailscaleAccessState.REQUEST) TailscaleAccessState.Request request) {
        String token = properties.getAuthentication().getToken();
        return state.status(
                request,
                new TailscaleAccessState.Settings(
                        environment.getProperty("local.server.port", Integer.class, 0),
                        apiPath,
                        List.of(properties.getAllowedHosts()),
                        properties.isAllowNonLocalhost(),
                        token != null && !token.isBlank(),
                        NativeForwarding.enabled(environment),
                        false,
                        properties.isPanelReadOnly(BootUiPanels.TAILSCALE_ACCESS)),
                exposure);
    }

    @PostMapping(path = "/toggle", consumes = "application/json")
    public ResponseEntity<?> toggle(
            @RequestAttribute(TailscaleAccessState.REQUEST) TailscaleAccessState.Request request,
            @RequestBody Toggle body) {
        if (!state.toggle(request, body.enabled())) {
            return ResponseEntity.status(403).body(Map.of("error", state.refusalMessage(request)));
        }
        return ResponseEntity.ok(status(request));
    }

    public record Toggle(Boolean enabled) {}
}
