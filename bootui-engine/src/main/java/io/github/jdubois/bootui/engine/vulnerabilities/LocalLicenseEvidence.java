package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.SecretValueDetector;
import io.github.jdubois.bootui.core.dto.DependencyLicenseDto;
import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import io.github.jdubois.bootui.engine.support.CredentialRedaction;
import io.github.jdubois.bootui.engine.support.MessageExposure;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

/** Bounded, local-only licence evidence shared by the framework adapters. */
public final class LocalLicenseEvidence {

    public static final String SBOM = "CycloneDX SBOM";
    public static final String POM = "Maven POM";
    public static final String ADJACENT_POM = "Adjacent Maven POM";
    public static final String MANIFEST = "JAR manifest";
    public static final String PERMISSIVE = "PERMISSIVE";
    public static final String WEAK_COPYLEFT = "WEAK_COPYLEFT";
    public static final String STRONG_COPYLEFT = "STRONG_COPYLEFT";
    public static final String NETWORK_COPYLEFT = "NETWORK_COPYLEFT";
    public static final String OTHER_UNKNOWN = "OTHER_UNKNOWN";
    public static final int MAX_ENTRIES = 8;
    public static final int MAX_VALUE_LENGTH = 160;
    public static final int MAX_POM_BYTES = 256 * 1024;
    public static final int MAX_MANIFEST_BYTES = 64 * 1024;

    private static final int COMPACT_ENTRIES = 1;
    private static final int COMPACT_VALUE_LENGTH = 40;
    private static final int COMPACT_ID_LENGTH = 40;
    private static final System.Logger LOGGER = System.getLogger(LocalLicenseEvidence.class.getName());
    private static final Map<String, KnownLicense> KNOWN = knownLicenses();

    private LocalLicenseEvidence() {}

    /** A reported value and, when explicitly supplied, its SPDX identifier. */
    public record Candidate(String value, String spdxId) {}

    private record Coordinate(String groupId, String artifactId, String version) {}

    /** Reads one named archive entry, or returns {@code null} if it is absent. */
    @FunctionalInterface
    public interface EntryReader {
        byte[] read(String name, int maxBytes) throws IOException;
    }

    /**
     * Converts values from one source without interpreting SPDX expressions or inventing identifiers.
     * Unknown names and expressions remain visible as reported.
     */
    public static DependencyLicensesDto fromCandidates(List<Candidate> candidates, String source) {
        Set<DependencyLicenseDto> entries = new LinkedHashSet<>();
        boolean incomplete = false;
        int examined = 0;
        for (Candidate candidate : candidates) {
            if (examined++ >= MAX_ENTRIES) {
                incomplete = true;
                break;
            }
            if (candidate == null
                    || candidate.value() == null
                    || candidate.value().isBlank()) {
                incomplete = true;
                continue;
            }
            String value = candidate.value().strip();
            if (value.codePoints().anyMatch(Character::isISOControl)) {
                value = value.codePoints()
                        .filter(codePoint -> !Character.isISOControl(codePoint))
                        .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                        .toString()
                        .strip();
                incomplete = true;
            }
            if (value.isEmpty()) {
                incomplete = true;
                continue;
            }
            String safeValue = MessageExposure.maskSecretAssignments(CredentialRedaction.redactMessage(value));
            if (SecretValueDetector.looksLikeSecret(safeValue)) {
                safeValue = SecretMasker.MASKED_VALUE;
            }
            if (!safeValue.equals(value)) {
                value = safeValue;
                incomplete = true;
            }
            boolean tooLong = value.length() > MAX_VALUE_LENGTH;
            if (tooLong) {
                value = prefix(value, MAX_VALUE_LENGTH);
                incomplete = true;
            }
            String suppliedId = candidate.spdxId();
            if (suppliedId != null
                    && (SecretValueDetector.looksLikeSecret(suppliedId)
                            || !CredentialRedaction.redactMessage(suppliedId).equals(suppliedId))) {
                suppliedId = null;
                incomplete = true;
            }
            String explicitId = explicitId(suppliedId);
            if (suppliedId != null && explicitId == null) {
                incomplete = true;
            }
            KnownLicense valueKnown = tooLong ? null : lookup(value);
            KnownLicense known = explicitId == null ? valueKnown : lookup(explicitId);
            String valueCategory = familyCategory(value);
            boolean conflicting = explicitId != null
                    && ((valueKnown != null
                                    && (known == null || !valueKnown.id().equals(known.id())))
                            || (valueKnown == null
                                    && !OTHER_UNKNOWN.equals(valueCategory)
                                    && (known == null || !matchesFamilyId(value, known.id()))));
            if (conflicting) {
                incomplete = true;
            }
            String id = known == null ? explicitId : known.id();
            if (tooLong) {
                id = null;
            }
            String category = known == null ? valueCategory : known.category();
            if (tooLong || conflicting) {
                category = OTHER_UNKNOWN;
            }
            DependencyLicenseDto entry = new DependencyLicenseDto(value, id, category, source);
            entries.add(entry);
        }
        return new DependencyLicensesDto(List.copyOf(entries), incomplete);
    }

    /** Reads licence evidence embedded in an ordinary runtime JAR. */
    public static DependencyLicensesDto readJar(Path path, String groupId, String artifactId) {
        return readJar(path, groupId, artifactId, null);
    }

    /** Falls back to a coordinate-matched POM alongside an ordinary runtime JAR when a version is supplied. */
    public static DependencyLicensesDto readJar(Path path, String groupId, String artifactId, String version) {
        try (JarFile jar = new JarFile(path.toFile(), false)) {
            DependencyLicensesDto embedded =
                    read((name, maxBytes) -> readEntry(jar, name, maxBytes), groupId, artifactId);
            if (!embedded.entries().isEmpty() || version == null) {
                return embedded;
            }
            DependencyLicensesDto adjacent = adjacentPom(path, new Coordinate(groupId, artifactId, version));
            return new DependencyLicensesDto(adjacent.entries(), embedded.incomplete() || adjacent.incomplete());
        } catch (IOException | SecurityException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not read local licence metadata from {0}: {1}",
                    path.getFileName(),
                    ex.getMessage());
            return incomplete();
        }
    }

    /** POM metadata takes precedence over manifest headers. */
    public static DependencyLicensesDto read(EntryReader reader, String groupId, String artifactId) {
        boolean incomplete = false;
        if (safeSegment(groupId) && safeSegment(artifactId)) {
            String name = "META-INF/maven/" + groupId + "/" + artifactId + "/pom.xml";
            try {
                byte[] pom = reader.read(name, MAX_POM_BYTES);
                if (pom != null) {
                    DependencyLicensesDto evidence = pom(pom, POM, null);
                    if (!evidence.entries().isEmpty()) {
                        return evidence;
                    }
                    incomplete = evidence.incomplete();
                }
            } catch (IOException | ParserConfigurationException | SAXException | IllegalArgumentException ex) {
                LOGGER.log(
                        System.Logger.Level.WARNING,
                        "Could not read embedded Maven licence metadata: {0}",
                        ex.getMessage());
                incomplete = true;
            }
        } else {
            incomplete = true;
        }
        try {
            byte[] manifest = reader.read(JarFile.MANIFEST_NAME, MAX_MANIFEST_BYTES);
            if (manifest != null) {
                DependencyLicensesDto evidence = manifest(manifest);
                return new DependencyLicensesDto(evidence.entries(), incomplete || evidence.incomplete());
            }
        } catch (IOException | IllegalArgumentException ex) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not read JAR licence manifest: {0}", ex.getMessage());
            incomplete = true;
        }
        return new DependencyLicensesDto(List.of(), incomplete);
    }

    /** Combines evidence for distinct runtime JARs represented by the same coordinate. */
    public static DependencyLicensesDto merge(DependencyLicensesDto left, DependencyLicensesDto right) {
        Set<DependencyLicenseDto> entries = new LinkedHashSet<>(left.entries());
        boolean incomplete = left.incomplete()
                || right.incomplete()
                || left.entries().isEmpty()
                || right.entries().isEmpty();
        for (DependencyLicenseDto entry : right.entries()) {
            if (!entries.contains(entry) && entries.size() >= MAX_ENTRIES) {
                incomplete = true;
                break;
            }
            entries.add(entry);
        }
        return new DependencyLicensesDto(List.copyOf(entries), incomplete);
    }

    /** Keeps compact agent answers within their existing response budget. */
    public static DependencyLicensesDto compact(DependencyLicensesDto evidence) {
        List<DependencyLicenseDto> entries = new ArrayList<>();
        boolean incomplete = evidence.incomplete() || evidence.entries().size() > COMPACT_ENTRIES;
        for (DependencyLicenseDto entry :
                evidence.entries().stream().limit(COMPACT_ENTRIES).toList()) {
            String value = entry.value();
            if (value != null && value.length() > COMPACT_VALUE_LENGTH) {
                value = prefix(value, COMPACT_VALUE_LENGTH);
                incomplete = true;
            }
            String id = entry.spdxId();
            if (id != null && id.length() > COMPACT_ID_LENGTH) {
                id = null;
                incomplete = true;
            }
            entries.add(new DependencyLicenseDto(value, id, entry.category(), entry.source()));
        }
        return new DependencyLicensesDto(entries, incomplete);
    }

    private static DependencyLicensesDto adjacentPom(Path jar, Coordinate coordinate) {
        if (!safeSegment(coordinate.groupId())
                || !safeSegment(coordinate.artifactId())
                || !safeSegment(coordinate.version())
                || jar.getFileName() == null) {
            return DependencyLicensesDto.unknown();
        }
        String baseName = coordinate.artifactId() + "-" + coordinate.version();
        if (!jar.getFileName().toString().equals(baseName + ".jar")) {
            return DependencyLicensesDto.unknown();
        }
        Path pom = jar.resolveSibling(baseName + ".pom");
        try (InputStream input = Files.newInputStream(pom, LinkOption.NOFOLLOW_LINKS)) {
            return pom(input.readNBytes(MAX_POM_BYTES + 1), ADJACENT_POM, coordinate);
        } catch (NoSuchFileException ex) {
            return DependencyLicensesDto.unknown();
        } catch (IOException
                | ParserConfigurationException
                | SAXException
                | IllegalArgumentException
                | SecurityException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not read adjacent Maven licence metadata for {0}: {1}",
                    jar.getFileName(),
                    ex.getMessage());
            return incomplete();
        }
    }

    private static DependencyLicensesDto pom(byte[] bytes, String source, Coordinate expected)
            throws ParserConfigurationException, IOException, SAXException {
        if (bytes.length > MAX_POM_BYTES) {
            throw new IOException("POM exceeds the licence metadata limit");
        }
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler() {
            @Override
            public void error(SAXParseException exception) throws SAXException {
                throw exception;
            }

            @Override
            public void fatalError(SAXParseException exception) throws SAXException {
                throw exception;
            }
        });
        Element project = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
        if (project == null || !"project".equals(localName(project))) {
            throw new IOException("POM has no project element");
        }
        if (expected != null && !matchesCoordinate(project, expected)) {
            throw new IOException("Adjacent POM coordinates do not match the runtime dependency");
        }
        Element licenses = child(project, "licenses");
        if (licenses == null) {
            return DependencyLicensesDto.unknown();
        }
        List<Candidate> values = new ArrayList<>();
        boolean incomplete = false;
        for (Node node = licenses.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!(node instanceof Element license) || !"license".equals(localName(license))) {
                continue;
            }
            Element name = child(license, "name");
            Element url = child(license, "url");
            String value = name == null ? null : name.getTextContent();
            if ((value == null || value.isBlank()) && url != null) {
                value = url.getTextContent();
            }
            values.add(new Candidate(value, null));
            if (values.size() > MAX_ENTRIES) {
                incomplete = true;
                break;
            }
        }
        DependencyLicensesDto evidence = fromCandidates(values, source);
        return new DependencyLicensesDto(evidence.entries(), incomplete || evidence.incomplete());
    }

    private static boolean matchesCoordinate(Element project, Coordinate expected) {
        Element parent = child(project, "parent");
        String group = childText(project, "groupId");
        String version = childText(project, "version");
        if (group == null && parent != null) {
            group = childText(parent, "groupId");
        }
        if (version == null && parent != null) {
            version = childText(parent, "version");
        }
        return expected.groupId().equals(group)
                && expected.artifactId().equals(childText(project, "artifactId"))
                && expected.version().equals(version);
    }

    private static DependencyLicensesDto manifest(byte[] bytes) throws IOException {
        if (bytes.length > MAX_MANIFEST_BYTES) {
            throw new IOException("Manifest exceeds the licence metadata limit");
        }
        Attributes attributes = new Manifest(new ByteArrayInputStream(bytes)).getMainAttributes();
        String bundle = attributes.getValue("Bundle-License");
        String implementation = attributes.getValue("Implementation-License");
        boolean hasBundle = bundle != null && !bundle.isBlank();
        boolean hasImplementation = implementation != null && !implementation.isBlank();
        if (!hasBundle) {
            return hasImplementation
                    ? fromCandidates(List.of(new Candidate(implementation, null)), MANIFEST)
                    : DependencyLicensesDto.unknown();
        }
        DependencyLicensesDto bundleEvidence = bundleLicenses(bundle);
        return hasImplementation
                ? merge(bundleEvidence, fromCandidates(List.of(new Candidate(implementation, null)), MANIFEST))
                : bundleEvidence;
    }

    private static DependencyLicensesDto bundleLicenses(String bundle) {
        if (lookup(bundle) != null) {
            return fromCandidates(List.of(new Candidate(bundle, null)), MANIFEST);
        }
        List<Candidate> candidates = new ArrayList<>();
        boolean quoted = false;
        boolean escaped = false;
        boolean incomplete = false;
        int start = 0;
        for (int i = 0; i <= bundle.length(); i++) {
            char character = i == bundle.length() ? ',' : bundle.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (character == '\\' && quoted) {
                escaped = true;
            } else if (character == '"') {
                quoted = !quoted;
            } else if (character == ',' && !quoted && !commaInKnownName(bundle, start, i)) {
                String clause = bundle.substring(start, i).strip();
                int semicolon = clause.indexOf(';');
                String identifier = (semicolon < 0 ? clause : clause.substring(0, semicolon)).strip();
                if (identifier.length() >= 2 && identifier.startsWith("\"") && identifier.endsWith("\"")) {
                    identifier = identifier.substring(1, identifier.length() - 1);
                }
                KnownLicense known = lookup(identifier);
                candidates.add(new Candidate(clause, known == null ? null : known.id()));
                start = i + 1;
                if (candidates.size() > MAX_ENTRIES) {
                    incomplete = true;
                    break;
                }
            }
        }
        if (quoted || escaped) {
            return new DependencyLicensesDto(List.of(), true);
        }
        DependencyLicensesDto evidence = fromCandidates(candidates, MANIFEST);
        return new DependencyLicensesDto(evidence.entries(), incomplete || evidence.incomplete());
    }

    private static boolean commaInKnownName(String header, int start, int comma) {
        String prefix = header.substring(start, comma).strip().toLowerCase(Locale.ROOT);
        if (prefix.isEmpty() || prefix.indexOf(';') >= 0) {
            return false;
        }
        String remaining = header.substring(start).stripLeading();
        for (String name : KNOWN.keySet()) {
            if (!name.startsWith(prefix + ",") || !remaining.regionMatches(true, 0, name, 0, name.length())) {
                continue;
            }
            int end = name.length();
            while (end < remaining.length() && Character.isWhitespace(remaining.charAt(end))) {
                end++;
            }
            if (end == remaining.length() || remaining.charAt(end) == ';' || remaining.charAt(end) == ',') {
                return true;
            }
        }
        return false;
    }

    private static byte[] readEntry(JarFile jar, String name, int maxBytes) throws IOException {
        JarEntry entry = jar.getJarEntry(name);
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        if (entry.getSize() > maxBytes) {
            throw new IOException("Archive entry exceeds " + maxBytes + " bytes");
        }
        try (InputStream input = jar.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new IOException("Archive entry exceeds " + maxBytes + " bytes");
            }
            return bytes;
        }
    }

    private static Element child(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && name.equals(localName(element))) {
                return element;
            }
        }
        return null;
    }

    private static String childText(Element parent, String name) {
        Element element = child(parent, name);
        if (element == null || element.getTextContent().isBlank()) {
            return null;
        }
        return element.getTextContent().strip();
    }

    private static String localName(Element element) {
        return element.getLocalName() == null ? element.getNodeName() : element.getLocalName();
    }

    private static boolean safeSegment(String value) {
        return value != null && value.matches("[A-Za-z0-9_][A-Za-z0-9_.-]*") && !value.contains("..");
    }

    private static DependencyLicensesDto incomplete() {
        return new DependencyLicensesDto(List.of(), true);
    }

    private static String prefix(String value, int length) {
        int end = Math.min(value.length(), length);
        if (end < value.length() && end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(0, end);
    }

    private static String explicitId(String value) {
        if (value == null) {
            return null;
        }
        String id = value.strip();
        return id.matches("[A-Za-z0-9][A-Za-z0-9.+-]{0,79}") ? id : null;
    }

    private record KnownLicense(String id, String category) {}

    private static KnownLicense lookup(String value) {
        return value == null ? null : KNOWN.get(value.strip().toLowerCase(Locale.ROOT));
    }

    private static String familyCategory(String value) {
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "bsd", "the bsd license", "the bsd licence", "public domain, per creative commons cc0" -> PERMISSIVE;
            case "gnu general public license",
                    "gnu general public licence",
                    "gpl",
                    "the gnu general public license, v2 with universal foss exception, v1.0" -> STRONG_COPYLEFT;
            case "gnu lesser general public license",
                    "gnu lesser general public licence",
                    "lgpl",
                    "http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html",
                    "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html",
                    "gpl2 w/ cpe",
                    "http://www.gnu.org/software/classpath/license.html",
                    "https://www.gnu.org/software/classpath/license.html" -> WEAK_COPYLEFT;
            case "gnu affero general public license",
                    "gnu affero general public licence",
                    "agpl",
                    "server side public license",
                    "server side public licence",
                    "sspl" -> NETWORK_COPYLEFT;
            default -> OTHER_UNKNOWN;
        };
    }

    private static boolean matchesFamilyId(String value, String id) {
        return switch (value.strip().toLowerCase(Locale.ROOT)) {
            case "bsd", "the bsd license", "the bsd licence" -> id.startsWith("BSD-") || id.equals("0BSD");
            case "public domain, per creative commons cc0" -> id.equals("CC0-1.0");
            case "gnu general public license", "gnu general public licence", "gpl" -> id.startsWith("GPL-");
            case "gnu lesser general public license", "gnu lesser general public licence", "lgpl" ->
                id.startsWith("LGPL-");
            case "http://www.gnu.org/licenses/old-licenses/lgpl-2.1.html",
                    "https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html" ->
                id.equals("LGPL-2.1") || id.startsWith("LGPL-2.1-");
            case "gpl2 w/ cpe",
                    "http://www.gnu.org/software/classpath/license.html",
                    "https://www.gnu.org/software/classpath/license.html" ->
                id.equals("GPL-2.0-with-classpath-exception");
            case "gnu affero general public license", "gnu affero general public licence", "agpl" ->
                id.startsWith("AGPL-");
            case "server side public license", "server side public licence", "sspl" -> id.startsWith("SSPL-");
            default -> false;
        };
    }

    private static Map<String, KnownLicense> knownLicenses() {
        Map<String, KnownLicense> known = new LinkedHashMap<>();
        add(
                known,
                "Apache-2.0",
                PERMISSIVE,
                "Apache License, Version 2.0",
                "The Apache License, Version 2.0",
                "The Apache Software License, Version 2.0",
                "Apache License 2.0",
                "Apache License Version 2.0",
                "Apache 2",
                "Apache 2.0",
                "https://www.apache.org/licenses/LICENSE-2.0",
                "http://www.apache.org/licenses/LICENSE-2.0",
                "https://www.apache.org/licenses/LICENSE-2.0.txt",
                "http://www.apache.org/licenses/LICENSE-2.0.txt");
        add(known, "Apache-1.1", PERMISSIVE, "Apache Software License, Version 1.1");
        add(
                known,
                "MIT",
                PERMISSIVE,
                "MIT License",
                "The MIT License",
                "https://opensource.org/license/mit",
                "http://opensource.org/license/mit",
                "https://opensource.org/licenses/MIT",
                "http://opensource.org/licenses/MIT");
        add(known, "MIT-0", PERMISSIVE, "MIT No Attribution");
        add(
                known,
                "BSD-2-Clause",
                PERMISSIVE,
                "BSD 2-Clause License",
                "The BSD 2-Clause License",
                "https://opensource.org/licenses/BSD-2-Clause",
                "http://opensource.org/licenses/BSD-2-Clause");
        add(
                known,
                "BSD-3-Clause",
                PERMISSIVE,
                "BSD 3-Clause License",
                "The BSD 3-Clause License",
                "https://opensource.org/licenses/BSD-3-Clause",
                "http://opensource.org/licenses/BSD-3-Clause",
                "EDL 1.0",
                "Eclipse Distribution License v. 1.0",
                "Eclipse Distribution License - v 1.0",
                "https://www.eclipse.org/org/documents/edl-v10.php",
                "http://www.eclipse.org/org/documents/edl-v10.php");
        add(known, "ISC", PERMISSIVE, "ISC License");
        add(known, "0BSD", PERMISSIVE);
        add(known, "Zlib", PERMISSIVE, "zlib License");
        add(known, "Unlicense", PERMISSIVE, "The Unlicense");
        add(known, "CC0-1.0", PERMISSIVE);
        add(known, "MPL-2.0", WEAK_COPYLEFT, "Mozilla Public License 2.0", "Mozilla Public License Version 2.0");
        add(known, "MPL-1.1", WEAK_COPYLEFT, "Mozilla Public License 1.1");
        add(
                known,
                "EPL-2.0",
                WEAK_COPYLEFT,
                "Eclipse Public License - v 2.0",
                "Eclipse Public License v. 2.0",
                "Eclipse Public License 2.0",
                "EPL 2.0",
                "https://www.eclipse.org/legal/epl-v20.html",
                "http://www.eclipse.org/legal/epl-v20.html",
                "https://www.eclipse.org/legal/epl-2.0",
                "http://www.eclipse.org/legal/epl-2.0");
        add(
                known,
                "EPL-1.0",
                WEAK_COPYLEFT,
                "Eclipse Public License - v 1.0",
                "Eclipse Public License v. 1.0",
                "Eclipse Public License 1.0",
                "EPL 1.0");
        add(known, "CDDL-1.0", WEAK_COPYLEFT);
        add(known, "CDDL-1.1", WEAK_COPYLEFT);
        for (String version : List.of("2.0", "2.1", "3.0")) {
            add(known, "LGPL-" + version + "-only", WEAK_COPYLEFT);
            add(known, "LGPL-" + version + "-or-later", WEAK_COPYLEFT);
            add(known, "LGPL-" + version, WEAK_COPYLEFT);
        }
        for (String version : List.of("1.0", "2.0", "3.0")) {
            add(known, "GPL-" + version + "-only", STRONG_COPYLEFT);
            add(known, "GPL-" + version + "-or-later", STRONG_COPYLEFT);
            add(known, "GPL-" + version, STRONG_COPYLEFT);
        }
        add(known, "GPL-2.0-with-classpath-exception", WEAK_COPYLEFT);
        for (String version : List.of("1.0", "3.0")) {
            add(known, "AGPL-" + version + "-only", NETWORK_COPYLEFT);
            add(known, "AGPL-" + version + "-or-later", NETWORK_COPYLEFT);
            add(known, "AGPL-" + version, NETWORK_COPYLEFT);
        }
        add(known, "SSPL-1.0", NETWORK_COPYLEFT, "Server Side Public License, v 1");
        return Map.copyOf(known);
    }

    private static void add(Map<String, KnownLicense> known, String id, String category, String... aliases) {
        KnownLicense license = new KnownLicense(id, category);
        known.put(id.toLowerCase(Locale.ROOT), license);
        for (String alias : aliases) {
            known.put(alias.toLowerCase(Locale.ROOT), license);
        }
    }
}
