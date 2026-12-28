package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.autoconfigure.BootUiProperties;
import io.github.jdubois.bootui.engine.support.BootUiShell;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.util.StreamUtils;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the BootUI single-page application at {@code /bootui} and {@code /bootui/}.
 *
 * <p>The compiled Vue assets ship inside {@code bootui-ui} at
 * {@code META-INF/resources/bootui/} (Spring Boot serves the static files automatically;
 * see {@link BootUiStaticResourceConfigurer}). The generated {@code index.html} references its
 * assets relatively (e.g. {@code ./assets/index-*.js}). The controller injects both the document base
 * and the configured API base at request time so the SPA keeps working under a host
 * {@code server.servlet.context-path} without baking an absolute path at build time (see #332).</p>
 *
 * <p>Those relative URLs only resolve correctly when the document's base URL ends in
 * {@code /bootui/}. Rather than answer {@code GET /bootui} with a {@code 302 -> /bootui/}, this
 * controller serves the SPA shell for <em>both</em> {@code /bootui} and {@code /bootui/} and injects
 * a {@code <base href="{contextPath}/bootui/">} tag so assets, API calls, and chunk loading resolve
 * regardless of whether the request URL carries a trailing slash. Removing the redirect makes BootUI
 * immune to host applications (or proxies) that strip trailing slashes, which previously turned the
 * {@code /bootui -> /bootui/} redirect into an infinite loop (#456).</p>
 */
@Controller
public class BootUiIndexController {

    // Public: reused verbatim by the reactive (WebFlux) sibling ReactiveBootUiIndexController in the
    // ...autoconfigure.reactive package, so its well-tested SPA-shell HTML rewriting is not duplicated.
    public static final String INDEX_LOCATION = BootUiShell.INDEX_LOCATION;

    private final BootUiProperties properties;

    private final Resource indexResource;

    private volatile String cachedTemplate;

    @Autowired
    public BootUiIndexController(BootUiProperties properties) {
        this(properties, new ClassPathResource(INDEX_LOCATION));
    }

    BootUiIndexController(BootUiProperties properties, Resource indexResource) {
        this.properties = properties;
        this.indexResource = indexResource;
    }

    @GetMapping({"${bootui.path:/bootui}", "${bootui.path:/bootui}/"})
    public void spaIndex(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Include the servlet context path so the SPA's relative assets/API resolve when the host app
        // sets server.servlet.context-path (e.g. /api/bootui/ instead of /bootui/). See #332.
        String contextPath = request.getContextPath() + properties.runServletPrefix();
        String baseHref = contextPath + properties.getPath() + "/";
        String apiPath = contextPath + properties.getApiPath();
        String applicationPath = contextPath.isEmpty() ? "/" : contextPath + "/";
        String html = injectRuntimePaths(template(), baseHref, apiPath, applicationPath);
        response.setContentType(MediaType.TEXT_HTML_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(html);
    }

    private String template() {
        String html = cachedTemplate;
        if (html == null) {
            html = readTemplate();
            cachedTemplate = html;
        }
        return html;
    }

    private String readTemplate() {
        try (var in = indexResource.getInputStream()) {
            return StreamUtils.copyToString(in, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Unable to read BootUI index.html from " + INDEX_LOCATION, ex);
        }
    }

    /**
     * Inserts a {@code <base href>} as the first child of {@code <head>} so it precedes every relative
     * asset/API URL in the document. Returns the markup unchanged when it already declares a
     * {@code <base>} tag or has no {@code <head>}.
     *
     * <p>Public: reused verbatim by {@code ReactiveBootUiIndexController} (the WebFlux sibling of this
     * controller), so the two adapters cannot diverge in how they rewrite the shared SPA shell.</p>
     */
    public static String injectBaseHref(String html, String baseHref) {
        return BootUiShell.injectBaseHref(html, baseHref);
    }

    /**
     * Injects the document base plus the application-root-aware API and host-application paths consumed
     * by the shared SPA.
     */
    public static String injectRuntimePaths(String html, String baseHref, String apiPath, String applicationPath) {
        return BootUiShell.injectRuntimePaths(html, baseHref, apiPath, applicationPath);
    }

    /**
     * Preserves the original shell-rewriting contract for callers that do not supply the host
     * application path.
     *
     * @deprecated use {@link #injectRuntimePaths(String, String, String, String)} so the shared SPA can
     *     link back to the host application root
     */
    @Deprecated(since = "1.12.0", forRemoval = false)
    public static String injectRuntimePaths(String html, String baseHref, String apiPath) {
        return BootUiShell.injectRuntimePaths(html, baseHref, apiPath);
    }
}
