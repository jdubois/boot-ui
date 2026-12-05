package io.github.jdubois.bootui.engine.vulnerabilities;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.vulnerabilities.PackageUrls.MavenCoordinates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class PackageUrlsTests {

    @Test
    void parsesAMavenPackageUrl() {
        MavenCoordinates coordinates = PackageUrls.mavenCoordinates("pkg:maven/org.springframework/spring-core@7.0.9");

        assertThat(coordinates).isNotNull();
        assertThat(coordinates.groupId()).isEqualTo("org.springframework");
        assertThat(coordinates.artifactId()).isEqualTo("spring-core");
        assertThat(coordinates.version()).isEqualTo("7.0.9");
        assertThat(coordinates.packageName()).isEqualTo("org.springframework:spring-core");
    }

    @Test
    void ignoresQualifiersAndSubpath() {
        MavenCoordinates coordinates = PackageUrls.mavenCoordinates(
                "pkg:maven/org.postgresql/postgresql@42.7.13?type=jar&classifier=sources#some/sub/path");

        assertThat(coordinates).isNotNull();
        assertThat(coordinates.artifactId()).isEqualTo("postgresql");
        assertThat(coordinates.version()).isEqualTo("42.7.13");
        assertThat(coordinates.repositoryUrl()).isNull();
    }

    @Test
    void preservesValidRepositoryUrlQualifierAndNormalizesComparisonForms() {
        MavenCoordinates google = PackageUrls.mavenCoordinates(
                "pkg:maven/com.android.tools.build/gradle@8.2.0?type=jar&repository_url=https%3A%2F%2Fmaven.google.com%2F#sub");
        MavenCoordinates central = PackageUrls.mavenCoordinates(
                "pkg:maven/org.springframework/spring-core@7.0.9?REPOSITORY_URL=https://repo.maven.apache.org/maven2/");
        MavenCoordinates invalidRepo = PackageUrls.mavenCoordinates(
                "pkg:maven/org.example/sample@1.0.0?repository_url=ftp://invalid.example.com&classifier=tests");
        MavenCoordinates credentialRepo = PackageUrls.mavenCoordinates(
                "pkg:maven/org.example/sample@1.0.0?repository_url=https://user:secret@repo.example.com/maven2");

        assertThat(google).isNotNull();
        assertThat(google.repositoryUrl()).isEqualTo("https://maven.google.com/");
        assertThat(PackageUrls.normalizeRepositoryUrl(google.repositoryUrl())).isEqualTo("https://maven.google.com");
        assertThat(PackageUrls.normalizeRepositoryUrl("https://MAVEN.GOOGLE.COM:443/"))
                .isEqualTo("https://maven.google.com");
        assertThat(PackageUrls.isMavenCentralUrl(google.repositoryUrl())).isFalse();

        assertThat(central).isNotNull();
        assertThat(PackageUrls.isMavenCentralUrl(central.repositoryUrl())).isTrue();
        assertThat(PackageUrls.isMavenCentralUrl("https://repo1.maven.org/maven2"))
                .isTrue();

        assertThat(invalidRepo).isEqualTo(new MavenCoordinates("org.example", "sample", "1.0.0"));
        assertThat(credentialRepo).isEqualTo(new MavenCoordinates("org.example", "sample", "1.0.0"));
    }

    @Test
    void acceptsAVersionContainingAQualifierSuffix() {
        MavenCoordinates coordinates =
                PackageUrls.mavenCoordinates("pkg:maven/org.hibernate.orm/hibernate-core@7.4.5.Final");

        assertThat(coordinates).isNotNull();
        assertThat(coordinates.groupId()).isEqualTo("org.hibernate.orm");
        assertThat(coordinates.version()).isEqualTo("7.4.5.Final");
    }

    @Test
    void treatsThePurlTypeAsCaseInsensitive() {
        assertThat(PackageUrls.mavenCoordinates("PKG:MAVEN/org.example/sample@1.0.0"))
                .isEqualTo(new MavenCoordinates("org.example", "sample", "1.0.0"));
    }

    @Test
    void decodesPercentEncodedSegmentsAndPreservesLiteralPlusInVersions() {
        MavenCoordinates encoded = PackageUrls.mavenCoordinates("pkg:maven/org.example/sample@1.0.0%2Bbuild.7");
        MavenCoordinates literal = PackageUrls.mavenCoordinates("pkg:maven/org.example/sample@1.0.0+build.7");

        assertThat(encoded).isNotNull();
        assertThat(encoded.version()).isEqualTo("1.0.0+build.7");
        assertThat(literal).isNotNull();
        assertThat(literal.version()).isEqualTo("1.0.0+build.7");
    }

    @Test
    void keepsRawTextWhenPercentEncodingIsMalformed() {
        MavenCoordinates coordinates = PackageUrls.mavenCoordinates("pkg:maven/org.example/sam%ZZple@1.0.0");

        assertThat(coordinates).isNotNull();
        assertThat(coordinates.artifactId()).isEqualTo("sam%ZZple");
    }

    @Test
    void flattensAMultiSegmentNamespaceIntoAGroupId() {
        // Maven namespaces are single-segment in practice, but a producer may still slash-separate them.
        assertThat(PackageUrls.mavenCoordinates("pkg:maven/org/example/sample@1.0.0"))
                .isEqualTo(new MavenCoordinates("org.example", "sample", "1.0.0"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(
            strings = {
                "pkg:npm/left-pad@1.3.0",
                "pkg:maven/org.example/sample",
                "pkg:maven/sample@1.0.0",
                "pkg:maven/org.example/@1.0.0",
                "pkg:maven//sample@1.0.0",
                "pkg:maven/org.example//sample@1.0.0",
                "pkg:maven/org.example/bad%3Aname@1.0.0",
                "pkg:maven/org.example/sample@",
                "pkg:maven/",
                "not a purl"
            })
    void returnsNullForAnythingThatIsNotACompleteMavenPurl(String purl) {
        assertThat(PackageUrls.mavenCoordinates(purl)).isNull();
    }
}
