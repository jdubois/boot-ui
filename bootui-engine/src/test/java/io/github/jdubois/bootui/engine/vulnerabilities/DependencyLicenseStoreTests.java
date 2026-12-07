package io.github.jdubois.bootui.engine.vulnerabilities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DependencyLicenseStoreTests {

    @Test
    void roundTripsEvidenceAndIncompleteMetadataWithoutFilesystemPaths() throws Exception {
        DependencyLicensesDto license = LocalLicenseEvidence.fromCandidates(
                List.of(new LocalLicenseEvidence.Candidate("Apache License, Version 2.0", null)),
                LocalLicenseEvidence.POM);
        DependencyLicensesDto adjacent = LocalLicenseEvidence.fromCandidates(
                List.of(new LocalLicenseEvidence.Candidate("The Apache License, Version 2.0", null)),
                LocalLicenseEvidence.ADJACENT_POM);
        Map<String, DependencyLicensesDto> captured = Map.of(
                "com.example:widget:1.0",
                license,
                "io.opentelemetry:opentelemetry-api:1.0",
                adjacent,
                "com.example:unreadable:1.0",
                new DependencyLicensesDto(List.of(), true),
                "com.example:missing:1.0",
                DependencyLicensesDto.unknown());

        byte[] bytes = DependencyLicenseStore.encode(new DependencyLicenseStore.Capture(captured, true));

        var decoded = DependencyLicenseStore.read(new ByteArrayInputStream(bytes));
        assertThat(decoded.incomplete()).isTrue();
        assertThat(decoded.entries())
                .containsEntry("com.example:widget:1.0", license)
                .containsEntry("io.opentelemetry:opentelemetry-api:1.0", adjacent)
                .containsEntry("com.example:unreadable:1.0", new DependencyLicensesDto(List.of(), true))
                .doesNotContainKey("com.example:missing:1.0");
    }

    @Test
    void rejectsCorruptAndOversizedResources() {
        assertThatThrownBy(() -> DependencyLicenseStore.read(new ByteArrayInputStream(new byte[] {1, 2, 3})))
                .isInstanceOf(IOException.class);
        assertThatThrownBy(() -> DependencyLicenseStore.read(
                        new ByteArrayInputStream(new byte[DependencyLicenseStore.MAX_RESOURCE_BYTES + 1])))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("size limit");
    }
}
