package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.engine.web.BoundedBodyReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shared FIRST.org EPSS enrichment stage that annotates CVE-aliased vulnerabilities from any
 * {@link io.github.jdubois.bootui.spi.VulnerabilityProvider} without discarding findings when EPSS fails.
 */
public final class EpssEnricher {

    private static final int MAX_EPSS_PAGES = 20;

    public record Result(List<DependencyDto> dependencies, String message) {}

    private final HttpClient httpClient;
    private final URI baseUri;
    private final Duration requestTimeout;

    public EpssEnricher(HttpClient httpClient, URI baseUri, Duration requestTimeout) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.baseUri = Objects.requireNonNull(baseUri, "baseUri");
        this.requestTimeout = requestTimeout == null ? ScanDeadline.DEFAULT_REQUEST_TIMEOUT : requestTimeout;
    }

    public Result enrich(List<DependencyDto> dependencies, boolean enabled, ScanDeadline deadline) {
        if (!enabled) {
            return new Result(dependencies, "");
        }
        List<String> cveIds = DependencyReports.cveAliases(dependencies);
        if (cveIds.isEmpty()) {
            return new Result(dependencies, "");
        }
        Map<String, EpssScore> scores = new LinkedHashMap<>();
        boolean failed = false;
        for (List<String> chunk : DependencyReports.epssCveChunks(cveIds)) {
            if (deadline.checkExpired()) {
                failed = true;
                break;
            }
            try {
                fetchChunk(chunk, scores, deadline);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                failed = true;
                break;
            } catch (IOException | VexJson.SyntaxException | IllegalArgumentException ex) {
                failed = true;
                break;
            }
        }
        String message = " EPSS: " + scores.size() + " of " + cveIds.size() + " requested CVEs have scores; "
                + (failed ? "enrichment was incomplete or unavailable." : "remaining CVEs have no available data.");
        return new Result(DependencyReports.applyEpssScores(dependencies, scores), message);
    }

    private void fetchChunk(List<String> cveIds, Map<String, EpssScore> scores, ScanDeadline deadline)
            throws IOException, VexJson.SyntaxException, InterruptedException {
        Set<String> requested = new LinkedHashSet<>(cveIds);
        Set<String> seen = new LinkedHashSet<>();
        int offset = 0;
        Integer expectedTotal = null;
        for (int page = 0; page < Math.min(MAX_EPSS_PAGES, cveIds.size()); page++) {
            Map<String, Object> root = fetchPage(cveIds, offset, deadline);
            List<?> data = (List<?>) root.get("data");
            boolean invalid = false;
            for (Object rawEntry : data) {
                Map<String, Object> entry = asObjectOrNull(rawEntry);
                String cve = DependencyReports.canonicalCveId(text(entry, "cve"));
                Double probability = parseDouble(text(entry, "epss"));
                Double percentile = parseDouble(text(entry, "percentile"));
                if (cve == null
                        || !requested.contains(cve)
                        || !seen.add(cve)
                        || !validProbability(probability)
                        || !validProbability(percentile)) {
                    invalid = true;
                } else {
                    scores.put(cve, new EpssScore(probability, percentile));
                }
            }
            if (invalid) {
                throw new IOException("EPSS returned invalid, duplicate or unrequested score rows");
            }
            if (!root.containsKey("total") && !root.containsKey("offset") && !root.containsKey("limit")) {
                if (expectedTotal != null) {
                    throw new IOException("EPSS continuation omitted pagination metadata");
                }
                return;
            }
            int total = epssInteger(root, "total");
            int returnedOffset = epssInteger(root, "offset");
            int limit = epssInteger(root, "limit");
            if (total > requested.size()
                    || returnedOffset != offset
                    || limit < 1
                    || limit > requested.size()
                    || data.size() > limit
                    || offset + data.size() > total
                    || (expectedTotal != null && total != expectedTotal)) {
                throw new IOException("EPSS returned inconsistent pagination metadata");
            }
            expectedTotal = total;
            offset += data.size();
            if (offset == total) {
                return;
            }
            if (data.isEmpty()) {
                throw new IOException("EPSS pagination made no progress");
            }
        }
        throw new IOException("EPSS pagination exceeded its safety bound");
    }

    private Map<String, Object> fetchPage(List<String> cveIds, int offset, ScanDeadline deadline)
            throws IOException, VexJson.SyntaxException, InterruptedException {
        String query = "cve=" + String.join(",", cveIds) + "&limit=" + cveIds.size() + "&offset=" + offset;
        ScanDeadline.RequestBudget budget = deadline.requestBudget(requestTimeout);
        HttpRequest request = HttpRequest.newBuilder(ScanDeadline.resolvePath(baseUri, "/data/v1/epss?" + query))
                .timeout(budget.timeout())
                .GET()
                .build();
        HttpResponse<String> response = deadline.sendBounded(
                httpClient, request, BoundedBodyReader.strictBodyHandler(BoundedBodyReader.OSV_EPSS_MAX_BYTES), budget);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("EPSS query returned HTTP " + response.statusCode());
        }
        Map<String, Object> root = asObjectOrNull(VexJson.parseLenient(response.body()));
        if (root == null || !(root.get("data") instanceof List<?>)) {
            throw new IOException("EPSS response did not contain a data array");
        }
        return root;
    }

    private static int epssInteger(Map<String, Object> root, String field) throws IOException {
        Object value = root.get(field);
        if (!(value instanceof VexJson.JsonNumber number)) {
            throw new IOException("EPSS returned invalid " + field + " metadata");
        }
        String raw = number.text();
        if (raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) {
            throw new IOException("EPSS returned invalid " + field + " metadata");
        }
        try {
            int parsed = Integer.parseInt(raw);
            if (parsed < 0) {
                throw new IOException("EPSS returned invalid " + field + " metadata");
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IOException("EPSS returned invalid " + field + " metadata", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObjectOrNull(Object raw) {
        return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static String text(Map<String, Object> node, String fieldName) {
        if (node == null) {
            return null;
        }
        Object value = node.get(fieldName);
        return value instanceof String str && !str.isBlank() ? str : null;
    }

    private static Double parseDouble(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Double.parseDouble(value);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean validProbability(Double value) {
        return value != null && Double.isFinite(value) && value >= 0.0d && value <= 1.0d;
    }
}
