package io.github.jdubois.bootui.engine.safety;

import io.github.jdubois.bootui.core.SecretValueDetector;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Only the local node is relevant. Never infer its owner from other users or request headers. */
public final class TailscaleDiscovery {
    private TailscaleDiscovery() {}

    @FunctionalInterface
    public interface Decoder {
        Map<?, ?> decode(byte[] data) throws IOException;
    }

    interface Source {
        Map<?, ?> read(boolean sharing) throws IOException, InterruptedException;

        default String name() {
            return "LocalAPI";
        }
    }

    record Observation(
            String source,
            String connection,
            String login,
            String displayName,
            String hostname,
            Boolean magicDns,
            Boolean serve,
            Boolean funnel,
            Integer httpsPort,
            String message) {
        private static Observation unavailable(String source, String connection, String message) {
            return new Observation(source, connection, null, null, null, null, null, null, null, message);
        }
    }

    static Observation discover(Decoder decoder, TailscaleAccessState.Settings settings) {
        return discover(TailscaleTransport.sources(decoder), settings.port(), settings.uiPath(), settings.apiPath());
    }

    static String currentLogin(Decoder decoder) {
        return discover(TailscaleTransport.sources(decoder), -1, null, null).login();
    }

    static Observation discover(List<Source> sources) {
        return discover(sources, 0, null, null);
    }

    static Observation discover(List<Source> sources, int port, String uiPath, String apiPath) {
        for (Source source : sources) {
            try {
                var status = source.read(false);
                if (status == null || !(status.get("BackendState") instanceof String state) || state.isBlank())
                    continue;
                String method = source.name();
                if (!state.equals("Running")) {
                    return Observation.unavailable(
                            method,
                            "DISCONNECTED",
                            "Tailscale is not running. Connect on the application host and check again.");
                }
                if (!(status.get("Self") instanceof Map<?, ?> self)) continue;
                var profile = profile(self, status);
                String login = (String) profile.get("LoginName");
                if (port < 0)
                    return new Observation(method, "CONNECTED", login, null, null, null, null, null, null, null);
                String hostname = hostname(self.get("DNSName"));
                Boolean dns = status.get("CurrentTailnet") instanceof Map<?, ?> tailnet
                                && tailnet.get("MagicDNSEnabled") instanceof Boolean enabled
                        ? enabled
                        : null;
                Sharing sharing;
                Integer httpsPort = null;
                try {
                    var config = source.read(true);
                    sharing = sharing(config, 0);
                    if (hostname != null && port > 0 && Boolean.FALSE.equals(sharing.funnel())) {
                        httpsPort = matchingPort(config, hostname, port, uiPath, apiPath);
                    }
                } catch (IOException unavailable) {
                    sharing = Sharing.UNKNOWN;
                }
                return new Observation(
                        method,
                        "CONNECTED",
                        login,
                        displayName(profile.get("DisplayName"), login),
                        hostname,
                        dns,
                        sharing.serve(),
                        sharing.funnel(),
                        httpsPort,
                        login == null
                                ? "No usable personal login. Check the signed-in account or configure users manually."
                                : sharing.funnel() == null || sharing.serve() == null
                                        ? "Could not verify all sharing settings. Check Serve and Funnel on the host."
                                        : null);
            } catch (IOException unavailable) {
                // Try the installed client when the daemon socket is absent, inaccessible or incompatible.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return Observation.unavailable(
                null,
                "UNKNOWN",
                "Cannot read Tailscale on the application host. Check the installation and permissions or use manual setup.");
    }

    private static Map<?, ?> profile(Map<?, ?> self, Map<?, ?> status) {
        Object tags = self.get("Tags");
        if (tags != null && !(tags instanceof Collection<?> list && list.isEmpty())) return Map.of();
        if (!(self.get("UserID") instanceof Number id)
                || id.longValue() <= 0
                || !(status.get("User") instanceof Map<?, ?> users)
                || !(users.get(id.toString()) instanceof Map<?, ?> profile)
                || !(profile.get("LoginName") instanceof String login)
                || login.length() > 254
                || !login.matches("[\\p{L}\\p{N}._+@-]+")
                || SecretValueDetector.looksLikeSecret(login)) return Map.of();
        return profile;
    }

    static String displayName(Object value, String login) {
        if (login == null || SecretValueDetector.looksLikeSecret(login)) return null;
        if (value instanceof String name
                && !name.isBlank()
                && name.length() <= 128
                && name.matches("[\\p{L}\\p{M}\\p{N} .'’_-]+")
                && !SecretValueDetector.looksLikeSecret(name)) {
            return name.strip();
        }
        int at = login.indexOf('@');
        String user = at > 0 ? login.substring(0, at) : login;
        return user.matches("[\\p{L}\\p{N}._+-]{1,128}") ? user : null;
    }

    static String hostname(Object value) {
        if (!(value instanceof String name)
                || name.length() > 254
                || !name.matches("[a-z0-9-]+(?:\\.[a-z0-9-]+)+\\.ts\\.net\\.?")) return null;
        return name.endsWith(".") ? name.substring(0, name.length() - 1) : name;
    }

    private static Integer matchingPort(Map<?, ?> config, String host, int appPort, String uiPath, String apiPath) {
        if (uiPath.equals("/") || apiPath.equals("/")) return null;
        boolean nestedApi = apiPath.startsWith(uiPath + "/");
        if (config.get("Web") instanceof Map<?, ?> web && config.get("TCP") instanceof Map<?, ?> tcp) {
            for (var listener : tcp.entrySet()) {
                String key = listener.getKey().toString();
                if (!key.matches("[1-9][0-9]{0,4}")
                        || Integer.parseInt(key) > 65535
                        || !(listener.getValue() instanceof Map<?, ?> options)
                        || !Boolean.TRUE.equals(options.get("HTTPS"))
                        || !(web.get(host + ":" + key) instanceof Map<?, ?> site)
                        || !(site.get("Handlers") instanceof Map<?, ?> handlers)
                        || handlers.size() != (nestedApi ? 1 : 2)
                        || !forwardsPath(handlers, uiPath, appPort)) continue;
                if (nestedApi || forwardsPath(handlers, apiPath, appPort)) return Integer.valueOf(key);
            }
        }
        if (config.get("Foreground") instanceof Map<?, ?> sessions) {
            for (Object session : sessions.values()) {
                if (session instanceof Map<?, ?> nested) {
                    Integer port = matchingPort(nested, host, appPort, uiPath, apiPath);
                    if (port != null) return port;
                }
            }
        }
        return null;
    }

    // Serve strips the mount. The backend URL must restore it, not forward to the application root.
    private static boolean forwardsPath(Map<?, ?> handlers, String path, int port) {
        if (!(handlers.get(path) instanceof Map<?, ?> handler)) return false;
        Object proxy = handler.get("Proxy");
        return ("http://127.0.0.1:" + port + path).equals(proxy)
                || ("http://localhost:" + port + path).equals(proxy)
                || ("http://[::1]:" + port + path).equals(proxy);
    }

    private record Sharing(Boolean serve, Boolean funnel) {
        static final Sharing UNKNOWN = new Sharing(null, null);
    }

    // Both the CLI and LocalAPI return a ServeConfig. Foreground sessions own nested configurations.
    private static Sharing sharing(Map<?, ?> config, int depth) {
        if (config == null || depth > 4) return Sharing.UNKNOWN;
        boolean serve = false;
        boolean funnel = false;
        boolean unknown = false;
        for (var entry : config.entrySet()) {
            if (!(entry.getValue() instanceof Map<?, ?> values)) {
                unknown = true;
                continue;
            }
            switch (entry.getKey().toString()) {
                case "Web", "TCP" -> serve |= !values.isEmpty();
                case "AllowFunnel" -> {
                    funnel |= values.containsValue(true);
                    unknown |= values.values().stream().anyMatch(v -> !(v instanceof Boolean));
                }
                case "Foreground", "Services" -> {
                    for (var child : values.values()) {
                        var nested = child instanceof Map<?, ?> map ? sharing(map, depth + 1) : Sharing.UNKNOWN;
                        serve |= Boolean.TRUE.equals(nested.serve());
                        funnel |= Boolean.TRUE.equals(nested.funnel());
                        unknown |= nested.serve() == null || nested.funnel() == null;
                    }
                }
                default -> unknown = true;
            }
        }
        return new Sharing(unknown && !serve ? null : serve, unknown && !funnel ? null : funnel);
    }
}
