package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.autoconfigure.BootUiActivation;
import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.core.BootUiInfo;
import io.github.jdubois.bootui.core.dto.ActivationStatus;
import io.github.jdubois.bootui.core.dto.OverviewDto;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootVersion;
import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/overview")
public class OverviewController {

    private static final String WEB_TYPE = classPresent("org.springframework.web.reactive.DispatcherHandler")
                    && !classPresent("org.springframework.web.servlet.DispatcherServlet")
            ? "REACTIVE"
            : "SERVLET";
    private static final boolean SPRINGDOC_PRESENT = classPresent("org.springdoc.core.utils.SpringDocUtils")
            || classPresent("org.springdoc.webmvc.ui.SwaggerWelcomeWebMvc");

    private final Environment environment;

    private final BootUiActivation activation;

    private final BootUiProperties properties;

    private final RunIdentity run;

    public OverviewController(Environment environment, BootUiActivation activation, BootUiProperties properties) {
        this(environment, activation, properties, null);
    }

    @Autowired
    public OverviewController(
            Environment environment, BootUiActivation activation, BootUiProperties properties, RunIdentity run) {
        this.environment = environment;
        this.activation = activation;
        this.properties = properties;
        this.run = run;
    }

    @GetMapping
    public OverviewDto overview() {
        String name = environment.getProperty("spring.application.name", "application");
        Integer port =
                parseInt(environment.getProperty("local.server.port", environment.getProperty("server.port", "8080")));
        Integer managementPort = parseInt(environment.getProperty("management.server.port"));
        Long startupMs = parseLong(environment.getProperty("spring.boot.application.startup.time"));

        return new OverviewDto(
                BootUiInfo.VERSION,
                name,
                "Spring Boot",
                SpringBootVersion.getVersion(),
                System.getProperty("java.version"),
                System.getProperty("java.vendor"),
                Arrays.asList(environment.getActiveProfiles()),
                Arrays.asList(environment.getDefaultProfiles()),
                WEB_TYPE,
                port,
                managementPort,
                environment.getProperty("server.servlet.context-path", ""),
                startupMs,
                new ActivationStatus(
                        activation.enabled(),
                        !properties.isAllowNonLocalhost(),
                        activation.reason(),
                        activation.warnings() == null ? List.of() : activation.warnings()),
                SPRINGDOC_PRESENT
                        ? environment.getProperty("springdoc.swagger-ui.path", "/swagger-ui/index.html")
                        : null,
                run == null ? null : run.toDto());
    }

    private static boolean classPresent(String name) {
        return ClassUtils.isPresent(name, OverviewController.class.getClassLoader());
    }

    private Integer parseInt(String value) {
        try {
            return value == null ? null : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Long parseLong(String value) {
        try {
            return value == null ? null : Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
