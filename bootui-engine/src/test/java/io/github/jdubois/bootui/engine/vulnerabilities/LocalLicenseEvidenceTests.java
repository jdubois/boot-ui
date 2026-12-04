package io.github.jdubois.bootui.engine.vulnerabilities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import io.github.jdubois.bootui.core.SecretMasker;
import io.github.jdubois.bootui.core.dto.DependencyLicenseDto;
import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import io.github.jdubois.bootui.engine.vulnerabilities.LocalLicenseEvidence.Candidate;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalLicenseEvidenceTests {

    @TempDir
    Path tempDir;

    @Test
    void normalizesOnlyKnownNamesAndKeepsExpressionsAndUnknownIds() {
        DependencyLicensesDto result = LocalLicenseEvidence.fromCandidates(
                List.of(
                        new Candidate("The Apache Software License, Version 2.0", null),
                        new Candidate("GPL-3.0-or-later", "GPL-3.0-or-later"),
                        new Candidate("AGPL-3.0-only", "AGPL-3.0-only"),
                        new Candidate("MIT OR GPL-3.0-only", null),
                        new Candidate("Custom licence", null),
                        new Candidate("BlueOak-1.0.0", "BlueOak-1.0.0")),
                LocalLicenseEvidence.SBOM);

        assertThat(result.incomplete()).isFalse();
        assertThat(result.entries())
                .extracting(DependencyLicenseDto::value, DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(
                        tuple("The Apache Software License, Version 2.0", "Apache-2.0", "PERMISSIVE"),
                        tuple("GPL-3.0-or-later", "GPL-3.0-or-later", "STRONG_COPYLEFT"),
                        tuple("AGPL-3.0-only", "AGPL-3.0-only", "NETWORK_COPYLEFT"),
                        tuple("MIT OR GPL-3.0-only", null, "OTHER_UNKNOWN"),
                        tuple("Custom licence", null, "OTHER_UNKNOWN"),
                        tuple("BlueOak-1.0.0", "BlueOak-1.0.0", "OTHER_UNKNOWN"));
        assertThat(result.entries()).allMatch(entry -> entry.source().equals("CycloneDX SBOM"));
    }

    @Test
    void treatsConflictingOrInvalidIdsAsIncompleteWithoutGuessingTheirCategory() {
        DependencyLicensesDto result = LocalLicenseEvidence.fromCandidates(
                List.of(
                        new Candidate("GNU General Public License", "MIT"),
                        new Candidate("Apache License, Version 2.0", "MIT"),
                        new Candidate("Custom licence", "not a valid SPDX id")),
                LocalLicenseEvidence.SBOM);

        assertThat(result.incomplete()).isTrue();
        assertThat(result.entries())
                .extracting(DependencyLicenseDto::value, DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(
                        tuple("GNU General Public License", "MIT", "OTHER_UNKNOWN"),
                        tuple("Apache License, Version 2.0", "MIT", "OTHER_UNKNOWN"),
                        tuple("Custom licence", null, "OTHER_UNKNOWN"));
    }

    @Test
    void masksCredentialBearingLicenceValuesAndIds() {
        String credential = "AKIA" + "ABCDEFGHIJKLMNOP";
        DependencyLicensesDto result = LocalLicenseEvidence.fromCandidates(
                List.of(
                        new Candidate("https://user:secret@example.test/license?access_token=another-secret", null),
                        new Candidate(credential, credential),
                        new Candidate("Custom licence token=another-secret", null)),
                LocalLicenseEvidence.SBOM);

        assertThat(result.incomplete()).isTrue();
        assertThat(result.entries())
                .extracting(DependencyLicenseDto::value, DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(
                        tuple(SecretMasker.MASKED_VALUE, null, "OTHER_UNKNOWN"),
                        tuple("Custom licence token=" + SecretMasker.MASKED_VALUE, null, "OTHER_UNKNOWN"));
    }

    @Test
    void readsEmbeddedPomBeforeManifestAndNeverInheritsParentLicences() throws Exception {
        Path jar = jar("""
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <licenses><license><name>Mozilla Public License 2.0</name></license></licenses>
                </project>
                """, "MIT");

        DependencyLicensesDto result = LocalLicenseEvidence.readJar(jar, "org.example", "widget");

        assertThat(result.entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category, DependencyLicenseDto::source)
                .containsExactly(tuple("MPL-2.0", "WEAK_COPYLEFT", "Maven POM"));

        Path inherited = jar(
                "<project><parent><licenses><license><name>MIT</name></license></licenses>" + "</parent></project>",
                null);
        assertThat(LocalLicenseEvidence.readJar(inherited, "org.example", "widget")
                        .entries())
                .isEmpty();
    }

    @Test
    void readsBundleAndImplementationManifestHeaders() throws Exception {
        Path bundle = jar(null, "https://www.apache.org/licenses/LICENSE-2.0.txt;description=\"Apache, Version 2\"");
        DependencyLicensesDto fromBundle = LocalLicenseEvidence.readJar(bundle, "org.example", "widget");

        assertThat(fromBundle.entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "PERMISSIVE", "JAR manifest"));

        Path wholeName = jar(null, "Apache License, Version 2.0");
        assertThat(LocalLicenseEvidence.readJar(wholeName, "org.example", "widget")
                        .entries())
                .extracting(DependencyLicenseDto::spdxId)
                .containsExactly("Apache-2.0");

        Path namedClauses = jar(null, "Apache License, Version 2.0;description=\"Business friendly\",MIT");
        assertThat(LocalLicenseEvidence.readJar(namedClauses, "org.example", "widget")
                        .entries())
                .extracting(DependencyLicenseDto::spdxId)
                .containsExactly("Apache-2.0", "MIT");

        Path implementation = jar(null, null, "Eclipse Public License - v 2.0");
        assertThat(LocalLicenseEvidence.readJar(implementation, "org.example", "widget")
                        .entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(tuple("EPL-2.0", "WEAK_COPYLEFT"));

        Path both = jar(null, "MIT", "AGPL-3.0-only");
        assertThat(LocalLicenseEvidence.readJar(both, "org.example", "widget").entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(tuple("MIT", "PERMISSIVE"), tuple("AGPL-3.0-only", "NETWORK_COPYLEFT"));
    }

    @Test
    void readsMatchingAdjacentPomAndNormalizesOpenTelemetryLicenceName() throws Exception {
        Path jar = Files.move(jar(null, null), tempDir.resolve("opentelemetry-api-1.68.0.jar"));
        Files.writeString(jar.resolveSibling("opentelemetry-api-1.68.0.pom"), """
                <project xmlns="http://maven.apache.org/POM/4.0.0">
                  <groupId>io.opentelemetry</groupId>
                  <artifactId>opentelemetry-api</artifactId>
                  <version>1.68.0</version>
                  <licenses><license><name>The Apache License, Version 2.0</name></license></licenses>
                </project>
                """);

        DependencyLicensesDto result =
                LocalLicenseEvidence.readJar(jar, "io.opentelemetry", "opentelemetry-api", "1.68.0");

        assertThat(result.incomplete()).isFalse();
        assertThat(result.entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "PERMISSIVE", "Adjacent Maven POM"));
    }

    @Test
    void acceptsParentCoordinatesWithoutResolvingInheritedLicences() throws Exception {
        Path jar = Files.move(jar(null, null), tempDir.resolve("widget-1.0.jar"));
        Path pom = jar.resolveSibling("widget-1.0.pom");
        Files.writeString(pom, """
                <project>
                  <parent><groupId>org.example</groupId><artifactId>parent</artifactId><version>1.0</version></parent>
                  <artifactId>widget</artifactId>
                  <licenses><license><name>MIT</name></license></licenses>
                </project>
                """);

        assertThat(LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0")
                        .entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("MIT", "Adjacent Maven POM"));

        Files.writeString(pom, """
                <project>
                  <parent>
                    <groupId>org.example</groupId><artifactId>parent</artifactId><version>1.0</version>
                    <licenses><license><name>MIT</name></license></licenses>
                  </parent>
                  <artifactId>widget</artifactId>
                </project>
                """);
        assertThat(LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0")
                        .entries())
                .isEmpty();
    }

    @Test
    void rejectsMismatchedOrUnsafeAdjacentPomEvidence() throws Exception {
        Path jar = Files.move(jar(null, null), tempDir.resolve("widget-1.0.jar"));
        Path pom = jar.resolveSibling("widget-1.0.pom");
        String template = """
                <project><groupId>%s</groupId><artifactId>%s</artifactId><version>%s</version>
                  <licenses><license><name>MIT</name></license></licenses>
                </project>
                """;
        for (String[] coordinates : List.of(
                new String[] {"other.group", "widget", "1.0"},
                new String[] {"org.example", "other", "1.0"},
                new String[] {"org.example", "widget", "2.0"},
                new String[] {"org.example", "widget", "${revision}"})) {
            Files.writeString(pom, template.formatted((Object[]) coordinates));
            DependencyLicensesDto result = LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0");
            assertThat(result.entries()).isEmpty();
            assertThat(result.incomplete()).isTrue();
        }

        Path classified = Files.move(jar(null, null), tempDir.resolve("widget-1.0-tests.jar"));
        Files.writeString(pom, template.formatted("org.example", "widget", "1.0"));
        assertThat(LocalLicenseEvidence.readJar(classified, "org.example", "widget", "1.0")
                        .entries())
                .isEmpty();
        assertThat(LocalLicenseEvidence.readJar(jar, "org.example", "../widget", "1.0")
                        .entries())
                .isEmpty();
    }

    @Test
    void missingAdjacentPomRemainsUnknownAndEmbeddedFailuresStayIncomplete() throws Exception {
        Path jar = Files.move(jar(null, null), tempDir.resolve("widget-1.0.jar"));
        DependencyLicensesDto missing = LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0");
        assertThat(missing.entries()).isEmpty();
        assertThat(missing.incomplete()).isFalse();

        Files.delete(jar);
        Files.move(jar("<!DOCTYPE project><project/>", null), jar);
        Files.writeString(jar.resolveSibling("widget-1.0.pom"), """
                <project><groupId>org.example</groupId><artifactId>widget</artifactId><version>1.0</version>
                  <licenses><license><name>MIT</name></license></licenses>
                </project>
                """);
        DependencyLicensesDto recovered = LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0");
        assertThat(recovered.entries()).extracting(DependencyLicenseDto::spdxId).containsExactly("MIT");
        assertThat(recovered.incomplete()).isTrue();
    }

    @Test
    void boundsAdjacentPomAndRejectsExternalEntities() throws Exception {
        Path jar = Files.move(jar(null, null), tempDir.resolve("widget-1.0.jar"));
        Path pom = jar.resolveSibling("widget-1.0.pom");
        Path secret = tempDir.resolve("must-not-read.txt");
        Files.writeString(secret, "MIT");
        Files.writeString(pom, """
                <!DOCTYPE project [<!ENTITY external SYSTEM "%s">]>
                <project><groupId>org.example</groupId><artifactId>widget</artifactId><version>1.0</version>
                  <licenses><license><name>&external;</name></license></licenses>
                </project>
                """.formatted(secret.toUri()));

        DependencyLicensesDto malicious = LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0");
        assertThat(malicious.entries()).isEmpty();
        assertThat(malicious.incomplete()).isTrue();

        Files.writeString(pom, "x".repeat(LocalLicenseEvidence.MAX_POM_BYTES + 1));
        DependencyLicensesDto oversized = LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0");
        assertThat(oversized.entries()).isEmpty();
        assertThat(oversized.incomplete()).isTrue();
    }

    @Test
    void keepsEmbeddedMetadataAheadOfAdjacentPom() throws Exception {
        Path jar = Files.move(jar(null, "MIT"), tempDir.resolve("widget-1.0.jar"));
        Files.writeString(jar.resolveSibling("widget-1.0.pom"), """
                <project><groupId>org.example</groupId><artifactId>widget</artifactId><version>1.0</version>
                  <licenses><license><name>Apache-2.0</name></license></licenses>
                </project>
                """);

        assertThat(LocalLicenseEvidence.readJar(jar, "org.example", "widget", "1.0")
                        .entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("MIT", "JAR manifest"));
    }

    @Test
    void rejectsExternalEntitiesAndKeepsAnyManifestFallbackIncomplete() throws Exception {
        Path secret = tempDir.resolve("must-not-read.txt");
        Files.writeString(secret, "MIT", StandardCharsets.UTF_8);
        Path jar = jar("""
                <!DOCTYPE project [<!ENTITY external SYSTEM "%s">]>
                <project><licenses><license><name>&external;</name></license></licenses></project>
                """.formatted(secret.toUri()), "Apache-2.0");

        DependencyLicensesDto result = LocalLicenseEvidence.readJar(jar, "org.example", "widget");

        assertThat(result.incomplete()).isTrue();
        assertThat(result.entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::source)
                .containsExactly(tuple("Apache-2.0", "JAR manifest"));
    }

    @Test
    void boundsValuesAndReportsMissingEvidenceWhenCombiningArtifacts() {
        List<Candidate> values = new ArrayList<>();
        values.add(new Candidate("x".repeat(LocalLicenseEvidence.MAX_VALUE_LENGTH + 1), null));
        for (int i = 0; i < LocalLicenseEvidence.MAX_ENTRIES; i++) {
            values.add(new Candidate("Custom-" + i, null));
        }
        DependencyLicensesDto bounded = LocalLicenseEvidence.fromCandidates(values, LocalLicenseEvidence.POM);

        assertThat(bounded.entries()).hasSize(LocalLicenseEvidence.MAX_ENTRIES);
        assertThat(bounded.incomplete()).isTrue();
        assertThat(bounded.entries().get(0).value()).hasSize(LocalLicenseEvidence.MAX_VALUE_LENGTH);
        assertThat(bounded.entries().get(0).category()).isEqualTo(LocalLicenseEvidence.OTHER_UNKNOWN);

        DependencyLicensesDto combined = LocalLicenseEvidence.merge(
                LocalLicenseEvidence.fromCandidates(List.of(new Candidate("MIT", null)), LocalLicenseEvidence.POM),
                DependencyLicensesDto.unknown());
        assertThat(combined.incomplete()).isTrue();
        assertThat(combined.entries()).extracting(DependencyLicenseDto::spdxId).containsExactly("MIT");

        DependencyLicensesDto compact = LocalLicenseEvidence.compact(bounded);
        assertThat(compact.entries()).hasSize(1);
        assertThat(compact.entries().get(0).value()).hasSize(40);
        assertThat(compact.incomplete()).isTrue();
    }

    @Test
    void marksUnexaminedManifestEntriesAndLongCompactIdsIncomplete() throws Exception {
        Path jar = jar(null, "MIT,".repeat(9) + "GPL-3.0-only");
        DependencyLicensesDto manifest = LocalLicenseEvidence.readJar(jar, "org.example", "widget");

        assertThat(manifest.entries()).extracting(DependencyLicenseDto::spdxId).containsExactly("MIT");
        assertThat(manifest.incomplete()).isTrue();

        DependencyLicensesDto longId = LocalLicenseEvidence.fromCandidates(
                List.of(new Candidate("Custom licence", "a".repeat(41))), LocalLicenseEvidence.SBOM);
        DependencyLicensesDto compact = LocalLicenseEvidence.compact(longId);
        assertThat(compact.entries().get(0).spdxId()).isNull();
        assertThat(compact.incomplete()).isTrue();
    }

    @Test
    void boundsCandidateInspectionEvenWhenEntriesAreDuplicates() {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < LocalLicenseEvidence.MAX_ENTRIES; i++) {
            candidates.add(new Candidate("MIT", null));
        }
        candidates.add(new Candidate("AGPL-3.0-only", null));

        DependencyLicensesDto result = LocalLicenseEvidence.fromCandidates(candidates, LocalLicenseEvidence.SBOM);

        assertThat(result.entries()).extracting(DependencyLicenseDto::spdxId).containsExactly("MIT");
        assertThat(result.incomplete()).isTrue();
    }

    @Test
    void classifiesAnUnversionedServerSidePublicLicenceWithoutInventingAnId() {
        DependencyLicensesDto evidence =
                LocalLicenseEvidence.fromCandidates(List.of(new Candidate("SSPL", null)), LocalLicenseEvidence.POM);

        assertThat(evidence.entries())
                .extracting(DependencyLicenseDto::spdxId, DependencyLicenseDto::category)
                .containsExactly(tuple(null, "NETWORK_COPYLEFT"));
    }

    private Path jar(String pom, String bundle) throws Exception {
        return jar(pom, bundle, null);
    }

    private Path jar(String pom, String bundle, String implementation) throws Exception {
        Path path = Files.createTempFile(tempDir, "dependency-", ".jar");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (bundle != null) {
            manifest.getMainAttributes().putValue("Bundle-License", bundle);
        }
        if (implementation != null) {
            manifest.getMainAttributes().putValue("Implementation-License", implementation);
        }
        try (OutputStream output = Files.newOutputStream(path);
                JarOutputStream jar = new JarOutputStream(output, manifest)) {
            if (pom != null) {
                jar.putNextEntry(new JarEntry("META-INF/maven/org.example/widget/pom.xml"));
                jar.write(pom.getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        return path;
    }
}
