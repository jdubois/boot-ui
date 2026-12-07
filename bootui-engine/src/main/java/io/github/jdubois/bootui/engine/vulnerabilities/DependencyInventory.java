package io.github.jdubois.bootui.engine.vulnerabilities;

import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A dependency provider's resolved inventory together with how much of the running application's real JAR
 * set that inventory accounts for, and any unambiguous PURL {@code repository_url} provenance per
 * {@code groupId:artifactId:version} coordinate.
 *
 * <p>Kept separate from the bare {@link DependencyProvider#dependencies()} list so a provider that
 * <em>can</em> enumerate the application's archives (the Spring classpath catalogue) reports its blind spot,
 * while one whose inventory comes from a build-time model (Quarkus) reports complete coverage only when that
 * model was captured and decoded whole.</p>
 */
public record DependencyInventory(
        List<DependencyDto> dependencies, DependencyCoverageDto coverage, Map<String, String> repositoryUrls) {

    public DependencyInventory {
        dependencies = dependencies == null ? List.of() : List.copyOf(dependencies);
        coverage = coverage == null ? DependencyCoverageDto.unavailable() : coverage;
        if (repositoryUrls == null || repositoryUrls.isEmpty()) {
            repositoryUrls = Map.of();
        } else {
            Map<String, String> copy = new LinkedHashMap<>();
            for (Map.Entry<String, String> entry : repositoryUrls.entrySet()) {
                if (entry.getKey() != null
                        && !entry.getKey().isBlank()
                        && entry.getValue() != null
                        && PackageUrls.normalizeRepositoryUrl(entry.getValue()) != null) {
                    copy.put(entry.getKey(), entry.getValue().trim());
                }
            }
            repositoryUrls = Collections.unmodifiableMap(copy);
        }
    }

    public DependencyInventory(List<DependencyDto> dependencies, DependencyCoverageDto coverage) {
        this(dependencies, coverage, Map.of());
    }

    /** An inventory that is complete by construction: every dependency is known, nothing was probed. */
    public static DependencyInventory complete(List<DependencyDto> dependencies) {
        List<DependencyDto> resolved = dependencies == null ? List.of() : dependencies;
        return new DependencyInventory(resolved, DependencyCoverageDto.complete(resolved.size()), Map.of());
    }

    /** Returns the recorded repository URL for {@code dependency}, or {@code null} when unknown/unqualified. */
    public String repositoryUrl(DependencyDto dependency) {
        if (dependency == null || dependency.packageName() == null || dependency.version() == null) {
            return null;
        }
        return repositoryUrls.get(dependency.packageName() + ":" + dependency.version());
    }
}
