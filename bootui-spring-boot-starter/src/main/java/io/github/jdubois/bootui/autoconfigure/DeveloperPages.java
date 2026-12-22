package io.github.jdubois.bootui.autoconfigure;

import static java.nio.charset.StandardCharsets.UTF_8;

import io.github.jdubois.bootui.autoconfigure.web.BootUiMounts;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.safety.BootUiInternalMount;
import io.github.jdubois.bootui.engine.safety.BootUiSecurityHeaders;
import io.github.jdubois.bootui.engine.safety.GatewayTrust;
import io.github.jdubois.bootui.engine.safety.LocalhostGuard;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardConfig;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardDecision;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.engine.support.StackFramePrefixes;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriUtils;

/** The Spring error renderers call this only for HTML, never for a successful response or an API body. */
final class DeveloperPages {
    private static final Pattern ROUTE = Pattern.compile("(/([a-zA-Z0-9._~-]+|\\{\\w+}))+");
    static final Map<String, String> HEADERS = Map.of(
            HttpHeaders.CACHE_CONTROL,
            BootUiSecurityHeaders.NO_STORE,
            BootUiSecurityHeaders.CONTENT_SECURITY_POLICY,
            "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'",
            BootUiSecurityHeaders.X_CONTENT_TYPE_OPTIONS,
            BootUiSecurityHeaders.NOSNIFF,
            BootUiSecurityHeaders.REFERRER_POLICY,
            "no-referrer");

    private final BootUiProperties properties;
    private final LocalhostGuard guard = new LocalhostGuard();
    private final String base;
    private final String console;
    private List<String> routes = List.of();

    DeveloperPages(BootUiProperties properties, String base) {
        this.properties = properties;
        this.base = base;
        this.console = base + properties.getPath() + "/#/";
    }

    boolean overrideApplicationPages() {
        return properties.getDeveloperPages().isOverrideApplicationPages();
    }

    void setRoutes(Stream<String> routes) {
        this.routes = routes.limit(1024)
                .filter(route -> route.length() <= 256 && !reserved(route))
                .filter(route -> ROUTE.matcher(route).matches())
                .distinct()
                .toList();
    }

    String render(
            int status,
            String path,
            LocalhostGuardRequest request,
            String destination,
            String accept,
            CorrelationContext correlation,
            Throwable failure) {
        var settings = properties.getDeveloperPages();
        if (!settings.isEnabled()
                || !(status == 404 && settings.isNotFound() || status == 500 && settings.isServerError())
                || !"GET".equals(request.method())
                || !"document".equals(destination)
                || request.hostAuthority() == null
                || request.hostAuthority().isBlank()
                || correlation.bootUi()
                || path == null
                || reserved(path)
                || !base.matches("(/[A-Za-z0-9._~-]+)*")) {
            return null;
        }
        // An application error is outside BootUI's filters. Never inherit a remote-access or proxy opt-in.
        var local = new LocalhostGuardConfig(
                false, Arrays.asList(properties.getAllowedHosts()), List.of(), GatewayTrust.OFF, false, Set.of());
        if (!(guard.decide(request, local) instanceof LocalhostGuardDecision.Allow) || !acceptsHtml(accept)) {
            return null;
        }
        boolean welcome = status == 404 && settings.isWelcome() && (path.isEmpty() || path.equals("/"));
        String title =
                status == 500 ? "Internal server error" : welcome ? "Your application is running" : "Page not found";
        StringBuilder links = new StringBuilder();
        String body;
        if (status == 500) {
            String id = correlation.requestId();
            if (id != null
                    && id.matches("[a-f0-9]{16}")
                    && properties.isPanelEnabled(BootUiPanels.HTTP_EXCHANGES)
                    && properties.getHttpExchanges().isExposeRequestIdHeader()) {
                link(links, BootUiPanels.ACTIVITY, "Inspect request", "?request=" + id);
            }
            body = failureDetails(failure, !links.isEmpty());
            link(links, BootUiPanels.EXCEPTIONS, "View exceptions");
        } else {
            String suggestion = !welcome && properties.isPanelEnabled(BootUiPanels.MAPPINGS) ? suggestion(path) : null;
            boolean probe = properties.isPanelEnabled(BootUiPanels.HTTP_PROBE)
                    && !properties.isPanelReadOnly(BootUiPanels.HTTP_PROBE);
            body = welcome ? WELCOME : notFound(suggestion, probe);
            if (suggestion != null && probe) {
                link(
                        links,
                        BootUiPanels.HTTP_PROBE,
                        "Open HTTP Probe",
                        "?method=GET&amp;path=" + UriUtils.encode(base + suggestion, UTF_8));
            }
            link(links, BootUiPanels.MAPPINGS, "View mappings");
            if (welcome) {
                link(links, BootUiPanels.HEALTH, "Check health");
            } else if (suggestion == null && probe) {
                link(links, BootUiPanels.HTTP_PROBE, "Open HTTP Probe");
            }
        }
        String state = welcome ? "welcome" : status == 500 ? "failure" : "missing";
        String actions = links.isEmpty() ? "" : "<nav aria-label=\"Diagnostics\">" + links + "</nav>";
        return HTML.formatted(status, title, STYLE, state, console, ILLUSTRATION, status, title, body, actions);
    }

    private String failureDetails(Throwable failure, boolean canInspect) {
        String guidance = canInspect
                ? "<p>Inspect the failed request to see what happened before the error.</p>"
                : "<p>The request failed. Check the server logs for the cause.</p>";
        if (failure == null || !properties.isPanelEnabled(BootUiPanels.EXCEPTIONS)) {
            return guidance;
        }
        String location = Arrays.stream(failure.getStackTrace())
                .limit(128)
                .filter(frame -> !StackFramePrefixes.isFrameworkClass(frame.getClassName()))
                .findFirst()
                .map(frame -> "<code><span>at</span> " + className(frame.getClassName()) + "."
                        + HtmlUtils.htmlEscape(frame.getMethodName())
                        + (frame.getLineNumber() > 0 ? ":" + frame.getLineNumber() : "") + "</code>")
                .orElse("");
        return guidance + "<div class=\"evidence\"><code><strong>"
                + className(failure.getClass().getName()) + "</strong></code>" + location + "</div>";
    }

    private static String className(String name) {
        return HtmlUtils.htmlEscape(name).replace(".", ".<wbr>");
    }

    private String notFound(String suggestion, boolean probe) {
        if (suggestion != null) {
            return """
                    <p>Did you mean this endpoint?%s</p>
                    <div class="evidence"><code><strong>GET</strong> %s</code></div>
                    """.formatted(
                            probe ? " Review the request in HTTP Probe before sending it." : "",
                            HtmlUtils.htmlEscape(base + suggestion));
        }
        return """
                <p>Check the URL against your controller mappings. For a static file, check this directory:</p>
                <div class="evidence"><code>src/main/resources/static/</code></div>
                """;
    }

    private static final String WELCOME = """
            <p>There’s no home page at <code>/</code>. That’s normal for an API.
            To add one, create a static file or map a controller.</p>
            <div class="evidence">
              <code><span>File</span> src/main/<wbr>resources/<wbr>static/<wbr>index.html</code>
              <code><span>Route</span> <strong>GET</strong> /</code>
            </div>
            """;

    private static boolean acceptsHtml(String accept) {
        try {
            return MediaType.parseMediaTypes(accept).stream()
                    .anyMatch(type -> MediaType.TEXT_HTML.equalsTypeAndSubtype(type) && type.getQualityValue() > 0);
        } catch (InvalidMediaTypeException invalid) {
            // Leave negotiation and its error response to Spring.
            return false;
        }
    }

    private boolean reserved(String path) {
        return BootUiInternalMount.covers(path)
                || BootUiMounts.contains(path, properties.getPath(), properties.getApiPath());
    }

    private void link(StringBuilder links, String panel, String label) {
        link(links, panel, label, "");
    }

    private void link(StringBuilder links, String panel, String label, String query) {
        if (properties.isPanelEnabled(panel)) {
            links.append("<a href=\"")
                    .append(console)
                    .append(panel)
                    .append(query)
                    .append("\">")
                    .append(label)
                    .append("</a>");
        }
    }

    // Only suggest a unique one-character typo. Never copy a path variable from the request into the page or URL.
    private String suggestion(String path) {
        if (path.length() > 256) return null;
        String[] parts = path.split("/", -1);
        String match = null;
        for (String route : routes) {
            String[] pattern = route.split("/", -1);
            if (parts.length != pattern.length) continue;
            int edits = 0;
            for (int i = 0; i < parts.length && edits <= 1; i++) {
                if (pattern[i].startsWith("{") && !parts[i].isEmpty()) continue;
                if (!pattern[i].equals(parts[i])) edits += oneEdit(pattern[i], parts[i]) ? 1 : 2;
            }
            if (edits == 0 || edits == 1 && match != null) return null;
            if (edits == 1) match = route;
        }
        return match;
    }

    private static boolean oneEdit(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 1) return false;
        int i = 0;
        while (i < Math.min(a.length(), b.length()) && a.charAt(i) == b.charAt(i)) i++;
        return a.substring(a.length() < b.length() ? i : i + 1)
                .equals(b.substring(b.length() < a.length() ? i : i + 1));
    }

    // Error documents must work without the console bundle, scripts or any subresource requests.
    private static final String HTML = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <title>%d · %s | BootUI</title>
              <style>%s</style>
            </head>
            <body class="%s">
              <main>
                <header>
                  <svg aria-hidden="true" width="40" height="40" viewBox="0 0 40 40" fill="none">
                    <rect width="40" height="40" rx="13" fill="#198754"/>
                    <path d="M10 18H28L26 27Q25 30 22 30H16Q13 30 12 27Z" fill="white"/>
                    <path d="M26 20C34 18 33 28 25 26M15 15C17 12 13 12 15 9M19 15C21 12 17 12 19 9M23 15C25 12 21 12 23 9"
                          stroke="white" stroke-width="1.8" stroke-linecap="round"/>
                  </svg>
                  <div>BootUI<small>Local developer console</small></div>
                  <a href="%s">Open BootUI
                    <svg aria-hidden="true" width="17" height="17" viewBox="0 0 16 16" fill="none">
                      <path d="M2 8H14M9 3L14 8 9 13" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/>
                    </svg>
                  </a>
                </header>
                <article>
                  %s
                  <h1><code>%d</code> %s</h1>
                  %s
                  %s
                </article>
              </main>
            </body>
            </html>
            """;

    private static final String STYLE = """
            :root {
              color-scheme: light dark;
              --field: linear-gradient(135deg, #f6fbf8, #eef6ff 46%, #f7f4ff);
              --panel: #ffffffed; --ink: #152033; --muted: #56667b; --line: #0f172a1a;
              --green: #146c43; --blue: #0a53be; --red: #b02a37; --hover: #1987540f;
              --tile: #f8fbff; --edge: #b9ccdf; --wire: #8daac6;
            }
            @media (prefers-color-scheme: dark) {
              :root {
                --field: linear-gradient(135deg, #0d1a12, #0f1929 46%, #100f1a);
                --panel: #1e293bf5; --ink: #e2e8f0; --muted: #b2c0d4; --line: #ffffff24;
                --green: #6ee7ad; --blue: #93c5fd; --red: #fda4af; --hover: #34d06815;
                --tile: #283953; --edge: #506887; --wire: #6b87a7;
              }
            }
            * { box-sizing: border-box }
            body {
              margin: 0; min-height: 100vh; min-height: 100svh; display: grid; place-items: center;
              padding: 2rem 1rem; color: var(--ink); background: var(--field); --signal: var(--blue);
              font: 1rem/1.55 system-ui, -apple-system, 'Segoe UI', sans-serif;
            }
            .welcome { --signal: var(--green) }
            .failure { --signal: var(--red) }
            main { width: min(100%, 48rem); min-width: 0; overflow-wrap: anywhere }
            header, nav, a { display: flex; align-items: center }
            header { gap: .75rem; padding: 0 .25rem 1.25rem; font: 800 1.1rem/1.3 system-ui }
            small { display: block; margin-top: .1rem; font-size: .85rem; font-weight: 450; color: var(--muted) }
            article {
              padding: clamp(1.4rem, 5vw, 2.75rem); border: 1px solid var(--line); border-radius: 1.25rem;
              background: var(--panel); box-shadow: 0 1.2rem 3rem #0f172a12, 0 .25rem .75rem #0f172a05;
            }
            h1 { margin: 0; font-size: clamp(1.5rem, 4vw, 2.1rem); font-weight: 800; line-height: 1.18;
                 letter-spacing: -.025em; text-wrap: balance }
            code { font-family: SFMono-Regular, Menlo, Monaco, Consolas, monospace }
            h1 code { color: var(--signal); font-size: .84em; font-weight: 650; letter-spacing: -.04em; margin-right: .2em }
            p { color: var(--muted); margin: .9rem 0 1.5rem; max-width: 46ch; text-wrap: pretty }
            .stack { float: right; width: 30%; margin: -1.1rem -.65rem .5rem 1rem; color: var(--signal) }
            .stack .symbol { display: none }
            .welcome .check, .missing .route, .failure .pulse { display: inline }
            .evidence {
              clear: both; background: #111827; color: #f1f5f9; border-radius: .75rem;
              padding: 1rem 1.25rem; font-size: .94rem; line-height: 1.65;
            }
            .evidence code { display: block; text-wrap: pretty }
            .evidence code + code { margin-top: .35rem }
            .evidence span { color: #a3b1c6 }
            .welcome .evidence code { padding-left: 6ch; text-indent: -6ch }
            .welcome .evidence span { display: inline-block; min-width: 5ch; text-indent: 0 }
            strong { color: #6ee7ad }
            .failure strong { color: #fda4af }
            nav { gap: .75rem; margin-top: 1.6rem; flex-wrap: wrap }
            a { min-height: 2.75rem; gap: .55rem; justify-content: center; border-radius: .75rem;
                color: var(--green); font-size: .94rem; font-weight: 650; text-decoration: none }
            header a { margin-left: auto }
            header a:hover { text-decoration: underline; text-underline-offset: .25em }
            nav a { padding: .55rem 1.1rem; border: 1px solid var(--line); color: var(--ink) }
            nav a:hover { background: var(--hover); border-color: var(--green) }
            nav a:first-child { background: #198754; color: white; border-color: transparent }
            nav a:first-child:hover, nav a:first-child:active { background: #146c43 }
            a:focus-visible { outline: 3px solid var(--blue); outline-offset: 4px }
            @media (max-width: 38rem) {
              .stack { width: 8.5rem; margin: -.6rem auto .65rem; float: none; display: block }
              .evidence { font-size: .86rem; padding: .9rem }
              header { padding-bottom: 1rem }
              small { display: none }
            }
            @media (max-width: 26rem) { nav a { width: 100% } }
            """;

    private static final String ILLUSTRATION = """
            <svg class="stack" viewBox="0 0 240 170" aria-hidden="true" fill="none" stroke-linejoin="round" stroke-linecap="round">
              <defs>
                <pattern id="dots" width="16" height="16" patternUnits="userSpaceOnUse">
                  <circle cx="4" cy="4" r="1" fill="var(--edge)"/>
                  <circle cx="12" cy="12" r="1" fill="var(--edge)"/>
                </pattern>
                <g id="layer" stroke="var(--edge)" stroke-width="1.4">
                  <path fill="var(--tile)" d="M54 49V60Q54 64 60 67L112 93Q120 97 128 93L180 67Q186 64 186 60V49"/>
                  <path fill="var(--edge)" opacity=".3" stroke="none" d="M120 84V95L181 65Q186 63 186 60V49Z"/>
                  <path fill="var(--tile)" d="M60 43L112 17Q120 13 128 17L180 43Q192 49 180 55L128 81Q120 85 112 81L60 55Q48 49 60 43Z"/>
                  <path stroke="currentColor" stroke-width="3" d="M66 64l1 .5m6 3 1 .5"/>
                </g>
              </defs>
              <rect x="4" y="18" width="232" height="138" fill="url(#dots)" opacity=".6"/>
              <g stroke="var(--wire)" stroke-width="1.5" fill="var(--tile)">
                <path fill="none" d="M92 87L40 61 15 74M167 77L211 55V35M85 110L37 134M159 112L197 131 224 117"/>
                <circle cx="15" cy="74" r="4"/><circle cx="211" cy="35" r="4"/>
                <circle cx="37" cy="134" r="4"/><circle cx="224" cy="117" r="4"/>
              </g>
              <path fill="var(--wire)" opacity=".18" d="M47 117L120 80 193 117 120 154Z"/>
              <use href="#layer" y="50"/><use href="#layer" y="25"/><use href="#layer"/>
              <g transform="translate(120 49)" stroke="currentColor" stroke-width="4.5">
                <path class="symbol check" d="M-20 0L-7 10 19-10"/>
                <path class="symbol pulse" d="M-27 1H-12L-5-13 4 13 11 1H27"/>
                <g class="symbol route" transform="matrix(1 .5 -1 .5 0 0)">
                  <path d="M-14 10V-4Q-14-13-5-13H9M-14 3H1Q13 3 13 13"/>
                  <circle cx="-14" cy="14" r="4" fill="var(--tile)"/>
                  <path d="M10-19L16-13 10-7M9 11L17 19M17 11L9 19"/>
                </g>
              </g>
            </svg>
            """;
}
