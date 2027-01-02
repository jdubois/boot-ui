package io.github.jdubois.bootui.engine.safety;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.jdubois.bootui.core.ValueExposure;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class TailscaleDiscoveryTests {
    private static final TailscaleAccessState.Request LOCAL =
            new TailscaleAccessState.Request(TailnetIdentity.UNMARKED, "::1");
    private static final TailscaleAccessState.Request REMOTE =
            new TailscaleAccessState.Request(TailnetIdentity.PROXY, "127.0.0.1");
    private static final List<String> HOSTS = List.of("node.test.ts.net");
    private static final Map<String, Object> STATUS = Map.of(
            "BackendState", "Running",
            "Self", Map.of("UserID", 42, "DNSName", "node.test.ts.net."),
            "CurrentTailnet", Map.of("MagicDNSEnabled", true),
            "User",
                    Map.of(
                            "7",
                            Map.of("LoginName", "other@example.org"),
                            "42",
                            Map.of("LoginName", "local@example.org", "DisplayName", "Alex Example")));

    @Test
    void matchesTheConsoleHttpsRouteRatherThanAnotherListenerOrFunnel() {
        var route = Map.of(
                "TCP",
                Map.of("443", Map.of("HTTPS", true)),
                "Web",
                Map.of(
                        "node.test.ts.net:443",
                        Map.of("Handlers", Map.of("/bootui", Map.of("Proxy", "http://127.0.0.1:8080/bootui")))));
        TailscaleDiscovery.Source source = sharing -> sharing ? Map.of("Foreground", Map.of("run", route)) : STATUS;
        var result = TailscaleDiscovery.discover(List.of(source), 8080, "/bootui", "/bootui/api");
        assertThat(result.httpsPort()).isEqualTo(443);
        assertThat(result.displayName()).isEqualTo("Alex Example");
        assertThat(TailscaleDiscovery.discover(List.of(source), 8081, "/bootui", "/bootui/api")
                        .httpsPort())
                .isNull();
        assertThat(TailscaleDiscovery.discover(
                                List.of(sharing -> sharing
                                        ? Map.of(
                                                "Foreground",
                                                Map.of("run", route),
                                                "AllowFunnel",
                                                Map.of("node.test.ts.net:443", true))
                                        : STATUS),
                                8080,
                                "/bootui",
                                "/bootui/api")
                        .httpsPort())
                .isNull();
    }

    @Test
    void requiresExactPublicAndBackendPathsIncludingASeparateApiMount() {
        var handlers = new java.util.HashMap<String, Object>();
        var route = Map.of(
                "TCP",
                Map.of("8443", Map.of("HTTPS", true)),
                "Web",
                Map.of("node.test.ts.net:8443", Map.of("Handlers", handlers)));
        List<TailscaleDiscovery.Source> sources = List.of(sharing -> sharing ? route : STATUS);
        String base = "http://127.0.0.1:8080";
        String ui = "/host/dev";
        String api = "/host/dev-api";
        handlers.put("/", Map.of("Proxy", base));
        assertThat(TailscaleDiscovery.discover(sources, 8080, ui, ui + "/api").httpsPort())
                .isNull();
        handlers.clear();
        handlers.put(ui, Map.of("Proxy", base));
        assertThat(TailscaleDiscovery.discover(sources, 8080, ui, ui + "/api").httpsPort())
                .isNull();
        handlers.put(ui, Map.of("Proxy", base + ui));
        assertThat(TailscaleDiscovery.discover(sources, 8080, ui, api).httpsPort())
                .isNull();
        handlers.put(api, Map.of("Proxy", base + api));
        assertThat(TailscaleDiscovery.discover(sources, 8080, ui, api).httpsPort())
                .isEqualTo(8443);
        handlers.put("/", Map.of("Proxy", base));
        assertThat(TailscaleDiscovery.discover(sources, 8080, ui, api).httpsPort())
                .isNull();
    }

    @Test
    void fallsBackAndInspectsTheLocalUserAndForegroundSharingOnlyOnDemand() {
        var result = TailscaleDiscovery.discover(List.of(
                sharing -> {
                    throw new IOException("unavailable");
                },
                sharing -> sharing
                        ? Map.of(
                                "Foreground",
                                Map.of(
                                        "session",
                                        Map.of(
                                                "Web",
                                                Map.of("node:8443", Map.of()),
                                                "AllowFunnel",
                                                Map.of("node:8443", true))))
                        : STATUS));
        assertThat(result.login()).isEqualTo("local@example.org");
        assertThat(result.hostname()).isEqualTo("node.test.ts.net");
        assertThat(result.magicDns()).isTrue();
        assertThat(result.serve()).isTrue();
        assertThat(result.funnel()).isTrue();
    }

    @Test
    void missingAndPartialInformationNeverImpliesSharingIsOff() {
        var missing = TailscaleDiscovery.discover(List.of());
        assertThat(missing.connection()).isEqualTo("UNKNOWN");
        assertThat(missing.serve()).isNull();
        var partial = TailscaleDiscovery.discover(List.of(sharing -> {
            if (sharing) throw new IOException("permission denied");
            return STATUS;
        }));
        assertThat(partial.login()).isEqualTo("local@example.org");
        assertThat(partial.funnel()).isNull();
        assertThat(partial.message()).contains("sharing");
        var unknown = TailscaleDiscovery.discover(List.of(sharing -> sharing ? Map.of("future", Map.of()) : STATUS));
        assertThat(unknown.serve()).isNull();
        assertThat(unknown.funnel()).isNull();
        var stopped = TailscaleDiscovery.discover(List.of(sharing -> Map.of("BackendState", "Stopped")));
        assertThat(stopped.connection()).isEqualTo("DISCONNECTED");
        assertThat(stopped.login()).isNull();
        var tagged = TailscaleDiscovery.discover(List.of(sharing -> sharing
                ? Map.of()
                : Map.of(
                        "BackendState",
                        "Running",
                        "Self",
                        Map.of("UserID", 42, "Tags", List.of("tag:ci")),
                        "User",
                        STATUS.get("User"))));
        assertThat(tagged.login()).isNull();
        assertThat(tagged.serve()).isFalse();
        assertThat(tagged.funnel()).isFalse();
    }

    @Test
    void onlyTheLastLocalCheckCanGrantOneTemporaryUserWithoutTurningOnAccess() {
        var result = TailscaleDiscovery.discover(List.of(sharing -> sharing ? Map.of() : STATUS));
        var state = new TailscaleAccessState("OFF", List.of());
        var previous = state.checked(result, HOSTS, ValueExposure.FULL);
        assertThat(previous.login()).isEqualTo("local@example.org");
        assertThat(previous.hostAllowed()).isTrue();
        var check = state.checked(result, List.of("other.test.ts.net"), ValueExposure.MASKED);
        assertThat(check.login()).isEqualTo("******");
        assertThat(check.hostAllowed()).isFalse();
        assertThat(change(state, LOCAL, "allow", previous.checkId())).isFalse();
        assertThat(change(state, REMOTE, "allow", check.checkId())).isFalse();
        assertThat(change(state, LOCAL, "allow", check.checkId())).isTrue();
        assertThat(state.enabled()).isFalse();
        var local = TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("LOCAL@example.org"));
        assertThat(state.rejection(local)).isNotNull();
        state.toggle(LOCAL, true);
        assertThat(state.rejection(local)).isNull();
        assertThat(state.rejection(
                        TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("other@example.org"))))
                .isNotNull();
        assertThat(change(state, REMOTE, "remove", null)).isFalse();
        assertThat(change(state, LOCAL, "remove", null)).isTrue();
        assertThat(state.rejection(local)).isNotNull();
        assertThat(change(state, LOCAL, "allow", check.checkId())).isFalse();
        var hidden = state.checked(result, HOSTS, ValueExposure.METADATA_ONLY);
        assertThat(hidden.checkId()).isNull();
        assertThat(hidden.login()).isNull();
        assertThat(hidden.hostname()).isNull();
        var configured = new TailscaleAccessState("ON", List.of("other@example.org"));
        assertThat(configured.checked(result, HOSTS, ValueExposure.FULL).checkId())
                .isNull();
        assertThat(change(configured, LOCAL, "remove", null)).isFalse();
    }

    private static boolean change(
            TailscaleAccessState state, TailscaleAccessState.Request request, String action, String checkId) {
        return state.changeLocalUser(request, action, checkId, () -> "local@example.org")
                .toCompletableFuture()
                .join();
    }

    @Test
    void changingProfilesInvalidatesTheApprovalEvenWhenTheAccountWasMasked() {
        var state = new TailscaleAccessState("ON", List.of());
        var result = TailscaleDiscovery.discover(List.of(sharing -> sharing ? Map.of() : STATUS));
        var check = state.checked(result, HOSTS, ValueExposure.MASKED);
        assertThat(state.changeLocalUser(LOCAL, "allow", check.checkId(), () -> "other@example.org")
                        .toCompletableFuture()
                        .join())
                .isFalse();
        assertThat(change(state, LOCAL, "allow", check.checkId())).isFalse();
        assertThat(state.rejection(
                        TailnetIdentity.from(List.of("Tailscale-User-Login"), key -> List.of("local@example.org"))))
                .isNotNull();
    }

    @Test
    void bundledClientUsesOnlyReadOnlyCommandsAndRejectsFailedOutput(@TempDir Path directory) throws IOException {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
        Path executable = directory.resolve("Tailscale client");
        Files.writeString(executable, """
                #!/bin/sh
                test "$TAILSCALE_BE_CLI" = 1 || exit 1
                case "$*" in
                  'status --json --peers=false') printf 'status' ;;
                  'serve status --json') printf 'sharing' ;;
                  *) exit 2 ;;
                esac
                """);
        assertThat(executable.toFile().setExecutable(true)).isTrue();
        var client =
                new TailscaleTransport.Client(executable, bytes -> switch (new String(bytes, StandardCharsets.UTF_8)) {
                    case "status" -> STATUS;
                    case "sharing" -> Map.of("AllowFunnel", Map.of("node:8443", true));
                    default -> throw new IOException("Unexpected output");
                });
        var result = TailscaleDiscovery.discover(List.of(client));
        assertThat(result.source()).isEqualTo("CLI");
        assertThat(result.login()).isEqualTo("local@example.org");
        assertThat(result.funnel()).isTrue();

        Files.writeString(executable, "#!/bin/sh\nprintf 'status'\nexit 1\n");
        var failed = TailscaleDiscovery.discover(List.of(client));
        assertThat(failed.connection()).isEqualTo("UNKNOWN");
        assertThat(failed.login()).isNull();
        assertThat(failed.funnel()).isNull();
    }

    @Test
    @Timeout(10)
    void localApiUsesTheUnixSocketWithNoPeerEnumeration(@TempDir Path directory) throws Exception {
        assumeTrue(!System.getProperty("os.name").startsWith("Windows"));
        Path socket = directory.resolve("ts.sock");
        try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            var response = CompletableFuture.supplyAsync(() -> {
                try {
                    return TailscaleTransport.localApi(socket, false);
                } catch (IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            });
            try (var client = server.accept()) {
                var input = Channels.newReader(client, StandardCharsets.US_ASCII);
                var reader = new java.io.BufferedReader(input);
                assertThat(reader.readLine()).isEqualTo("GET /localapi/v0/status?peers=false HTTP/1.0");
                assertThat(reader.readLine()).isEqualTo("Host: local-tailscaled.sock");
                Channels.newOutputStream(client).write("HTTP/1.0 200 OK\r\n\r\n{}".getBytes(StandardCharsets.US_ASCII));
            }
            assertThat(new String(response.get(5, TimeUnit.SECONDS), StandardCharsets.US_ASCII))
                    .isEqualTo("{}");
        } finally {
            Files.deleteIfExists(socket);
        }
    }
}
