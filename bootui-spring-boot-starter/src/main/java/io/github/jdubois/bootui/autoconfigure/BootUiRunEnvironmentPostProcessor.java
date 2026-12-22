package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.config.BootUiStartupEnvironmentPostProcessor;
import io.github.jdubois.bootui.engine.cli.LaunchSignal;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.Collections;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/** Captures the CLI's one-invocation signal after ConfigData, before any activation or agent decision. */
public final class BootUiRunEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {
    private final String launchDirectory;

    public BootUiRunEnvironmentPostProcessor() {
        this(System.getenv("BOOTUI_RUN_DIRECTORY"));
    }

    public BootUiRunEnvironmentPostProcessor(String launchDirectory) {
        this.launchDirectory = launchDirectory;
    }

    @Override
    public int getOrder() {
        return BootUiStartupEnvironmentPostProcessor.ORDER - 1;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains("bootstrap")) {
            return;
        }
        try {
            Path marker = null;
            for (URL url : Collections.list(application.getClassLoader().getResources(LaunchSignal.MARKER))) {
                if ("file".equals(url.getProtocol())) {
                    Path path = Path.of(url.toURI()).toRealPath();
                    if (marker != null && !marker.equals(path)) {
                        throw new IllegalArgumentException("Multiple launch signals");
                    }
                    marker = path;
                }
            }
            if (marker == null && launchDirectory == null) {
                return;
            }
            if (launchDirectory == null
                    || !Path.of(launchDirectory).resolve(LaunchSignal.MARKER).equals(marker)) {
                throw new IllegalArgumentException("Missing or mismatched launch directory");
            }
            BootUiRun run = new BootUiRun(LaunchSignal.read(Path.of(launchDirectory)));
            Binder binder = Binder.get(environment);
            BootUiRun.requireLocal(
                    binder.bind("bootui.allow-non-localhost", Boolean.class).orElse(false),
                    !binder.bind("bootui.trusted-proxies", Bindable.listOf(String.class))
                            .orElse(Collections.emptyList())
                            .isEmpty(),
                    binder.bind("bootui.trust-container-gateway", BootUiProperties.Mode.class)
                            .orElse(BootUiProperties.Mode.OFF));
            environment.getPropertySources().addLast(run);
        } catch (IOException | URISyntaxException | IllegalArgumentException ex) {
            throw new IllegalStateException("Invalid bootui run launch signal. Restart with bootui run.", ex);
        }
    }
}
