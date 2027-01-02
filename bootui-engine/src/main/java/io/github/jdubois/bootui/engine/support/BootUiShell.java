package io.github.jdubois.bootui.engine.support;

import java.util.regex.Pattern;

/** Mount metadata for the shared SPA, including bare mount URLs that must not redirect. */
public final class BootUiShell {
    public static final String INDEX_LOCATION = "META-INF/resources/bootui/index.html";

    private static final Pattern HEAD_OPEN = Pattern.compile("(?i)<head[^>]*>");
    private static final Pattern EXISTING_BASE = Pattern.compile("(?i)<base\\b");
    private static final Pattern EXISTING_API_PATH =
            Pattern.compile("(?i)<meta\\b[^>]*\\bname=[\"']bootui-api-path[\"']");
    private static final Pattern EXISTING_APPLICATION_PATH =
            Pattern.compile("(?i)<meta\\b[^>]*\\bname=[\"']bootui-application-path[\"']");

    private BootUiShell() {}

    public static String injectBaseHref(String html, String baseHref) {
        return insert(html, EXISTING_BASE, "<base href=\"" + escapeAttribute(baseHref) + "\" />");
    }

    public static String injectRuntimePaths(String html, String baseHref, String apiPath) {
        return insert(injectBaseHref(html, baseHref), EXISTING_API_PATH, meta("bootui-api-path", apiPath));
    }

    public static String injectRuntimePaths(String html, String baseHref, String apiPath, String applicationPath) {
        return insert(
                injectRuntimePaths(html, baseHref, apiPath),
                EXISTING_APPLICATION_PATH,
                meta("bootui-application-path", applicationPath));
    }

    private static String meta(String name, String path) {
        return "<meta content=\"" + escapeAttribute(path) + "\" name=\"" + name + "\" />";
    }

    private static String insert(String html, Pattern existing, String tag) {
        var head = HEAD_OPEN.matcher(html);
        if (!head.find() || existing.matcher(html).find()) return html;
        return html.substring(0, head.end()) + "\n    " + tag + html.substring(head.end());
    }

    private static String escapeAttribute(String value) {
        return value.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
