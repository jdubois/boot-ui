package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Reads and writes vulnerability triage decisions as statements of a standalone CycloneDX VEX JSON document.
 *
 * <p>The file is meant to be committed with the project so the team can review and share decisions. BootUI records
 * the Maven package as a CycloneDX component and references its {@code bom-ref} from the vulnerability statement:</p>
 *
 * <pre>
 * {
 *   "components": [{
 *     "type": "library", "bom-ref": "urn:uuid:...", "group": "org.example",
 *     "name": "library", "purl": "pkg:maven/org.example/library"
 *   }],
 *   "vulnerabilities": [{
 *     "id": "GHSA-xxxx-xxxx-xxxx",
 *     "analysis": { "state": "not_affected", "justification": "code_not_reachable" },
 *     "affects": [ { "ref": "urn:uuid:..." } ]
 *   }]
 * }
 * </pre>
 *
 * <p>A decision applies to every version of the package, matching BootUI's version-agnostic dismissal key. BootUI only
 * changes the {@code analysis} state, its justification, and the {@code will_not_fix} response of a managed
 * statement; other fields are preserved when updating it. When needed, BootUI adds a component and updates the managed
 * statement's {@code affects.ref} to a resolvable {@code bom-ref}. Clearing removes a statement only when it has no
 * additional fields that BootUI does not manage. A statement BootUI cannot map exactly, or several statements for the
 * same advisory and package, are neither applied nor overwritten. An unreadable document leaves every finding active
 * and is never rewritten.</p>
 */
public final class CycloneDxVexFile {

    /** The default file name, resolved against the working directory (the project root in development). */
    public static final String DEFAULT_FILE = "bootui-vex.cdx.json";

    static final int MAX_STATEMENTS = 1000;

    static final long MAX_BYTES = 4L * 1024 * 1024;

    private static final System.Logger LOG = System.getLogger(CycloneDxVexFile.class.getName());

    private static final String PURL_PREFIX = "pkg:maven/";

    private final Path file;

    private String lastWarning;

    public CycloneDxVexFile(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    public Path file() {
        return file;
    }

    /**
     * The decisions BootUI can apply. An unreadable document yields none, so every finding stays active; the cause is
     * logged once and reported when the developer next edits a decision.
     */
    public synchronized Map<String, VulnerabilityTriage> decisions() {
        Document document;
        try {
            document = load();
        } catch (Unreadable e) {
            if (!e.getMessage().equals(lastWarning)) {
                lastWarning = e.getMessage();
                LOG.log(System.Logger.Level.WARNING, e.getMessage());
            }
            return Map.of();
        }
        lastWarning = null;
        Statements statements = Statements.of(document.vulnerabilities, componentPurls(document.root));
        Map<String, VulnerabilityTriage> decisions = new LinkedHashMap<>();
        statements.managed.forEach((key, statement) -> {
            if (!statements.conflicting.contains(key)) {
                decisions.put(key, statement.triage);
            }
        });
        return Map.copyOf(decisions);
    }

    /** Records a decision, creating the document when it does not exist yet. */
    public synchronized void set(String key, VulnerabilityTriage triage) {
        VulnerabilityTriage.validateKey(key);
        Objects.requireNonNull(triage, "triage");
        Document document = loadForWrite();
        Statements statements = Statements.of(document.vulnerabilities, componentPurls(document.root));
        rejectConflict(statements, key);
        Statement existing = statements.managed.get(key);
        int separator = key.indexOf("::");
        String packageName = key.substring(separator + 2);
        String previousRef = existing == null ? null : (String) existing.affected.get("ref");
        String affectedRef = ensureAffectedComponent(document, packageName, previousRef);
        if (existing != null) {
            boolean refChanged = !Objects.equals(previousRef, affectedRef);
            if (existing.triage.equals(triage) && !refChanged) {
                return;
            }
            existing.affected.put("ref", affectedRef);
            writeAnalysis(existing.analysis, triage);
        } else {
            if (statements.managed.size() >= MAX_STATEMENTS) {
                throw new AdvisorViolationException(409, "Too many vulnerability triage decisions: clear some first.");
            }
            document.vulnerabilities.add(newStatement(key, affectedRef, triage));
        }
        save(document);
    }

    /** Removes the decision's statement; a missing document or decision is left untouched. */
    public synchronized boolean clear(String key) {
        VulnerabilityTriage.validateKey(key);
        Document document = loadForWrite();
        Statements statements = Statements.of(document.vulnerabilities, componentPurls(document.root));
        rejectConflict(statements, key);
        Statement existing = statements.managed.get(key);
        if (existing == null) {
            return false;
        }
        Object value = document.vulnerabilities.get(existing.index);
        if (!hasOnlyBootUiFields(value)) {
            throw new AdvisorViolationException(
                    409,
                    "The VEX file " + file
                            + " has fields on this statement that BootUI does not manage; clearing it would remove"
                            + " them, so the file was left unchanged.");
        }
        document.vulnerabilities.remove(existing.index);
        save(document);
        return true;
    }

    private static boolean hasOnlyBootUiFields(Object value) {
        if (!(value instanceof Map<?, ?> statement)
                || statement.size() != 3
                || !statement.containsKey("id")
                || !statement.containsKey("analysis")
                || !statement.containsKey("affects")) {
            return false;
        }
        if (!(statement.get("analysis") instanceof Map<?, ?> analysis)
                || !Set.of("state", "justification", "response").containsAll(analysis.keySet())) {
            return false;
        }
        if (analysis.containsKey("response")
                && !(analysis.get("response") instanceof List<?> responses
                        && responses.equals(List.of(VulnerabilityTriage.WILL_NOT_FIX)))) {
            return false;
        }
        return statement.get("affects") instanceof List<?> affects
                && affects.size() == 1
                && affects.get(0) instanceof Map<?, ?> affected
                && affected.size() == 1
                && affected.containsKey("ref");
    }

    private void rejectConflict(Statements statements, String key) {
        if (statements.conflicting.contains(key)) {
            throw new AdvisorViolationException(
                    409,
                    "The VEX file " + file + " has a statement for this vulnerability that BootUI cannot edit;"
                            + " it was left unchanged.");
        }
    }

    private Document loadForWrite() {
        try {
            return load();
        } catch (Unreadable e) {
            throw new AdvisorViolationException(409, e.getMessage());
        }
    }

    private Document load() throws Unreadable {
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_BYTES) {
                throw unreadable("it is larger than " + (MAX_BYTES / (1024 * 1024)) + " MiB");
            }
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            return Document.create();
        } catch (IOException e) {
            throw unreadable("it could not be read: " + e.getMessage());
        }
        String text;
        try {
            text = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            throw unreadable("it is not UTF-8 text");
        }
        Object parsed;
        try {
            parsed = VexJson.parse(text);
        } catch (VexJson.SyntaxException e) {
            throw unreadable("invalid JSON: " + e.getMessage());
        }
        if (!(parsed instanceof Map<?, ?> map) || !"CycloneDX".equals(map.get("bomFormat"))) {
            throw unreadable("it is not a CycloneDX JSON document");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) map;
        Object components = root.get("components");
        if (components != null && !(components instanceof List<?>)) {
            throw unreadable("its components field is not an array");
        }
        Object vulnerabilities = root.get("vulnerabilities");
        if (vulnerabilities == null) {
            vulnerabilities = new ArrayList<>();
            root.put("vulnerabilities", vulnerabilities);
        } else if (!(vulnerabilities instanceof List<?>)) {
            throw unreadable("its vulnerabilities field is not an array");
        }
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) vulnerabilities;
        return new Document(root, list);
    }

    private Unreadable unreadable(String reason) {
        return new Unreadable("The VEX file " + file + " is not a readable CycloneDX JSON document (" + reason
                + "); BootUI left it unchanged and applies none of its decisions.");
    }

    private void save(Document document) {
        Object version = document.root.get("version");
        if (version instanceof VexJson.JsonNumber number && number.text().matches("[0-9]{1,18}")) {
            document.root.put("version", new VexJson.JsonNumber(Long.toString(Long.parseLong(number.text()) + 1)));
        }
        byte[] serialized = VexJson.write(document.root).getBytes(StandardCharsets.UTF_8);
        if (serialized.length > MAX_BYTES) {
            throw new AdvisorViolationException(
                    409, "The VEX file " + file + " would exceed the 4 MiB limit; BootUI left it unchanged.");
        }
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        Path temporary = null;
        try {
            Files.createDirectories(parent);
            temporary = Files.createTempFile(parent, ".bootui-vex", ".tmp");
            Files.write(temporary, serialized);
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailure) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            temporary = null;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to write the VEX file: " + file, e);
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // The write already failed; the original document is untouched.
                }
            }
        }
    }

    private static Map<String, Object> newStatement(String key, String affectedRef, VulnerabilityTriage triage) {
        int separator = key.indexOf("::");
        Map<String, Object> analysis = new LinkedHashMap<>();
        writeAnalysis(analysis, triage);
        Map<String, Object> affected = new LinkedHashMap<>();
        affected.put("ref", affectedRef);
        Map<String, Object> statement = new LinkedHashMap<>();
        statement.put("id", key.substring(0, separator));
        statement.put("analysis", analysis);
        statement.put("affects", new ArrayList<>(List.of(affected)));
        return statement;
    }

    @SuppressWarnings("unchecked")
    private String ensureAffectedComponent(Document document, String packageName, String preferredRef) {
        int colon = packageName.indexOf(':');
        String group = packageName.substring(0, colon);
        String artifact = packageName.substring(colon + 1);
        String packageUrl = purl(group, artifact);
        Map<String, String> refs = componentPurls(document.root);
        if (preferredRef != null && packageUrl.equals(refs.get(preferredRef))) {
            return preferredRef;
        }
        for (Map.Entry<String, String> entry : refs.entrySet()) {
            if (packageUrl.equals(entry.getValue())) {
                return entry.getKey();
            }
        }

        Object existing = document.root.get("components");
        List<Object> components;
        if (existing == null) {
            components = new ArrayList<>();
            document.root.put("components", components);
        } else if (existing instanceof List<?> list) {
            components = (List<Object>) list;
        } else {
            throw new AdvisorViolationException(
                    409,
                    "The VEX file " + file + " has a components field that is not an array; BootUI left it unchanged.");
        }
        String bomRef = "urn:uuid:" + UUID.randomUUID();
        Map<String, Object> component = new LinkedHashMap<>();
        component.put("type", "library");
        component.put("bom-ref", bomRef);
        component.put("group", group);
        component.put("name", artifact);
        component.put("purl", packageUrl);
        components.add(component);
        return bomRef;
    }

    private static Map<String, String> componentPurls(Map<String, Object> root) {
        Map<String, String> purls = new HashMap<>();
        Set<String> seen = new HashSet<>();
        Set<String> duplicates = new HashSet<>();
        collectComponentPurls(root.get("components"), purls, seen, duplicates);
        collectComponentPurls(root.get("services"), purls, seen, duplicates);
        if (root.get("metadata") instanceof Map<?, ?> metadata) {
            collectComponentPurls(metadata.get("component"), purls, seen, duplicates);
            collectComponentPurls(metadata.get("tools"), purls, seen, duplicates);
        }
        duplicates.forEach(purls::remove);
        return purls;
    }

    private static void collectComponentPurls(
            Object value, Map<String, String> purls, Set<String> seen, Set<String> duplicates) {
        if (value instanceof List<?> values) {
            values.forEach(item -> collectComponentPurls(item, purls, seen, duplicates));
        } else if (value instanceof Map<?, ?> component) {
            if (component.get("bom-ref") instanceof String bomRef) {
                if (!seen.add(bomRef)) {
                    duplicates.add(bomRef);
                } else if (component.get("purl") instanceof String packageUrl) {
                    purls.put(bomRef, packageUrl);
                }
            }
            collectComponentPurls(component.get("components"), purls, seen, duplicates);
            collectComponentPurls(component.get("services"), purls, seen, duplicates);
        }
    }

    private static void writeAnalysis(Map<String, Object> analysis, VulnerabilityTriage triage) {
        analysis.put("state", triage.state().vexState());
        if (triage.justification() != null) {
            analysis.put("justification", triage.justification());
        } else {
            analysis.remove("justification");
        }
        List<Object> responses = new ArrayList<>();
        if (analysis.get("response") instanceof List<?> existing) {
            existing.stream()
                    .filter(response -> !VulnerabilityTriage.WILL_NOT_FIX.equals(response))
                    .forEach(responses::add);
        }
        if (triage.state() == VulnerabilityTriage.State.ACCEPTED_RISK) {
            responses.add(VulnerabilityTriage.WILL_NOT_FIX);
        }
        if (responses.isEmpty()) {
            analysis.remove("response");
        } else {
            analysis.put("response", responses);
        }
    }

    /** The decision an analysis maps to exactly, or {@code null}. */
    private static VulnerabilityTriage triage(Object value) {
        if (!(value instanceof Map<?, ?> analysis)
                || !(analysis.get("state") instanceof String state)
                || (analysis.containsKey("justification") && !(analysis.get("justification") instanceof String))) {
            return null;
        }
        String justification = (String) analysis.get("justification");
        Object response = analysis.get("response");
        if (response != null
                && !(response instanceof List<?> list && list.stream().allMatch(String.class::isInstance))) {
            return null;
        }
        boolean willNotFix = response instanceof List<?> list && list.contains(VulnerabilityTriage.WILL_NOT_FIX);
        VulnerabilityTriage.State mapped =
                switch (state) {
                    case "not_affected" ->
                        justification != null && VulnerabilityTriage.JUSTIFICATIONS.contains(justification)
                                ? VulnerabilityTriage.State.NOT_AFFECTED
                                : null;
                    case "false_positive" -> justification == null ? VulnerabilityTriage.State.FALSE_POSITIVE : null;
                    case "exploitable" -> {
                        if (justification != null) {
                            yield null;
                        }
                        yield willNotFix
                                ? VulnerabilityTriage.State.ACCEPTED_RISK
                                : VulnerabilityTriage.State.CONFIRMED;
                    }
                    default -> null;
                };
        return mapped == null ? null : new VulnerabilityTriage(mapped, justification);
    }

    static String purl(String group, String artifact) {
        return PURL_PREFIX + encode(group) + "/" + encode(artifact);
    }

    private static String encode(String component) {
        StringBuilder out = new StringBuilder();
        for (byte b : component.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || ".-_~".indexOf(c) >= 0) {
                out.append(c);
            } else {
                out.append('%').append(String.format("%02X", b & 0xff));
            }
        }
        return out.toString();
    }

    private static String decode(String component) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < component.length(); i++) {
            char c = component.charAt(i);
            if (c == '%') {
                if (i + 2 >= component.length()) {
                    return null;
                }
                try {
                    bytes.write(Integer.parseInt(component.substring(i + 1, i + 3), 16));
                } catch (NumberFormatException e) {
                    return null;
                }
                i += 2;
            } else if (c > 0x7f) {
                return null;
            } else {
                bytes.write(c);
            }
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes.toByteArray()))
                    .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** The {@code group:artifact} a Maven package URL names, or {@code null}; {@code exact} rejects any version. */
    private static String packageName(Object ref, boolean exact, Map<String, String> componentPurls) {
        String direct = packageNameFromPurl(ref, exact);
        if (direct != null) {
            return direct;
        }
        return ref instanceof String bomRef ? packageNameFromPurl(componentPurls.get(bomRef), exact) : null;
    }

    private static String packageNameFromPurl(Object ref, boolean exact) {
        if (!(ref instanceof String text)
                || text.length() < PURL_PREFIX.length()
                || !text.regionMatches(!exact, 0, PURL_PREFIX, 0, PURL_PREFIX.length())) {
            return null;
        }
        String rest = text.substring(PURL_PREFIX.length());
        int end = rest.length();
        for (char delimiter : new char[] {'@', '?', '#'}) {
            int index = rest.indexOf(delimiter);
            if (index >= 0) {
                if (exact) {
                    return null;
                }
                end = Math.min(end, index);
            }
        }
        String[] parts = rest.substring(0, end).split("/", -1);
        if (parts.length != 2) {
            return null;
        }
        String group = decode(parts[0]);
        String artifact = decode(parts[1]);
        if (group == null || artifact == null) {
            return null;
        }
        String packageName = group + ":" + artifact;
        if (exact && !purl(group, artifact).equals(text)) {
            return null;
        }
        return packageName;
    }

    private static String key(String id, String packageName) {
        String key = id + "::" + packageName;
        try {
            VulnerabilityTriage.validateKey(key);
            return key;
        } catch (AdvisorViolationException e) {
            return null;
        }
    }

    private record Document(Map<String, Object> root, List<Object> vulnerabilities) {
        static Document create() {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("bomFormat", "CycloneDX");
            root.put("specVersion", "1.6");
            root.put("serialNumber", "urn:uuid:" + UUID.randomUUID());
            root.put("version", new VexJson.JsonNumber("0"));
            List<Object> vulnerabilities = new ArrayList<>();
            root.put("vulnerabilities", vulnerabilities);
            return new Document(root, vulnerabilities);
        }
    }

    private record Statement(
            int index, Map<String, Object> analysis, Map<String, Object> affected, VulnerabilityTriage triage) {}

    /** The statements BootUI manages, and the keys it must neither apply nor edit. */
    private record Statements(Map<String, Statement> managed, Set<String> conflicting) {

        @SuppressWarnings("unchecked")
        static Statements of(List<Object> vulnerabilities, Map<String, String> componentPurls) {
            Map<String, Statement> managed = new HashMap<>();
            Set<String> conflicting = new HashSet<>();
            for (int index = 0; index < vulnerabilities.size(); index++) {
                if (!(vulnerabilities.get(index) instanceof Map<?, ?> statement)
                        || !(statement.get("id") instanceof String id)
                        || !(statement.get("affects") instanceof List<?> affects)) {
                    continue;
                }
                Set<String> mentioned = new HashSet<>();
                for (Object affected : affects) {
                    if (affected instanceof Map<?, ?> target) {
                        String packageName = packageName(target.get("ref"), false, componentPurls);
                        String key = packageName == null ? null : key(id, packageName);
                        if (key != null) {
                            mentioned.add(key);
                        }
                    }
                }
                String managedKey = null;
                VulnerabilityTriage triage = triage(statement.get("analysis"));
                if (triage != null
                        && affects.size() == 1
                        && affects.get(0) instanceof Map<?, ?> target
                        && target.size() == 1) {
                    String packageName = packageName(target.get("ref"), true, componentPurls);
                    managedKey = packageName == null ? null : key(id, packageName);
                }
                for (String key : mentioned) {
                    if (!key.equals(managedKey) || managed.containsKey(key)) {
                        conflicting.add(key);
                    }
                }
                if (managedKey != null && !conflicting.contains(managedKey)) {
                    managed.put(
                            managedKey,
                            new Statement(
                                    index,
                                    (Map<String, Object>) statement.get("analysis"),
                                    (Map<String, Object>) affects.get(0),
                                    triage));
                }
            }
            return new Statements(managed, conflicting);
        }
    }

    private static final class Unreadable extends Exception {
        Unreadable(String message) {
            super(message);
        }
    }
}
