package io.github.jdubois.bootui.cli.ci;

import io.github.jdubois.bootui.client.BootUiClientException;
import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.client.JsonWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Dependency-free SARIF 2.1.0 exporter for {@code bootui ci} assessment bundles and active {@code pentest-agent}
 * verified findings (mapping {@code proofChain} steps into SARIF {@code codeFlows}).
 */
public final class SarifExporter {

    private static final String SARIF_SCHEMA =
            "https://schemastore.azurewebsites.net/schemas/json/sarif-2.1.0-rtm.5.json";

    private SarifExporter() {}

    public static JsonValue fromCiBundle(JsonValue bundle, String bootUiVersion) {
        if (bundle == null || !bundle.isObject()) {
            throw new BootUiClientException("Invalid CI bundle: expected a JSON object.");
        }
        String bundleStatus = bundle.get("status").asString("");
        if ("NOT_ASSESSED".equalsIgnoreCase(bundleStatus)) {
            throw new BootUiClientException("Refusing to export SARIF from a NOT_ASSESSED CI bundle.");
        }
        JsonValue advisors = bundle.get("advisors");
        if (!advisors.isArray()) {
            throw new BootUiClientException("Invalid CI bundle: missing 'advisors' array.");
        }

        Map<String, JsonValue> rulesById = new LinkedHashMap<>();
        List<JsonValue> results = new ArrayList<>();

        for (JsonValue advisor : advisors.values()) {
            String advisorName =
                    advisor.get("name").asString(advisor.get("advisor").asString("bootui"));
            JsonValue findings = advisor.get("findings");
            if (!findings.isArray()) {
                continue;
            }
            for (JsonValue finding : findings.values()) {
                String ruleId = finding.get("ruleId").asString(finding.get("id").asString("BOOTUI-RULE"));
                String severity = finding.get("severity").asString("MEDIUM");
                String title = finding.get("name").asString(finding.get("title").asString(ruleId));
                rulesById.putIfAbsent(ruleId, buildRule(ruleId, title, advisorName, severity, null));

                JsonValue details = finding.get("details");
                if (details.isArray() && details.size() > 0) {
                    for (JsonValue detail : details.values()) {
                        String msg = detail.isObject() ? detail.get("text").asString(title) : detail.asString(title);
                        results.add(buildResult(ruleId, severity, msg, advisorName, List.of()));
                    }
                } else {
                    results.add(buildResult(ruleId, severity, title, advisorName, List.of()));
                }
            }
        }
        return wrapSarif(bootUiVersion, List.copyOf(rulesById.values()), results);
    }

    public static JsonValue fromPentestFindings(List<JsonValue> verifiedFindings, String bootUiVersion) {
        Map<String, JsonValue> rulesById = new LinkedHashMap<>();
        List<JsonValue> results = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();

        for (JsonValue f : verifiedFindings) {
            String id = f.get("id").asString("PVF-UNKNOWN");
            if (!seenIds.add(id)) {
                continue;
            }
            String retest = f.get("retestStatus").asString("VERIFIED");
            if ("RESOLVED".equalsIgnoreCase(retest)) {
                continue;
            }
            String cwe = f.get("cwe").asString(null);
            String severity = f.get("severity").asString("HIGH");
            String title = f.get("title").asString(id);
            String route = f.get("routePattern").asString(f.get("probePath").asString("/"));
            String handler = f.get("handler").asString("");
            String recommendation = f.get("recommendation").asString("");

            rulesById.putIfAbsent(id, buildRule(id, title, recommendation, severity, cwe));

            List<JsonValue> threadLocations = new ArrayList<>();
            JsonValue proofChain = f.get("proofChain");
            if (proofChain.isArray()) {
                for (JsonValue step : proofChain.values()) {
                    String stage = step.get("stage").asString("STEP");
                    String summary = step.get("summary").asString("");
                    String evidence = step.get("evidence").asString("");
                    threadLocations.add(buildThreadFlowLocation(
                            stage + ": " + summary + (evidence.isEmpty() ? "" : " [" + evidence + "]"),
                            sanitizeArtifactUri(route)));
                }
            }
            String locationUri = sanitizeArtifactUri(handler.isBlank() ? route : handler);
            results.add(buildResult(
                    id,
                    severity,
                    title + " on " + f.get("method").asString("GET") + " " + route,
                    locationUri,
                    threadLocations));
        }

        return wrapSarif(bootUiVersion, List.copyOf(rulesById.values()), results);
    }

    public static void write(Path output, JsonValue sarifDocument) throws IOException {
        Path normalized = output.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new IOException("Refusing to write SARIF through symbolic link: " + normalized);
        }
        Path parent = normalized.getParent();
        if (parent != null) {
            if (Files.isSymbolicLink(parent)) {
                throw new IOException("Refusing to write SARIF into symbolic-link directory: " + parent);
            }
            Files.createDirectories(parent);
        }
        byte[] bytes = (JsonWriter.pretty(sarifDocument) + System.lineSeparator()).getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = Files.newOutputStream(
                normalized,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) {
            out.write(bytes);
        }
    }

    private static String sanitizeArtifactUri(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        return raw.trim().replace(" ", "%20").replace("#", "%23");
    }

    private static JsonValue wrapSarif(String version, List<JsonValue> rules, List<JsonValue> results) {
        Map<String, JsonValue> driver = new LinkedHashMap<>();
        driver.put("name", JsonValue.of("BootUI"));
        driver.put("version", JsonValue.of(version == null || version.isBlank() ? "dev" : version));
        driver.put("informationUri", JsonValue.of("https://github.com/jdubois/boot-ui"));
        driver.put("rules", JsonValue.array(rules));

        Map<String, JsonValue> tool = new LinkedHashMap<>();
        tool.put("driver", JsonValue.object(driver));

        Map<String, JsonValue> run = new LinkedHashMap<>();
        run.put("tool", JsonValue.object(tool));
        run.put("results", JsonValue.array(results));

        Map<String, JsonValue> root = new LinkedHashMap<>();
        root.put("$schema", JsonValue.of(SARIF_SCHEMA));
        root.put("version", JsonValue.of("2.1.0"));
        root.put("runs", JsonValue.array(List.of(JsonValue.object(run))));
        return JsonValue.object(root);
    }

    private static JsonValue buildRule(String id, String title, String helpText, String severity, String cwe) {
        Map<String, JsonValue> rule = new LinkedHashMap<>();
        rule.put("id", JsonValue.of(id));
        rule.put("shortDescription", JsonValue.object(Map.of("text", JsonValue.of(title))));
        if (helpText != null && !helpText.isBlank()) {
            rule.put("help", JsonValue.object(Map.of("text", JsonValue.of(helpText))));
        }
        rule.put("defaultConfiguration", JsonValue.object(Map.of("level", JsonValue.of(sarifLevel(severity)))));
        if (cwe != null && !cwe.isBlank()) {
            rule.put(
                    "properties",
                    JsonValue.object(
                            Map.of("tags", JsonValue.array(List.of(JsonValue.of("security"), JsonValue.of(cwe))))));
        }
        return JsonValue.object(rule);
    }

    private static JsonValue buildResult(
            String ruleId,
            String severity,
            String messageText,
            String artifactUri,
            List<JsonValue> threadFlowLocations) {
        Map<String, JsonValue> result = new LinkedHashMap<>();
        result.put("ruleId", JsonValue.of(ruleId));
        result.put("level", JsonValue.of(sarifLevel(severity)));
        result.put("message", JsonValue.object(Map.of("text", JsonValue.of(messageText))));
        result.put(
                "locations",
                JsonValue.array(List.of(JsonValue.object(Map.of(
                        "physicalLocation",
                        JsonValue.object(Map.of(
                                "artifactLocation",
                                JsonValue.object(Map.of(
                                        "uri",
                                        JsonValue.of(
                                                artifactUri == null || artifactUri.isBlank()
                                                        ? "application"
                                                        : artifactUri))))))))));
        if (!threadFlowLocations.isEmpty()) {
            Map<String, JsonValue> threadFlow = Map.of("locations", JsonValue.array(threadFlowLocations));
            Map<String, JsonValue> codeFlow =
                    Map.of("threadFlows", JsonValue.array(List.of(JsonValue.object(threadFlow))));
            result.put("codeFlows", JsonValue.array(List.of(JsonValue.object(codeFlow))));
        }
        return JsonValue.object(result);
    }

    private static JsonValue buildThreadFlowLocation(String message, String uri) {
        Map<String, JsonValue> physical =
                Map.of("artifactLocation", JsonValue.object(Map.of("uri", JsonValue.of(uri == null ? "/" : uri))));
        Map<String, JsonValue> loc = new LinkedHashMap<>();
        loc.put("physicalLocation", JsonValue.object(physical));
        loc.put("message", JsonValue.object(Map.of("text", JsonValue.of(message))));
        return JsonValue.object(Map.of("location", JsonValue.object(loc)));
    }

    public static String sarifLevel(String severity) {
        if (severity == null) {
            return "warning";
        }
        return switch (severity.trim().toUpperCase(Locale.ROOT)) {
            case "CRITICAL", "HIGH" -> "error";
            case "MEDIUM" -> "warning";
            default -> "note";
        };
    }
}
