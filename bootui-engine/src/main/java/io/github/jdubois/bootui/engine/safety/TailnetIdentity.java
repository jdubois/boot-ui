package io.github.jdubois.bootui.engine.safety;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.function.Function;

/** Observations only. A proxy marker can require additional checks, never establish source trust. */
public final class TailnetIdentity {
    private static final String LOGIN = "Tailscale-User-Login";
    private static final String PREFIX = "=?utf-8?q?";
    private static final int MAX_LENGTH = 4096;
    public static final TailnetIdentity UNMARKED = new TailnetIdentity(Origin.DIRECT, null);
    public static final TailnetIdentity PROXY = new TailnetIdentity(Origin.PROXY, null);
    public static final TailnetIdentity FORWARDED_PAIR = new TailnetIdentity(Origin.FORWARDED_PAIR, null);
    public static final TailnetIdentity UNKNOWN = new TailnetIdentity(Origin.UNKNOWN, null);

    private enum Origin {
        DIRECT,
        PROXY,
        FORWARDED_PAIR,
        UNKNOWN,
        TAILSCALE_FUNNEL,
        TAILSCALE_NO_IDENTITY,
        TAILSCALE_SERVE
    }

    private final Origin origin;
    private final String login;

    private TailnetIdentity(Origin origin, String login) {
        this.origin = origin;
        this.login = login;
    }

    public static TailnetIdentity from(Iterable<String> names, Function<String, ? extends Collection<String>> values) {
        boolean proxy = false;
        boolean forwardedFor = false;
        boolean forwardedHost = false;
        boolean tailscale = false;
        boolean funnel = false;
        String loginHeader = null;
        boolean duplicate = false;
        for (String name : names) {
            if (name.regionMatches(true, 0, "Tailscale-", 0, 10)) {
                tailscale = true;
                if ("Tailscale-Funnel-Request".equalsIgnoreCase(name)) {
                    funnel = true;
                } else if (LOGIN.equalsIgnoreCase(name)) {
                    duplicate = loginHeader != null;
                    loginHeader = name;
                }
            } else if ("X-Forwarded-For".equalsIgnoreCase(name)) {
                forwardedFor = true;
            } else if ("X-Forwarded-Host".equalsIgnoreCase(name)) {
                forwardedHost = true;
            } else if ("Forwarded".equalsIgnoreCase(name)) {
                proxy = true;
            }
        }
        // Tagged Serve clients can lack every Tailscale header. The forwarding pair is not proof
        // of identity, but denying it avoids reopening anonymous access when the switch goes OFF.
        if (!tailscale) {
            if (forwardedFor && forwardedHost) return FORWARDED_PAIR;
            return proxy || forwardedFor || forwardedHost ? PROXY : UNMARKED;
        }
        if (funnel) return new TailnetIdentity(Origin.TAILSCALE_FUNNEL, null);
        String login = null;
        if (loginHeader != null && !duplicate) {
            var entries = values.apply(loginHeader);
            if (entries != null && entries.size() == 1)
                login = decode(entries.iterator().next());
        }
        return new TailnetIdentity(login == null ? Origin.TAILSCALE_NO_IDENTITY : Origin.TAILSCALE_SERVE, login);
    }

    public boolean marked() {
        return origin != Origin.DIRECT;
    }

    public boolean possibleServe() {
        return marked() && origin != Origin.PROXY;
    }

    public boolean funnel() {
        return origin == Origin.TAILSCALE_FUNNEL;
    }

    String login() {
        return login;
    }

    public String origin(boolean local) {
        return switch (origin) {
            case DIRECT -> local ? "DIRECT" : "REMOTE";
            case PROXY, FORWARDED_PAIR, UNKNOWN -> "PROXY";
            default -> origin.name();
        };
    }

    private static String decode(String raw) {
        if (raw == null
                || raw.isEmpty()
                || raw.length() > MAX_LENGTH
                || raw.chars().anyMatch(c -> c < 32 || c > 126)) return null;
        String decoded = raw.startsWith("=?") ? decodeWords(raw) : raw;
        if (decoded == null
                || decoded.isEmpty()
                || decoded.contains("=?")
                || decoded.codePoints()
                        .anyMatch(c -> c == ','
                                || Character.isISOControl(c)
                                || Character.isWhitespace(c)
                                || Character.isSpaceChar(c))) return null;
        return decoded;
    }

    // Go's mime.QEncoding can split a long login across adjacent, independently valid UTF-8 words.
    private static String decodeWords(String raw) {
        StringBuilder result = new StringBuilder();
        ByteBuffer bytes = ByteBuffer.allocate(75);
        int index = 0;
        while (index < raw.length()) {
            int start = index;
            if (!raw.regionMatches(true, index, PREFIX, 0, PREFIX.length())) return null;
            index += PREFIX.length();
            int end = raw.indexOf("?=", index);
            if (end <= index || end + 2 - start > 75) return null;
            bytes.clear();
            while (index < end) {
                char c = raw.charAt(index++);
                if (c == '?' || c == ' ') return null;
                if (c == '=') {
                    if (index + 2 > end) return null;
                    int high = Character.digit(raw.charAt(index++), 16);
                    int low = Character.digit(raw.charAt(index++), 16);
                    if (high < 0 || low < 0) return null;
                    bytes.put((byte) (high * 16 + low));
                } else {
                    bytes.put((byte) (c == '_' ? ' ' : c));
                }
            }
            try {
                result.append(StandardCharsets.UTF_8.newDecoder().decode(bytes.flip()));
            } catch (CharacterCodingException invalidEncoding) {
                return null;
            }
            index = end + 2;
            if (index < raw.length() && (raw.charAt(index++) != ' ' || index == raw.length())) return null;
        }
        return result.toString();
    }
}
