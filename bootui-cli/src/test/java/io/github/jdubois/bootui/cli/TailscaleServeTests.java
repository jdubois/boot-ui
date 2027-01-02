package io.github.jdubois.bootui.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.client.JsonValue;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class TailscaleServeTests {
    private static final String HOST = "app.example.ts.net";
    private static final String BASE = "http://127.0.0.1:8181";
    private static final String ROUTE = """
            {"Foreground":{"session":{"TCP":{"8443":{"HTTPS":true}},
            "Web":{"app.example.ts.net:8443":{"Handlers":{"/dev":{"Proxy":"http://127.0.0.1:8181/dev"}}}}}}}
            """;

    @Test
    void checksTheExactForegroundRouteAndRejectsAdditionalConfiguration() {
        assertThat(TailscaleServe.matches(JsonValue.parse(ROUTE), HOST, "/dev", BASE + "/dev"))
                .isTrue();
        for (String invalid : new String[] {
            "null",
            "{}",
            ROUTE.replace("8181", "8182"),
            ROUTE.replace("\"/dev\"", "\"/\""),
            ROUTE.replace("8181/dev", "8181"),
            ROUTE.replace("true", "false"),
            ROUTE.replace("\"TCP\":", "\"AllowFunnel\":{\"app.example.ts.net:8443\":true},\"TCP\":"),
            ROUTE.replace("app.example", "other.example"),
            ROUTE.replace("\"Foreground\":", "\"Web\":{},\"Foreground\":")
        }) {
            assertThat(TailscaleServe.matches(JsonValue.parse(invalid), HOST, "/dev", BASE + "/dev"))
                    .isFalse();
        }
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void runsOnlyAnOwnedForegroundProcessAndRefusesAnExistingRoute(@TempDir Path directory) throws Exception {
        Path binary = directory.resolve("tailscale");
        Files.writeString(binary, """
                #!/bin/sh
                cd "${0%/*}" || exit 1
                case "$*" in
                  'status --json --peers=false') echo '{"BackendState":"Running","Self":{"DNSName":"app.example.ts.net."}}' ;;
                  'serve status --json') if test -f active; then while IFS= read -r line; do printf '%s\\n' "$line"; done < config; else echo '{}'; fi ;;
                  'serve --https=8443 --set-path=/dev http://127.0.0.1:8181/dev')
                    trap 'rm -f active; exit 0' TERM INT
                    : > active
                    while :; do sleep 0.1; done ;;
                  *) exit 2 ;;
                esac
                """);
        assertThat(binary.toFile().setExecutable(true)).isTrue();
        Files.writeString(directory.resolve("config"), ROUTE);
        try (var launch = new RunCommand.Launch(directory, "mvn", true, true, new PrintWriter(new StringWriter()));
                var serve = new TailscaleServe(binary.toString())) {
            assertThatThrownBy(() -> serve.start(BASE, "/dev", "/dev-api"))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("separate manual mounts");
            assertThat(directory.resolve("active")).doesNotExist();
            assertThat(serve.start(BASE, "/dev", "/dev/api")).isEqualTo("https://app.example.ts.net:8443/dev/");
            String id = serve.enableStop(launch.work);
            assertThat(serve.stopRequested(launch.work)).isFalse();
            assertThatThrownBy(() -> TailscaleServe.requestStop("../" + id)).isInstanceOf(IOException.class);
            TailscaleServe.requestStop(id);
            assertThat(serve.stopRequested(launch.work)).isTrue();
            assertThatThrownBy(() -> TailscaleServe.requestStop(id)).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> new TailscaleServe(binary.toString()))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("existing");
            serve.checkRunning();
        }
        assertThat(directory.resolve("active")).doesNotExist();
    }
}
