package io.github.jdubois.bootui.engine.vulnerabilities;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Parses Maven coordinates out of a <a href="https://github.com/package-url/purl-spec">package URL</a>.
 *
 * <p>A CycloneDX SBOM identifies every component by {@code purl}, and for the Maven ecosystem that is
 * {@code pkg:maven/<groupId>/<artifactId>@<version>} with an optional {@code repository_url} qualifier &mdash;
 * the {@code groupId} that no JAR manifest header carries, plus optional repository provenance for OSV
 * {@code Maven:<repository-url>} ecosystems. That makes an application's embedded SBOM the only local source
 * able to identify the many artifacts published without {@code META-INF/maven/.../pom.properties}.</p>
 *
 * <p>Parsing lives in the engine so every adapter that can read an SBOM applies the same rules; reading the
 * JSON itself stays in the adapters, which own a JSON library (the engine deliberately does not).</p>
 */
public final class PackageUrls {

    private static final String MAVEN_PREFIX = "pkg:maven/";

    private static final Set<String> MAVEN_CENTRAL_URLS = Set.of(
            "https://repo.maven.apache.org/maven2",
            "http://repo.maven.apache.org/maven2",
            "https://repo1.maven.org/maven2",
            "http://repo1.maven.org/maven2",
            "https://repo.maven.apache.org",
            "http://repo.maven.apache.org",
            "https://repo1.maven.org",
            "http://repo1.maven.org");

    private PackageUrls() {}

    /**
     * Parses a Maven package URL into its coordinates.
     *
     * <p>Per the purl specification the type is case-insensitive, the optional {@code #subpath} and
     * non-provenance qualifiers (such as {@code classifier} or {@code type}) are ignored here, an optional
     * valid {@code repository_url} qualifier is preserved on {@link MavenCoordinates#repositoryUrl()}, and
     * percent-encoded characters are decoded. Any purl of another type, or one missing a namespace, name, or
     * version, yields {@code null} rather than a half-populated coordinate.
     *
     * @param purl the package URL, possibly {@code null}
     * @return the coordinates, or {@code null} when {@code purl} is not a complete Maven package URL
     */
    public static MavenCoordinates mavenCoordinates(String purl) {
        if (purl == null) {
            return null;
        }
        String value = purl.trim();
        if (value.length() <= MAVEN_PREFIX.length()
                || !value.regionMatches(true, 0, MAVEN_PREFIX, 0, MAVEN_PREFIX.length())) {
            return null;
        }
        value = stripAfter(value.substring(MAVEN_PREFIX.length()), '#');
        int queryIndex = value.indexOf('?');
        String rawQualifiers = queryIndex < 0 ? null : value.substring(queryIndex + 1);
        value = queryIndex < 0 ? value : value.substring(0, queryIndex);

        int at = value.lastIndexOf('@');
        if (at <= 0 || at == value.length() - 1) {
            return null;
        }
        String version = decode(value.substring(at + 1));
        String path = value.substring(0, at);

        int lastSlash = path.lastIndexOf('/');
        if (lastSlash <= 0 || lastSlash == path.length() - 1) {
            return null;
        }
        // A Maven namespace is a single segment, but decode defensively rather than assume it.
        String groupId = decode(path.substring(0, lastSlash).replace('/', '.'));
        String artifactId = decode(path.substring(lastSlash + 1));
        if (!validCoordinateSegment(groupId) || !validCoordinateSegment(artifactId) || !validVersion(version)) {
            return null;
        }
        return new MavenCoordinates(groupId, artifactId, version, extractRepositoryUrl(rawQualifiers));
    }

    /**
     * Normalizes an HTTP(S) Maven repository URL for provenance comparison (lowercase scheme and host,
     * default port omitted, trailing slashes stripped), returning {@code null} if {@code url} is blank,
     * contains credentials/query/fragment/whitespace, or is not a valid HTTP(S) URL.
     */
    public static String normalizeRepositoryUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        if (trimmed.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            return null;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || host == null
                || host.isBlank()
                || uri.getUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            return null;
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        int port = uri.getPort();
        if ((port == 80 && "http".equals(normalizedScheme)) || (port == 443 && "https".equals(normalizedScheme))) {
            port = -1;
        }
        String rawPath = uri.getRawPath();
        String path = rawPath == null ? "" : rawPath;
        while (path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        if ("/".equals(path)) {
            path = "";
        }
        return normalizedScheme + "://" + normalizedHost + (port > 0 ? ":" + port : "") + path;
    }

    /** Whether {@code url} (raw or normalized) names the canonical Maven Central repository. */
    public static boolean isMavenCentralUrl(String url) {
        String normalized = normalizeRepositoryUrl(url);
        return normalized != null && MAVEN_CENTRAL_URLS.contains(normalized);
    }

    private static String extractRepositoryUrl(String rawQualifiers) {
        if (rawQualifiers == null || rawQualifiers.isEmpty()) {
            return null;
        }
        for (String pair : rawQualifiers.split("&", -1)) {
            int separator = pair.indexOf('=');
            if (separator <= 0 || separator == pair.length() - 1) {
                continue;
            }
            String key = decode(pair.substring(0, separator)).toLowerCase(Locale.ROOT);
            if ("repository_url".equals(key)) {
                String candidate = decode(pair.substring(separator + 1));
                return normalizeRepositoryUrl(candidate) != null ? candidate : null;
            }
        }
        return null;
    }

    private static boolean validCoordinateSegment(String value) {
        return !value.isEmpty()
                && !value.startsWith(".")
                && !value.endsWith(".")
                && !value.contains("..")
                && value.indexOf(':') < 0
                && value.indexOf('/') < 0
                && value.chars().noneMatch(Character::isWhitespace);
    }

    private static boolean validVersion(String value) {
        return !value.isEmpty() && value.chars().noneMatch(Character::isWhitespace);
    }

    private static String stripAfter(String value, char delimiter) {
        int index = value.indexOf(delimiter);
        return index < 0 ? value : value.substring(0, index);
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8)
                    .trim();
        } catch (IllegalArgumentException ex) {
            // Malformed percent-encoding: keep the raw text rather than dropping the component entirely.
            return value.trim();
        }
    }

    /** A resolved {@code groupId:artifactId:version} triple with optional PURL {@code repository_url} provenance. */
    public record MavenCoordinates(String groupId, String artifactId, String version, String repositoryUrl) {

        public MavenCoordinates {
            repositoryUrl = normalizeRepositoryUrl(repositoryUrl) == null ? null : repositoryUrl.trim();
        }

        public MavenCoordinates(String groupId, String artifactId, String version) {
            this(groupId, artifactId, version, null);
        }

        public String packageName() {
            return groupId + ":" + artifactId;
        }
    }
}
