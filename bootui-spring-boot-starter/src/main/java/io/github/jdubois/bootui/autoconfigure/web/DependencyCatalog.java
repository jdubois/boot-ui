package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.core.dto.DependencyAssessmentDto;
import io.github.jdubois.bootui.core.dto.DependencyCoverageDto;
import io.github.jdubois.bootui.core.dto.DependencyDto;
import io.github.jdubois.bootui.core.dto.DependencyLicensesDto;
import io.github.jdubois.bootui.engine.javaagent.AgentJars;
import io.github.jdubois.bootui.engine.support.BlankStrings;
import io.github.jdubois.bootui.engine.vulnerabilities.ArchiveNames;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyInventory;
import io.github.jdubois.bootui.engine.vulnerabilities.DependencyProvider;
import io.github.jdubois.bootui.engine.vulnerabilities.FirstPartyArchives;
import io.github.jdubois.bootui.engine.vulnerabilities.LocalLicenseEvidence;
import io.github.jdubois.bootui.engine.vulnerabilities.PackageUrls;
import io.github.jdubois.bootui.engine.vulnerabilities.ZipDirectory;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.ManagementFactory;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Resolves the running Spring application's dependency inventory, and reports how much of its real JAR set
 * that inventory actually covers.
 *
 * <p>Coordinates are resolved from three local sources, in decreasing order of authority:</p>
 *
 * <ol>
 *   <li>the application's embedded <a href="https://cyclonedx.org/">CycloneDX</a> SBOM
 *       ({@code META-INF/sbom/application.cdx.json}, the file Spring Boot's {@code /actuator/sbom} serves),
 *       whose {@code purl} values carry the {@code groupId};</li>
 *   <li>{@code META-INF/maven/*}{@code /*}{@code /pom.properties} descriptors on the classpath;</li>
 *   <li>the {@code java.class.path} entries, read through the Maven repository directory layout or an
 *       adjacent {@code .pom}, and otherwise unidentified local JARs in the standard Gradle module cache.</li>
 * </ol>
 *
 * <p>An SBOM component declared not shipped ({@code scope: "excluded"}, or the
 * {@code cdx:maven:package:test=true} property the CycloneDX Gradle plugin sets on the test-classpath libraries
 * it lists by default) is left out of the inventory unless the archive census below finds its JAR, so a
 * test-only library is never scanned as an application dependency, yet a mislabeled shipped one still is.</p>
 *
 * <p>The SBOM matters because sources 2 and 3 leave a large, security-relevant hole. Many artifacts are
 * published with no Maven descriptor at all (Spring Framework, Spring Boot, Spring Security,
 * {@code tomcat-embed-*}, {@code hibernate-core}, {@code kotlin-stdlib}, the PostgreSQL driver, and the
 * {@code opentelemetry-*} and {@code micrometer-*} families among them), and inside a repackaged fat JAR
 * source 3 is dead too, because {@code java.class.path} is then just the application archive. No JAR
 * manifest header carries a {@code groupId} &mdash; {@code Implementation-Title} is a display name as often
 * as an artifact id, and {@code Implementation-Vendor-Id} is not a group id &mdash; so an application
 * without an SBOM or a recognized repository/cache path genuinely cannot resolve those artifacts locally.</p>
 *
 * <p>That is why the catalogue also takes a census of the application's real archives ({@code BOOT-INF/lib/}
 * entries inside a repackaged JAR or WAR, classpath and application-classloader JARs otherwise) and reports
 * every archive it could not attribute to a resolved coordinate as {@link DependencyCoverageDto#INCOMPLETE}
 * coverage. A scan covering part of the classpath is then visibly partial instead of rendering as a green,
 * full-coverage result. When
 * the census itself cannot run &mdash; no enumerable classpath or classloader archives, as under a native image
 * &mdash; coverage is reported {@link DependencyCoverageDto#UNAVAILABLE} rather than assumed complete.</p>
 *
 * <p>Two kinds of archive are never in an SBOM yet are not a coverage gap, so an archive left unidentified
 * is inspected (manifest and entry names only) before being reported: the application's own module JARs of a
 * multi-module build, whose every class lives in the application's base packages and which a Spring Boot
 * layers index (when present) places in its {@code application} layer, are counted as first-party
 * ({@link FirstPartyArchives}); and {@code spring-boot-jarmode-tools}, which Spring Boot adds at
 * packaging time, is identified from its manifest.</p>
 *
 * <p>Every source fails soft: an unreadable descriptor, a malformed SBOM, or an unreadable archive is logged
 * and skipped without discarding the entries that did resolve.</p>
 */
public final class DependencyCatalog implements DependencyProvider {

    private static final String MAVEN_PROPERTIES_PATTERN = "classpath*:META-INF/maven/*/*/pom.properties";

    /** The two SBOM locations Spring Boot's {@code SbomEndpoint} recognizes for the application BOM. */
    static final List<String> SBOM_PATTERNS =
            List.of("classpath*:META-INF/sbom/application.cdx.json", "classpath*:META-INF/sbom/bom.json");

    private static final String MAVEN_METADATA_MARKER = "!/META-INF/maven/";

    /** Manifest attribute Spring Boot's repackaging writes, naming the nested library directory. */
    private static final String SPRING_BOOT_LIB_ATTRIBUTE = "Spring-Boot-Lib";

    private static final List<String> DEFAULT_NESTED_LIBRARY_PREFIXES = List.of("BOOT-INF/lib/", "WEB-INF/lib/");

    /** Manifest attribute Spring Boot's repackaging writes, naming the layers index. */
    private static final String SPRING_BOOT_LAYERS_INDEX = "Spring-Boot-Layers-Index";

    private static final List<String> DEFAULT_LAYERS_INDEXES = List.of("BOOT-INF/layers.idx", "WEB-INF/layers.idx");

    /** Upper bound on a nested archive's manifest, the only nested content ever inflated. */
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;

    /** Upper bound on the archive names carried in the report; the reported counts stay exact regardless. */
    static final int MAX_UNIDENTIFIED_ARCHIVES = 200;

    /** Upper bound on SBOM components read, so a pathological BOM cannot stall a panel load. */
    private static final int MAX_SBOM_COMPONENTS = 10_000;

    /** Hard byte cap on an embedded CycloneDX SBOM stream before JSON parsing. */
    static final int MAX_SBOM_BYTES = 16 * 1024 * 1024;

    /** Maximum CycloneDX component nesting depth traversed iteratively. */
    static final int MAX_SBOM_COMPONENT_DEPTH = 32;

    /** CycloneDX property-taxonomy name marking a test-only package; see {@link #isNotShipped}. */
    private static final String TEST_PACKAGE_PROPERTY = "cdx:maven:package:test";

    private static final System.Logger LOGGER = System.getLogger(DependencyCatalog.class.getName());

    /** The only Spring Boot packaging-time artifact identified from its manifest; see {@link #bootArtifact}. */
    static final String JARMODE_TOOLS_ARTIFACT_ID = "spring-boot-jarmode-tools";

    private static final String JARMODE_TOOLS_PACKAGE = "org/springframework/boot/jarmode/tools/";

    private static final String JARMODE_TOOLS_TITLE = "Spring Boot Jarmode Tools";

    private static final String SPRING_BOOT_GROUP_ID = "org.springframework.boot";

    private static final String BOOT_MANIFEST_SOURCE = "Spring Boot manifest";

    // Gradle strips leading zeroes from SHA-1 directory names; this checks layout, not content.
    private static final Pattern GRADLE_CACHE_HASH = Pattern.compile("[1-9a-f][0-9a-f]{0,39}");

    private static final Pattern GRADLE_COORDINATE_SEGMENT = Pattern.compile("[A-Za-z0-9_-]+(?:\\.[A-Za-z0-9_-]+)*");

    private static final Pattern GRADLE_VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+\\-]*");

    private final ResourcePatternResolver resolver;

    private final Supplier<List<String>> basePackages;

    private final Supplier<Set<Path>> agentJars;

    private final ObjectMapper objectMapper = new ObjectMapper();

    DependencyCatalog() {
        this(new PathMatchingResourcePatternResolver());
    }

    DependencyCatalog(ResourcePatternResolver resolver) {
        this(resolver, List::of);
    }

    /**
     * @param basePackages the application's base packages, read live on every inventory; archives whose every
     *     class lives in them are reported as first-party rather than unidentified
     */
    DependencyCatalog(ResourcePatternResolver resolver, Supplier<List<String>> basePackages) {
        this(resolver, basePackages, DependencyCatalog::jvmAgentJars);
    }

    /**
     * @param agentJars the BootUI agent jars the JVM was started with, which a {@code -javaagent} flag also appends to
     *     {@code java.class.path}: labelled {@value AgentJars#LABEL}, never counted as an application library
     */
    DependencyCatalog(
            ResourcePatternResolver resolver, Supplier<List<String>> basePackages, Supplier<Set<Path>> agentJars) {
        this.resolver = resolver;
        this.basePackages = basePackages == null ? List::of : basePackages;
        this.agentJars = agentJars == null ? Set::of : agentJars;
    }

    /**
     * The application's dependency catalogue, as the Dependencies advisor reads it, for another panel: Code
     * Inventory matches it to the jars the BootUI agent saw define classes ({@code docs/PLAN-v2.md} §5.15).
     *
     * @param basePackages the application's base packages, read live on every inventory
     */
    public static DependencyProvider forApplication(Supplier<List<String>> basePackages) {
        return new DependencyCatalog(new PathMatchingResourcePatternResolver(), basePackages);
    }

    /** The catalogue bound to its application's loader, including when read from a background thread without a TCCL. */
    public static DependencyProvider forApplication(Supplier<List<String>> basePackages, ClassLoader loader) {
        return new DependencyCatalog(new PathMatchingResourcePatternResolver(loader), basePackages);
    }

    @Override
    public List<DependencyDto> dependencies() {
        return inventory().dependencies();
    }

    @Override
    public DependencyInventory inventory() {
        Map<String, DependencyDto> dependencies = new LinkedHashMap<>();
        Set<String> identifiedArchives = new LinkedHashSet<>();
        Set<String> runtimeConfirmedKeys = new LinkedHashSet<>();

        Set<Path> agents = agentJars();
        ArchiveCensus census = archiveCensus(agents);
        List<CensusArchive> archives = census.archives();
        SbomComponents sbom = sbomComponents(census.repackagedArchives());
        for (DependencyDto dependency : sbom.shipped()) {
            dependencies.putIfAbsent(key(dependency), dependency);
        }
        List<DependencyDto> appLocationDependencies = new ArrayList<>();
        for (Resource resource : resources(MAVEN_PROPERTIES_PATTERN)) {
            DependencyDto dependency = dependency(resource);
            if (dependency == null) {
                continue;
            }
            String owner = owningArchive(resource);
            if (owner != null) {
                identifiedArchives.add(owner);
            }
            if (sbom.applicationPackages().contains(dependency.packageName())) {
                continue;
            }
            if (isApplicationDescriptor(resource, census.repackagedArchives())) {
                appLocationDependencies.add(dependency);
                continue;
            }
            String dependencyKey = key(dependency);
            runtimeConfirmedKeys.add(dependencyKey);
            dependencies.putIfAbsent(dependencyKey, dependency);
        }
        long distinctAppPackages = appLocationDependencies.stream()
                .map(DependencyDto::packageName)
                .distinct()
                .count();
        if (distinctAppPackages > 1) {
            List<String> packages = applicationBasePackages();
            for (DependencyDto dependency : appLocationDependencies) {
                if (!isHostCoordinate(dependency, census.repackagedArchives(), packages)) {
                    String dependencyKey = key(dependency);
                    runtimeConfirmedKeys.add(dependencyKey);
                    dependencies.putIfAbsent(dependencyKey, dependency);
                }
            }
        }
        for (DependencyDto dependency : javaClassPathDependencies(agents)) {
            if (!sbom.applicationPackages().contains(dependency.packageName())) {
                String dependencyKey = key(dependency);
                runtimeConfirmedKeys.add(dependencyKey);
                dependencies.putIfAbsent(dependencyKey, dependency);
            }
        }
        List<DependencyDto> previouslyResolved = List.copyOf(dependencies.values());
        Set<CensusArchive> pathIdentifiedArchives = new HashSet<>();
        for (CensusArchive archive : archives) {
            if (archive.shadowed()
                    || archive.nestedEntry() != null
                    || archive.name().startsWith(JARMODE_TOOLS_ARTIFACT_ID + "-")
                    || identifiedArchives.contains(archive.name())
                    || isIdentified(archive.name(), previouslyResolved)) {
                continue;
            }
            DependencyDto dependency = dependencyFromGradleCache(archive);
            if (dependency == null) {
                dependency = dependencyFromLoaderRepository(archive);
            }
            if (dependency != null && !sbom.applicationPackages().contains(dependency.packageName())) {
                String dependencyKey = key(dependency);
                runtimeConfirmedKeys.add(dependencyKey);
                dependencies.putIfAbsent(dependencyKey, dependency);
                pathIdentifiedArchives.add(archive);
            }
        }

        // An identified path archive cannot also vouch for an excluded component's other coordinate.
        List<CensusArchive> sbomRescueArchives = archives.stream()
                .filter(archive -> !pathIdentifiedArchives.contains(archive))
                .toList();
        for (DependencyDto dependency : sbom.notShipped()) {
            if (!dependencies.containsKey(key(dependency))
                    && !sbom.applicationPackages().contains(dependency.packageName())
                    && isShipped(dependency, sbomRescueArchives)) {
                String dependencyKey = key(dependency);
                runtimeConfirmedKeys.add(dependencyKey);
                dependencies.put(dependencyKey, dependency);
            }
        }

        DependencyCoverageDto coverage = coverage(archives, dependencies, identifiedArchives);
        reconcileWithCompleteCensus(dependencies, sbom, runtimeConfirmedKeys, archives, coverage);
        addArchiveLicenses(dependencies, archives);
        List<DependencyDto> resolved = dependencies.values().stream()
                .sorted(Comparator.comparing(DependencyDto::packageName).thenComparing(DependencyDto::version))
                .toList();
        Map<String, String> resolvedRepositoryUrls = new LinkedHashMap<>();
        for (String dependencyKey : dependencies.keySet()) {
            String repositoryUrl = sbom.repositoryUrls().get(dependencyKey);
            if (repositoryUrl != null) {
                resolvedRepositoryUrls.put(dependencyKey, repositoryUrl);
            }
        }
        return new DependencyInventory(resolved, coverage, resolvedRepositoryUrls);
    }

    /**
     * Reconciles SBOM-only {@code scope: "optional"} components and duplicate-coordinate SBOM version
     * conflicts against the runtime archive census strictly when {@code coverage.status()} is
     * {@link DependencyCoverageDto#COMPLETE}. When any archive is unidentified or the census is
     * unavailable, nothing is removed so a shaded or custom-named archive never causes a shipped
     * dependency to be dropped.
     */
    private static void reconcileWithCompleteCensus(
            Map<String, DependencyDto> dependencies,
            SbomComponents sbom,
            Set<String> runtimeConfirmedKeys,
            List<CensusArchive> archives,
            DependencyCoverageDto coverage) {
        if (!DependencyCoverageDto.COMPLETE.equals(coverage.status())) {
            return;
        }
        dependencies
                .entrySet()
                .removeIf(entry -> sbom.optionalKeys().contains(entry.getKey())
                        && !isConfirmedAtRuntime(entry.getValue(), runtimeConfirmedKeys, archives));
        Map<String, List<DependencyDto>> byPackage = new LinkedHashMap<>();
        for (DependencyDto dependency : dependencies.values()) {
            byPackage
                    .computeIfAbsent(dependency.packageName(), ignored -> new ArrayList<>())
                    .add(dependency);
        }
        for (List<DependencyDto> group : byPackage.values()) {
            if (group.size() < 2) {
                continue;
            }
            boolean anyConfirmed = group.stream()
                    .anyMatch(dependency -> isConfirmedAtRuntime(dependency, runtimeConfirmedKeys, archives));
            if (!anyConfirmed) {
                continue;
            }
            for (DependencyDto dependency : group) {
                String dependencyKey = key(dependency);
                if (sbom.shippedByKey().containsKey(dependencyKey)
                        && !isConfirmedAtRuntime(dependency, runtimeConfirmedKeys, archives)) {
                    dependencies.remove(dependencyKey);
                }
            }
        }
    }

    private static boolean isConfirmedAtRuntime(
            DependencyDto dependency, Set<String> runtimeConfirmedKeys, List<CensusArchive> archives) {
        return runtimeConfirmedKeys.contains(key(dependency)) || isShipped(dependency, archives);
    }

    private static String key(DependencyDto dependency) {
        return dependency.packageName() + ":" + dependency.version();
    }

    private void addArchiveLicenses(Map<String, DependencyDto> dependencies, List<CensusArchive> archives) {
        Map<String, List<DependencyDto>> byBaseName = new HashMap<>();
        for (DependencyDto dependency : dependencies.values()) {
            byBaseName
                    .computeIfAbsent(dependency.artifactId() + "-" + dependency.version(), ignored -> new ArrayList<>())
                    .add(dependency);
        }
        Map<String, DependencyLicensesDto> evidenceByKey = new HashMap<>();
        try (OuterArchives outers = new OuterArchives()) {
            for (CensusArchive archive : archives) {
                if (archive.shadowed() || !archive.name().endsWith(".jar")) {
                    continue;
                }
                String baseName = archive.name().substring(0, archive.name().length() - 4);
                Set<DependencyDto> matches = new LinkedHashSet<>();
                for (int end = baseName.length(); end > 0; end--) {
                    if (end != baseName.length() && baseName.charAt(end) != '-') {
                        continue;
                    }
                    for (DependencyDto candidate : byBaseName.getOrDefault(baseName.substring(0, end), List.of())) {
                        if (ArchiveNames.matches(archive.name(), candidate.artifactId(), candidate.version())) {
                            matches.add(candidate);
                        }
                    }
                }
                if (matches.size() != 1) {
                    continue;
                }
                DependencyDto dependency = matches.iterator().next();
                if (!dependency.license().entries().isEmpty()) {
                    continue;
                }
                if (archive.nestedEntry() == null) {
                    DependencyDto pathIdentity = dependencyFromGradleCache(archive);
                    if (pathIdentity == null) {
                        pathIdentity =
                                dependencyFromClassPathEntry(archive.file().toString());
                    }
                    if (pathIdentity != null && !key(pathIdentity).equals(key(dependency))) {
                        continue;
                    }
                }
                DependencyLicensesDto evidence = archiveLicenses(archive, dependency, outers);
                evidenceByKey.merge(key(dependency), evidence, LocalLicenseEvidence::merge);
            }
        }
        evidenceByKey.forEach((key, evidence) -> {
            DependencyDto dependency = dependencies.get(key);
            dependencies.put(
                    key,
                    dependency.withLicense(new DependencyLicensesDto(
                            evidence.entries(), dependency.license().incomplete() || evidence.incomplete())));
        });
    }

    private DependencyLicensesDto archiveLicenses(
            CensusArchive archive, DependencyDto dependency, OuterArchives outers) {
        if (archive.nestedEntry() == null) {
            return LocalLicenseEvidence.readJar(
                    archive.file(), dependency.groupId(), dependency.artifactId(), dependency.version());
        }
        try {
            JarFile outer = outers.open(archive.file());
            JarEntry nested = outer.getJarEntry(archive.nestedEntry());
            if (nested == null || nested.getMethod() != ZipEntry.STORED || nested.getSize() < 0) {
                throw new IOException("Nested archive is not stored");
            }
            ZipDirectory.Source source = offset -> {
                InputStream input = outer.getInputStream(nested);
                try {
                    input.skipNBytes(offset);
                    return input;
                } catch (IOException | RuntimeException ex) {
                    input.close();
                    throw ex;
                }
            };
            Map<String, ZipDirectory.Entry> entries = new HashMap<>();
            for (ZipDirectory.Entry entry : ZipDirectory.read(source, nested.getSize())) {
                entries.putIfAbsent(entry.name(), entry);
            }
            return LocalLicenseEvidence.read(
                    (name, maxBytes) -> {
                        ZipDirectory.Entry entry = entries.get(name);
                        return entry == null ? null : ZipDirectory.readEntry(source, entry, maxBytes);
                    },
                    dependency.groupId(),
                    dependency.artifactId());
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not read licence metadata from {0}: {1}",
                    archive.name(),
                    ex.getMessage());
            return new DependencyLicensesDto(List.of(), true);
        }
    }

    // -----------------------------------------------------------------------------------------------
    // Coverage
    // -----------------------------------------------------------------------------------------------

    /**
     * Compares the resolved coordinates against the application's real archive census. An archive counts as
     * identified when a Maven descriptor was read from inside it, or when its file name is the one Maven
     * would publish for a resolved coordinate.
     *
     * <p>Only an archive still unidentified after that is opened, and only to read its manifest and entry
     * names: a Spring Boot packaging-time artifact is identified from its manifest (and added to
     * {@code dependencies}, so it is scanned too), and an archive whose every class lives in the application's
     * base packages is reported as first-party. Anything else stays unidentified.</p>
     */
    private DependencyCoverageDto coverage(
            List<CensusArchive> archives, Map<String, DependencyDto> dependencies, Set<String> identifiedArchives) {
        if (archives.isEmpty()) {
            return DependencyCoverageDto.unavailable();
        }
        List<DependencyDto> resolved = List.copyOf(dependencies.values());
        List<String> packages = applicationBasePackages();
        List<String> unidentified = new ArrayList<>();
        List<String> firstParty = new ArrayList<>();
        try (OuterArchives outers = new OuterArchives()) {
            for (CensusArchive archive : archives) {
                if (!archive.shadowed()
                        && (identifiedArchives.contains(archive.name()) || isIdentified(archive.name(), resolved))) {
                    continue;
                }
                switch (inspect(archive, packages, dependencies, outers)) {
                    case IDENTIFIED -> {
                        // Added to the inventory by inspect.
                    }
                    case FIRST_PARTY -> firstParty.add(archive.name());
                    case UNIDENTIFIED -> unidentified.add(archive.name());
                }
            }
        }
        unidentified.sort(String.CASE_INSENSITIVE_ORDER);
        firstParty.sort(String.CASE_INSENSITIVE_ORDER);
        return DependencyCoverageDto.of(
                archives.size(),
                unidentified.size(),
                unidentified.stream().limit(MAX_UNIDENTIFIED_ARCHIVES).toList(),
                firstParty.size(),
                firstParty.stream().limit(MAX_UNIDENTIFIED_ARCHIVES).toList());
    }

    /**
     * Whether the archive census holds the JAR Maven would publish for {@code dependency}: the evidence that
     * overrides an SBOM marking it as not shipped.
     */
    private static boolean isShipped(DependencyDto dependency, List<CensusArchive> archives) {
        for (CensusArchive archive : archives) {
            if (ArchiveNames.matches(archive.name(), dependency.artifactId(), dependency.version())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIdentified(String archive, List<DependencyDto> resolved) {
        for (DependencyDto dependency : resolved) {
            if (ArchiveNames.matches(archive, dependency.artifactId(), dependency.version())) {
                return true;
            }
        }
        return false;
    }

    private List<String> applicationBasePackages() {
        try {
            return FirstPartyArchives.basePackages(basePackages.get());
        } catch (RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not determine the application base packages for first-party archives: {0}",
                    ex.getMessage());
            return List.of();
        }
    }

    private enum Attribution {
        IDENTIFIED,
        FIRST_PARTY,
        UNIDENTIFIED
    }

    /**
     * Classifies an archive the coordinate sources could not attribute, reading only its manifest and entry
     * names. An on-disk archive is read through its central directory. A nested {@code BOOT-INF/lib/} archive
     * must be stored uncompressed, as Spring Boot writes it: only its central directory is read by offset
     * ({@link ZipDirectory}), nothing is inflated except a bounded manifest, and the outer archive is opened once
     * per census. An archive a layers index assigns outside the {@code application} layer is never first-party.
     * Any failure leaves the archive unidentified.
     */
    private Attribution inspect(
            CensusArchive archive,
            List<String> packages,
            Map<String, DependencyDto> dependencies,
            OuterArchives outers) {
        if (archive.shadowed()) {
            return Attribution.UNIDENTIFIED;
        }
        boolean bootCandidate = archive.name().startsWith(JARMODE_TOOLS_ARTIFACT_ID + "-");
        boolean firstPartyCandidate = !packages.isEmpty() && !Boolean.FALSE.equals(archive.applicationLayer());
        if (!bootCandidate && !firstPartyCandidate) {
            return Attribution.UNIDENTIFIED;
        }
        List<String> accepted = Boolean.TRUE.equals(archive.applicationLayer())
                ? FirstPartyArchives.applicationLayerPackages(packages)
                : packages;
        try {
            if (archive.nestedEntry() == null) {
                try (JarFile jar = new JarFile(archive.file().toFile(), false)) {
                    Manifest manifest = bootCandidate ? jar.getManifest() : null;
                    Iterable<String> names =
                            () -> jar.stream().map(JarEntry::getName).iterator();
                    return classify(archive.name(), manifest, firstPartyCandidate, names, accepted, dependencies);
                }
            }
            JarFile outer = outers.open(archive.file());
            JarEntry nested = outer.getJarEntry(archive.nestedEntry());
            if (nested == null || nested.getMethod() != ZipEntry.STORED || nested.getSize() < 0) {
                return Attribution.UNIDENTIFIED;
            }
            ZipDirectory.Source source = offset -> {
                InputStream input = outer.getInputStream(nested);
                try {
                    input.skipNBytes(offset);
                    return input;
                } catch (IOException | RuntimeException ex) {
                    input.close();
                    throw ex;
                }
            };
            List<ZipDirectory.Entry> entries = ZipDirectory.read(source, nested.getSize());
            Manifest manifest = bootCandidate ? manifest(source, entries) : null;
            List<String> names = entries.stream().map(ZipDirectory.Entry::name).toList();
            return classify(archive.name(), manifest, firstPartyCandidate, names, accepted, dependencies);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not inspect unidentified archive {0}: {1}",
                    archive.name(),
                    ex.getMessage());
            return Attribution.UNIDENTIFIED;
        }
    }

    private static Manifest manifest(ZipDirectory.Source source, List<ZipDirectory.Entry> entries) throws IOException {
        for (ZipDirectory.Entry entry : entries) {
            if (JarFile.MANIFEST_NAME.equalsIgnoreCase(entry.name())) {
                return new Manifest(
                        new ByteArrayInputStream(ZipDirectory.readEntry(source, entry, MAX_MANIFEST_BYTES)));
            }
        }
        return null;
    }

    /**
     * Whether the archive carries the jarmode tools and nothing else executable, so neither a manifest alone nor
     * a real tools class bundled with other code can claim the identity.
     */
    private static boolean containsJarmodeToolsClasses(Iterable<String> entryNames) {
        boolean tools = false;
        for (String name : entryNames) {
            if (name == null) {
                continue;
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jar") || lower.endsWith(".war") || lower.endsWith(".zip")) {
                return false;
            }
            if (name.endsWith(".class")) {
                if (!name.startsWith(JARMODE_TOOLS_PACKAGE)) {
                    return false;
                }
                tools = true;
            }
        }
        return tools;
    }

    private static Attribution classify(
            String archive,
            Manifest manifest,
            boolean firstPartyCandidate,
            Iterable<String> entryNames,
            List<String> packages,
            Map<String, DependencyDto> dependencies) {
        DependencyDto bootArtifact = bootArtifact(archive, manifest);
        if (bootArtifact != null && containsJarmodeToolsClasses(entryNames)) {
            dependencies.putIfAbsent(key(bootArtifact), bootArtifact);
            return Attribution.IDENTIFIED;
        }
        return firstPartyCandidate && FirstPartyArchives.isFirstParty(entryNames, packages)
                ? Attribution.FIRST_PARTY
                : Attribution.UNIDENTIFIED;
    }

    /** The repackaged archives opened during one census pass, each opened once and closed together. */
    private static final class OuterArchives implements AutoCloseable {

        private final Map<Path, JarFile> opened = new HashMap<>();

        private final Set<Path> failed = new HashSet<>();

        JarFile open(Path file) throws IOException {
            JarFile jar = opened.get(file);
            if (jar != null) {
                return jar;
            }
            if (failed.contains(file)) {
                throw new IOException("Unreadable archive " + file.getFileName());
            }
            try {
                jar = new JarFile(file.toFile(), false);
            } catch (IOException | RuntimeException ex) {
                failed.add(file);
                throw ex;
            }
            opened.put(file, jar);
            return jar;
        }

        @Override
        public void close() {
            for (JarFile jar : opened.values()) {
                try {
                    jar.close();
                } catch (IOException ex) {
                    // Nothing was written; a failed close does not affect the census result.
                }
            }
        }
    }

    /**
     * Identifies {@code spring-boot-jarmode-tools}, which Spring Boot's build plugins add to a packaged
     * application at packaging time: it is not a declared dependency, so it is never in the SBOM, and it
     * publishes no Maven descriptor. It is deliberately the only archive identified from a manifest, because
     * its group is fixed and its manifest names it exactly; the file name, {@code Implementation-Title}, and
     * {@code Implementation-Version} must all agree.
     */
    static DependencyDto bootArtifact(String archive, Manifest manifest) {
        if (manifest == null) {
            return null;
        }
        String title = BlankStrings.blankToNullTrimmed(
                manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_TITLE));
        String version = BlankStrings.blankToNullTrimmed(
                manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION));
        if (!JARMODE_TOOLS_TITLE.equals(title)
                || version == null
                || !archive.equals(JARMODE_TOOLS_ARTIFACT_ID + "-" + version + ".jar")) {
            return null;
        }
        return new DependencyDto(
                SPRING_BOOT_GROUP_ID,
                JARMODE_TOOLS_ARTIFACT_ID,
                version,
                SPRING_BOOT_GROUP_ID + ":" + JARMODE_TOOLS_ARTIFACT_ID,
                BOOT_MANIFEST_SOURCE,
                0,
                "NONE",
                List.of(),
                DependencyAssessmentDto.unknown());
    }

    /**
     * One archive of the census: its bare file name, the file it is read from, for a library nested in a
     * repackaged archive its entry name inside that file, and whether a Spring Boot layers index places it in the
     * {@code application} layer ({@code null} when no index describes it). {@code shadowed} marks a bare name
     * that another, different archive also carries: the census counts the name once, so inspecting only one copy
     * could vouch for code in the other, and such an archive is never first-party nor identified from its
     * manifest.
     */
    private record CensusArchive(
            String name, Path file, String nestedEntry, Boolean applicationLayer, boolean shadowed) {

        CensusArchive(String name, Path file, String nestedEntry, Boolean applicationLayer) {
            this(name, file, nestedEntry, applicationLayer, false);
        }

        boolean samePlace(CensusArchive other) {
            return file.equals(other.file) && java.util.Objects.equals(nestedEntry, other.nestedEntry);
        }

        CensusArchive asShadowed() {
            return new CensusArchive(name, file, nestedEntry, applicationLayer, true);
        }
    }

    private static void addToCensus(Map<String, CensusArchive> archives, CensusArchive archive) {
        CensusArchive existing = archives.get(archive.name());
        if (existing == null) {
            archives.put(archive.name(), archive);
        } else if (!existing.samePlace(archive) && !existing.shadowed()) {
            archives.put(archive.name(), existing.asShadowed());
        }
    }

    private record ArchiveCensus(List<CensusArchive> archives, Set<String> repackagedArchives) {}

    /**
     * The distinct JAR archives the application actually runs with, or an empty list when they cannot be
     * enumerated from either {@code java.class.path} or the application's classloader,
     * which is reported as unknown coverage rather than as a clean bill of health.
     */
    private ArchiveCensus archiveCensus(Set<Path> agents) {
        Map<String, CensusArchive> archives = new LinkedHashMap<>();
        Set<String> repackagedArchives = new LinkedHashSet<>();
        Map<Path, Optional<LayersIndex>> explodedIndexes = new HashMap<>();
        for (Path entry : archiveEntries()) {
            if (Files.isDirectory(entry) || isAgentJar(entry, agents)) {
                continue;
            }
            List<CensusArchive> nested = nestedLibraries(entry);
            if (nested != null) {
                // A repackaged archive is the application's own, not a third-party dependency: its nested
                // libraries are the real dependency set, and the outer archive is deliberately not counted.
                // This is also why the entry is inspected before its extension is considered: an executable
                // WAR is a classpath entry that is not itself a JAR.
                Path fileName = entry.getFileName();
                if (fileName != null) {
                    repackagedArchives.add(fileName.toString());
                }
                for (CensusArchive archive : nested) {
                    addToCensus(archives, archive);
                }
                continue;
            }
            String archive = ArchiveNames.jarFileName(entry.toString());
            if (archive != null) {
                addToCensus(
                        archives,
                        new CensusArchive(
                                archive, entry, null, explodedApplicationLayer(entry, archive, explodedIndexes)));
            }
        }
        return new ArchiveCensus(List.copyOf(archives.values()), Set.copyOf(repackagedArchives));
    }

    private Set<Path> archiveEntries() {
        Set<Path> entries = new LinkedHashSet<>();
        String classPath = System.getProperty("java.class.path", "");
        for (String entry : classPath.split(Pattern.quote(File.pathSeparator))) {
            if (!entry.isBlank()) {
                try {
                    entries.add(Path.of(entry.trim()).toAbsolutePath().normalize());
                } catch (IllegalArgumentException | SecurityException ex) {
                    LOGGER.log(
                            System.Logger.Level.DEBUG,
                            "Could not resolve classpath archive {0}: {1}",
                            entry,
                            ex.getMessage());
                }
            }
        }
        // An exploded JarLauncher adds library URLs to its loader, not to java.class.path.
        try {
            for (ClassLoader loader = resolver.getClassLoader(); loader != null; loader = loader.getParent()) {
                if (!(loader instanceof URLClassLoader urlLoader)) {
                    continue;
                }
                for (URL url : urlLoader.getURLs()) {
                    if (!"file".equals(url.getProtocol())
                            || (url.getAuthority() != null
                                    && !url.getAuthority().isEmpty())) {
                        continue;
                    }
                    try {
                        entries.add(Path.of(url.toURI()).toAbsolutePath().normalize());
                    } catch (URISyntaxException | IllegalArgumentException | SecurityException ex) {
                        LOGGER.log(
                                System.Logger.Level.DEBUG,
                                "Could not resolve classloader archive {0}: {1}",
                                url,
                                ex.getMessage());
                    }
                }
            }
        } catch (SecurityException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not enumerate application classloader archives: {0}",
                    ex.getMessage());
        }
        return entries;
    }

    /**
     * The {@code BOOT-INF/lib/} (or {@code WEB-INF/lib/}) archive names of a repackaged Spring Boot archive,
     * or {@code null} when {@code entry} is an ordinary library JAR, is unreadable, or does not exist.
     *
     * <p>Only the archive's central directory and manifest are read; nothing is extracted or decompressed,
     * and nesting is not recursed into, matching how Spring Boot repackaging actually lays an archive
     * out.</p>
     */
    private List<CensusArchive> nestedLibraries(Path entry) {
        File file = entry.toFile();
        if (!file.isFile()) {
            return null;
        }
        try (JarFile jarFile = new JarFile(file, false)) {
            List<String> prefixes = nestedLibraryPrefixes(jarFile);
            LayersIndex layers = null;
            List<CensusArchive> nested = new ArrayList<>();
            boolean layersRead = false;
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry jarEntry = entries.nextElement();
                if (jarEntry.isDirectory()) {
                    continue;
                }
                String name = jarEntry.getName();
                for (String prefix : prefixes) {
                    if (name.startsWith(prefix) && name.indexOf('/', prefix.length()) < 0) {
                        String archive = ArchiveNames.jarFileName(name);
                        if (archive != null) {
                            if (!layersRead) {
                                layers = repackagedLayersIndex(jarFile);
                                layersRead = true;
                            }
                            nested.add(new CensusArchive(
                                    archive, entry, name, layers == null ? null : layers.isApplication(name)));
                        }
                        break;
                    }
                }
            }
            return nested.isEmpty() ? null : nested;
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not inspect classpath archive {0} for nested libraries: {1}",
                    entry,
                    ex.getMessage());
            return null;
        }
    }

    /**
     * The layers index of a repackaged archive, {@code null} when it has none, or {@link LayersIndex#UNREADABLE}
     * when it has one that cannot be read.
     */
    private static LayersIndex repackagedLayersIndex(JarFile jarFile) {
        try {
            Manifest manifest = jarFile.getManifest();
            String declared = manifest == null
                    ? null
                    : BlankStrings.blankToNullTrimmed(
                            manifest.getMainAttributes().getValue(SPRING_BOOT_LAYERS_INDEX));
            for (String location : declared != null ? List.of(declared) : DEFAULT_LAYERS_INDEXES) {
                JarEntry index = jarFile.getJarEntry(location);
                if (index != null) {
                    try (InputStream input = jarFile.getInputStream(index)) {
                        return LayersIndex.read(input);
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(System.Logger.Level.DEBUG, "Could not read the layers index: {0}", ex.getMessage());
            return LayersIndex.UNREADABLE;
        }
        return null;
    }

    /**
     * Whether an extracted {@code BOOT-INF/lib/} archive is in the application layer of a Spring Boot layers
     * index, or {@code null} when the archive is not in an extracted layout or no index describes it.
     *
     * <p>Two layouts are recognized. When the layers of {@code jarmode=tools extract --layers} are copied into one
     * tree, as a layered image build does, the index sits next to the library at {@code BOOT-INF/layers.idx}.
     * When the extraction is used in place, each layer is its own {@code <layer>/BOOT-INF/} directory and only the
     * {@code application} one holds the index, so a library under a sibling layer directory is looked up in that
     * sibling's index and qualifies only if it is itself under {@code application/}.</p>
     */
    private static Boolean explodedApplicationLayer(Path jar, String archive, Map<Path, Optional<LayersIndex>> cache) {
        Path lib = jar.getParent();
        Path bootInf = lib == null ? null : lib.getParent();
        if (bootInf == null
                || lib.getFileName() == null
                || bootInf.getFileName() == null
                || !"lib".equalsIgnoreCase(lib.getFileName().toString())) {
            return null;
        }
        // Compared without case: a case-insensitive file system resolves a differently cased path to the same
        // extracted layout, and the index is always consulted under its canonical entry name.
        String infDirectory = bootInf.getFileName().toString().toUpperCase(Locale.ROOT);
        if (!"BOOT-INF".equals(infDirectory) && !"WEB-INF".equals(infDirectory)) {
            return null;
        }
        String entryName = infDirectory + "/lib/" + archive;
        Optional<LayersIndex> adjacent = cache.computeIfAbsent(bootInf, DependencyCatalog::explodedLayersIndex);
        if (adjacent.isPresent()) {
            return adjacent.get().isApplication(entryName);
        }
        Path layer = bootInf.getParent();
        Path root = layer == null ? null : layer.getParent();
        if (root == null || layer.getFileName() == null) {
            return null;
        }
        Optional<LayersIndex> sibling = cache.computeIfAbsent(
                root.resolve(LayersIndex.APPLICATION_LAYER).resolve(bootInf.getFileName()),
                DependencyCatalog::explodedLayersIndex);
        if (sibling.isEmpty()) {
            return null;
        }
        Boolean application = sibling.get().isApplication(entryName);
        return application == null
                ? null
                : application
                        && LayersIndex.APPLICATION_LAYER.equals(
                                layer.getFileName().toString());
    }

    /** The index in {@code bootInf}, empty when there is none, or {@link LayersIndex#UNREADABLE}. */
    private static Optional<LayersIndex> explodedLayersIndex(Path bootInf) {
        Path index = bootInf.resolve("layers.idx");
        if (!Files.isRegularFile(index)) {
            return Optional.empty();
        }
        try (InputStream input = Files.newInputStream(index)) {
            return Optional.of(LayersIndex.read(input));
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(System.Logger.Level.DEBUG, "Could not read the layers index {0}: {1}", index, ex.getMessage());
            return Optional.of(LayersIndex.UNREADABLE);
        }
    }

    private static List<String> nestedLibraryPrefixes(JarFile jarFile) {
        try {
            Manifest manifest = jarFile.getManifest();
            String declared = manifest == null
                    ? null
                    : BlankStrings.blankToNullTrimmed(
                            manifest.getMainAttributes().getValue(SPRING_BOOT_LIB_ATTRIBUTE));
            if (declared != null) {
                return List.of(declared.endsWith("/") ? declared : declared + "/");
            }
        } catch (IOException | RuntimeException ex) {
            // Fall through to the conventional prefixes; an unreadable manifest is not an error here.
        }
        return DEFAULT_NESTED_LIBRARY_PREFIXES;
    }

    /**
     * Whether a {@code pom.properties} resource comes from the host application's own classes directory
     * ({@code BOOT-INF/classes/}, {@code WEB-INF/classes/}, {@code target/classes/}, or {@code build/classes/})
     * or from the outer root of a repackaged application archive (outside {@code BOOT-INF/lib/} and
     * {@code WEB-INF/lib/}), which is the application itself rather than a third-party dependency.
     */
    private static boolean isApplicationDescriptor(Resource resource, Set<String> repackagedArchives) {
        String location = location(resource);
        if (location == null) {
            return false;
        }
        if (isApplicationClassesLocation(location)) {
            return true;
        }
        return isOuterRepackagedArchiveRoot(location, MAVEN_METADATA_MARKER, repackagedArchives);
    }

    private static boolean isHostCoordinate(
            DependencyDto dependency, Set<String> repackagedArchives, List<String> basePackages) {
        for (String archive : repackagedArchives) {
            if (ArchiveNames.matches(archive, dependency.artifactId(), dependency.version())
                    || archive.equalsIgnoreCase(dependency.artifactId() + ".jar")
                    || archive.regionMatches(
                            true,
                            0,
                            dependency.artifactId() + "-",
                            0,
                            dependency.artifactId().length() + 1)) {
                return true;
            }
        }
        String group = dependency.groupId();
        for (String basePackage : basePackages) {
            if (group.equals(basePackage)
                    || group.startsWith(basePackage + ".")
                    || basePackage.startsWith(group + ".")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isApplicationClassesLocation(String location) {
        return location.contains("/BOOT-INF/classes/")
                || location.contains("!BOOT-INF/classes/")
                || location.contains("/WEB-INF/classes/")
                || location.contains("!WEB-INF/classes/")
                || location.contains("/target/classes/")
                || location.contains("/build/classes/")
                || location.contains("/build/resources/main/");
    }

    private static boolean isOuterRepackagedArchiveRoot(
            String location, String markerToken, Set<String> repackagedArchives) {
        if (repackagedArchives.isEmpty()) {
            return false;
        }
        int marker = location.indexOf(markerToken);
        if (marker < 0) {
            return false;
        }
        String archivePart = location.substring(0, marker);
        if (archivePart.contains("!/") || archivePart.contains("/!")) {
            return false;
        }
        int slash = Math.max(archivePart.lastIndexOf('/'), archivePart.lastIndexOf('\\'));
        String archiveName = slash < 0 ? archivePart : archivePart.substring(slash + 1);
        return repackagedArchives.contains(archiveName);
    }

    private static boolean isHostSbomResource(Resource resource, Set<String> repackagedArchives) {
        String location = location(resource);
        if (location == null || isApplicationClassesLocation(location)) {
            return true;
        }
        if (!location.contains("!/") && !location.contains("/!")) {
            return true;
        }
        return isOuterRepackagedArchiveRoot(location, "!/META-INF/sbom/", repackagedArchives);
    }

    /**
     * The archive a classpath descriptor was read from, parsed out of its resource URL, or {@code null} for
     * a descriptor on an exploded directory classpath. This attributes a descriptor to its archive exactly,
     * rather than inferring it from coordinates that a shaded archive may not match.
     */
    private String owningArchive(Resource resource) {
        String location = location(resource);
        if (location == null) {
            return null;
        }
        int marker = location.indexOf(MAVEN_METADATA_MARKER);
        if (marker < 0) {
            return null;
        }
        return ArchiveNames.jarFileName(location.substring(0, marker));
    }

    /**
     * The resource's location as text. Spring Boot 3.2+ addresses a descriptor inside a repackaged archive
     * with a {@code jar:nested:} URL, which only resolves as a {@code URL} while Boot's protocol handler is
     * registered; falling back to the URI keeps attribution working regardless.
     */
    private static String location(Resource resource) {
        try {
            return resource.getURL().toString();
        } catch (IOException | RuntimeException ex) {
            // Not URL-addressable; try the URI below.
        }
        try {
            return resource.getURI().toString();
        } catch (IOException | RuntimeException ex) {
            return null;
        }
    }

    // -----------------------------------------------------------------------------------------------
    // CycloneDX SBOM
    // -----------------------------------------------------------------------------------------------

    /**
     * Reads the application's embedded CycloneDX SBOM, taking one dependency per Maven {@code purl}. This is
     * the only local source able to resolve the {@code groupId} of an artifact published without a Maven
     * descriptor, so it is what closes the classpath gap on a repackaged application.
     *
     * <p>A component the SBOM declares not shipped &mdash; CycloneDX {@code scope: "excluded"}, or the
     * {@code cdx:maven:package:test=true} property the CycloneDX Gradle plugin puts on test-classpath libraries
     * &mdash; is returned separately, together with every component nested in it, so that it is only inventoried
     * when the archive census proves its JAR is on the classpath after all.</p>
     */
    private SbomComponents sbomComponents(Set<String> repackagedArchives) {
        SbomComponents sbom = new SbomComponents(
                new LinkedHashMap<>(),
                new LinkedHashMap<>(),
                new LinkedHashSet<>(),
                new LinkedHashSet<>(),
                new LinkedHashSet<>(),
                new LinkedHashMap<>(),
                new LinkedHashSet<>(),
                new LinkedHashSet<>());
        for (String pattern : SBOM_PATTERNS) {
            for (Resource resource : resources(pattern)) {
                readSbom(resource, sbom, repackagedArchives);
            }
        }
        return sbom;
    }

    private void readSbom(Resource resource, SbomComponents sbom, Set<String> repackagedArchives) {
        JsonNode root;
        try (InputStream raw = resource.getInputStream();
                InputStream input = new BoundedSbomInputStream(raw, MAX_SBOM_BYTES)) {
            root = objectMapper.readTree(input);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not read the CycloneDX SBOM from {0}; continuing without it: {1}",
                    resource.getDescription(),
                    ex.getMessage());
            return;
        }
        if (root == null || !root.isObject()) {
            return;
        }
        // The host BOM's metadata.component is the application itself, not one of its dependencies: record its
        // package name so a classpath pom.properties for the host application does not re-add it. A dependency
        // JAR that ships its own embedded SBOM must not mark itself as the host application.
        if (isHostSbomResource(resource, repackagedArchives)) {
            String applicationPackage = applicationPackage(root.get("metadata"));
            if (applicationPackage != null) {
                sbom.applicationPackages().add(applicationPackage);
            }
        }
        collectSbomComponents(root.get("components"), sbom);
    }

    private static String applicationPackage(JsonNode metadata) {
        if (metadata == null || !metadata.isObject()) {
            return null;
        }
        JsonNode component = metadata.get("component");
        if (component == null || !component.isObject()) {
            return null;
        }
        JsonNode purl = component.get("purl");
        PackageUrls.MavenCoordinates coordinates =
                purl == null || !purl.isString() ? null : PackageUrls.mavenCoordinates(purl.stringValue());
        if (coordinates != null) {
            return coordinates.packageName();
        }
        JsonNode group = component.get("group");
        JsonNode name = component.get("name");
        String groupId =
                group != null && group.isString() ? BlankStrings.blankToNullTrimmed(group.stringValue()) : null;
        String artifactId =
                name != null && name.isString() ? BlankStrings.blankToNullTrimmed(name.stringValue()) : null;
        return groupId != null && artifactId != null ? groupId + ":" + artifactId : null;
    }

    private record ComponentFrame(
            Iterator<JsonNode> iterator, boolean parentNotShipped, boolean parentOptional, int depth) {}

    private void collectSbomComponents(JsonNode rootComponents, SbomComponents sbom) {
        if (rootComponents == null || !rootComponents.isArray()) {
            return;
        }
        Deque<ComponentFrame> stack = new ArrayDeque<>();
        stack.push(new ComponentFrame(rootComponents.iterator(), false, false, 1));
        while (!stack.isEmpty()) {
            if (sbom.size() >= MAX_SBOM_COMPONENTS) {
                return;
            }
            ComponentFrame frame = stack.peek();
            if (!frame.iterator().hasNext()) {
                stack.pop();
                continue;
            }
            JsonNode component = frame.iterator().next();
            if (component == null || !component.isObject()) {
                continue;
            }
            boolean notShipped = frame.parentNotShipped() || isNotShipped(component);
            boolean optional = !notShipped && (frame.parentOptional() || isOptional(component));
            JsonNode purl = component.get("purl");
            PackageUrls.MavenCoordinates coordinates =
                    purl == null || !purl.isString() ? null : PackageUrls.mavenCoordinates(purl.stringValue());
            if (coordinates != null) {
                String coordinateKey = coordinates.packageName() + ":" + coordinates.version();
                DependencyDto dependency = new DependencyDto(
                                coordinates.groupId(),
                                coordinates.artifactId(),
                                coordinates.version(),
                                coordinates.packageName(),
                                "CycloneDX SBOM",
                                0,
                                "NONE",
                                List.of(),
                                DependencyAssessmentDto.unknown())
                        .withLicense(sbomLicenses(component));
                (notShipped ? sbom.notShippedByKey() : sbom.shippedByKey())
                        .merge(coordinateKey, dependency, DependencyCatalog::mergeSbomLicense);
                sbom.recordRepositoryUrl(coordinateKey, coordinates.repositoryUrl());
                if (!notShipped) {
                    if (optional) {
                        if (!sbom.requiredKeys().contains(coordinateKey)) {
                            sbom.optionalKeys().add(coordinateKey);
                        }
                    } else {
                        sbom.requiredKeys().add(coordinateKey);
                        sbom.optionalKeys().remove(coordinateKey);
                    }
                }
            }
            // CycloneDX allows a component to nest the components it in turn assembles; bound depth iteratively.
            JsonNode nested = component.get("components");
            if (nested != null && nested.isArray() && !nested.isEmpty()) {
                if (frame.depth() < MAX_SBOM_COMPONENT_DEPTH) {
                    stack.push(new ComponentFrame(nested.iterator(), notShipped, optional, frame.depth() + 1));
                } else {
                    LOGGER.log(
                            System.Logger.Level.DEBUG,
                            "Skipping nested CycloneDX SBOM components beyond depth {0}",
                            MAX_SBOM_COMPONENT_DEPTH);
                }
            }
        }
    }

    private static DependencyDto mergeSbomLicense(DependencyDto first, DependencyDto next) {
        if (first.license().entries().isEmpty()) {
            return first.withLicense(new DependencyLicensesDto(
                    next.license().entries(),
                    first.license().incomplete() || next.license().incomplete()));
        }
        if (next.license().entries().isEmpty()) {
            return first.withLicense(new DependencyLicensesDto(
                    first.license().entries(),
                    first.license().incomplete() || next.license().incomplete()));
        }
        return first.withLicense(LocalLicenseEvidence.merge(first.license(), next.license()));
    }

    private static DependencyLicensesDto sbomLicenses(JsonNode component) {
        JsonNode licenses = component.get("licenses");
        if (licenses == null || licenses.isNull()) {
            return DependencyLicensesDto.unknown();
        }
        if (!licenses.isArray()) {
            return new DependencyLicensesDto(List.of(), true);
        }
        List<LocalLicenseEvidence.Candidate> candidates = new ArrayList<>();
        boolean incomplete = false;
        int examined = 0;
        for (JsonNode item : licenses) {
            if (examined++ >= LocalLicenseEvidence.MAX_ENTRIES) {
                incomplete = true;
                break;
            }
            JsonNode expression = item.isObject() ? item.get("expression") : null;
            JsonNode license = item.isObject() ? item.get("license") : null;
            if (expression != null) {
                if (expression.isString()) {
                    candidates.add(new LocalLicenseEvidence.Candidate(expression.stringValue(), null));
                } else {
                    incomplete = true;
                }
            }
            if (license != null) {
                if (license.isObject()) {
                    JsonNode id = license.get("id");
                    JsonNode name = license.get("name");
                    String explicitId = id != null && id.isString() ? id.stringValue() : null;
                    String nameValue = name != null && name.isString() ? name.stringValue() : null;
                    if ((id != null && (explicitId == null || explicitId.isBlank()))
                            || (name != null && (nameValue == null || nameValue.isBlank()))) {
                        incomplete = true;
                    }
                    String value = nameValue == null || nameValue.isBlank() ? explicitId : nameValue;
                    candidates.add(new LocalLicenseEvidence.Candidate(value, explicitId));
                } else {
                    incomplete = true;
                }
            }
            if (expression == null && license == null) {
                candidates.add(new LocalLicenseEvidence.Candidate(null, null));
            }
            incomplete |= expression != null && license != null;
            if (candidates.size() > LocalLicenseEvidence.MAX_ENTRIES) {
                incomplete = true;
                break;
            }
        }
        DependencyLicensesDto evidence = LocalLicenseEvidence.fromCandidates(candidates, LocalLicenseEvidence.SBOM);
        return new DependencyLicensesDto(evidence.entries(), incomplete || evidence.incomplete());
    }

    private static boolean isOptional(JsonNode component) {
        return equalsIgnoreCaseTrimmed(component.get("scope"), "optional");
    }

    /**
     * Whether the SBOM declares {@code component} absent from the running application: CycloneDX's own
     * {@code scope: "excluded"}, or the {@code cdx:maven:package:test=true} property of the CycloneDX property
     * taxonomy, which the CycloneDX Gradle plugin sets on test-classpath libraries it lists by default.
     */
    private static boolean isNotShipped(JsonNode component) {
        if (equalsIgnoreCaseTrimmed(component.get("scope"), "excluded")) {
            return true;
        }
        JsonNode properties = component.get("properties");
        if (properties == null || !properties.isArray()) {
            return false;
        }
        for (JsonNode property : properties) {
            if (property.isObject()
                    && equalsIgnoreCaseTrimmed(property.get("name"), TEST_PACKAGE_PROPERTY)
                    && equalsIgnoreCaseTrimmed(property.get("value"), "true")) {
                return true;
            }
        }
        return false;
    }

    private static boolean equalsIgnoreCaseTrimmed(JsonNode node, String expected) {
        return node != null && node.isString() && node.stringValue().trim().equalsIgnoreCase(expected);
    }

    /** SBOM components split by whether the SBOM declares them shipped; see {@link #sbomComponents(Set)}. */
    private record SbomComponents(
            Map<String, DependencyDto> shippedByKey,
            Map<String, DependencyDto> notShippedByKey,
            Set<String> requiredKeys,
            Set<String> optionalKeys,
            Set<String> applicationPackages,
            Map<String, String> repositoryUrls,
            Set<String> seenRepositoryCoordinates,
            Set<String> ambiguousRepositoryCoordinates) {

        Collection<DependencyDto> shipped() {
            return shippedByKey.values();
        }

        Collection<DependencyDto> notShipped() {
            return notShippedByKey.values();
        }

        int size() {
            return shippedByKey.size() + notShippedByKey.size();
        }

        void recordRepositoryUrl(String coordinateKey, String repositoryUrl) {
            if (ambiguousRepositoryCoordinates.contains(coordinateKey)) {
                return;
            }
            String normalized = PackageUrls.normalizeRepositoryUrl(repositoryUrl);
            if (seenRepositoryCoordinates.add(coordinateKey)) {
                if (normalized != null) {
                    repositoryUrls.put(coordinateKey, repositoryUrl);
                }
                return;
            }
            String existingNormalized = PackageUrls.normalizeRepositoryUrl(repositoryUrls.get(coordinateKey));
            if (!Objects.equals(existingNormalized, normalized)) {
                repositoryUrls.remove(coordinateKey);
                ambiguousRepositoryCoordinates.add(coordinateKey);
            }
        }
    }

    private static final class BoundedSbomInputStream extends FilterInputStream {

        private final int maxBytes;
        private long remaining;

        private BoundedSbomInputStream(InputStream in, int maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
            this.remaining = maxBytes;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                int next = super.read();
                if (next < 0) {
                    return -1;
                }
                throw exceeded();
            }
            int next = super.read();
            if (next >= 0) {
                remaining--;
            }
            return next;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) {
                return 0;
            }
            int allowed = (int) Math.min(length, Math.min(Integer.MAX_VALUE, remaining + 1));
            int count = super.read(buffer, offset, allowed);
            if (count <= 0) {
                return count;
            }
            if (count > remaining) {
                throw exceeded();
            }
            remaining -= count;
            return count;
        }

        private IOException exceeded() {
            return new IOException("CycloneDX SBOM exceeds maximum size of " + maxBytes + " bytes");
        }
    }

    // -----------------------------------------------------------------------------------------------
    // Maven descriptors and the java.class.path
    // -----------------------------------------------------------------------------------------------

    private Resource[] resources(String pattern) {
        try {
            return resolver.getResources(pattern);
        } catch (IOException | RuntimeException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not resolve {0} from the classpath; continuing without it: {1}",
                    pattern,
                    ex.getMessage());
            return new Resource[0];
        }
    }

    private DependencyDto dependency(Resource resource) {
        Properties properties = new Properties();
        try (InputStream input = resource.getInputStream()) {
            properties.load(input);
        } catch (IOException ex) {
            LOGGER.log(
                    System.Logger.Level.WARNING,
                    "Could not read Maven metadata from {0}; skipping it: {1}",
                    resource.getDescription(),
                    ex.getMessage());
            return null;
        }
        String groupId = BlankStrings.blankToNullTrimmed(properties.getProperty("groupId"));
        String artifactId = BlankStrings.blankToNullTrimmed(properties.getProperty("artifactId"));
        String version = BlankStrings.blankToNullTrimmed(properties.getProperty("version"));
        if (groupId == null || artifactId == null || version == null) {
            return null;
        }
        String packageName = groupId + ":" + artifactId;
        return new DependencyDto(
                groupId,
                artifactId,
                version,
                packageName,
                "Maven metadata",
                0,
                "NONE",
                List.of(),
                DependencyAssessmentDto.unknown());
    }

    private Set<Path> agentJars() {
        try {
            Set<Path> agents = agentJars.get();
            return agents == null ? Set.of() : agents;
        } catch (RuntimeException ex) {
            LOGGER.log(System.Logger.Level.DEBUG, "Could not list the BootUI agent jars: {0}", ex.getMessage());
            return Set.of();
        }
    }

    /** The BootUI agent jars among the JVM's {@code -javaagent} arguments, which include {@code JAVA_TOOL_OPTIONS}. */
    static Set<Path> jvmAgentJars() {
        try {
            return AgentJars.fromJvmArguments(
                    ManagementFactory.getRuntimeMXBean().getInputArguments());
        } catch (RuntimeException | LinkageError ex) {
            // No management API, as in some native images: the agent cannot be attached there either.
            return Set.of();
        }
    }

    private static boolean isAgentJar(Path entry, Set<Path> agents) {
        if (agents.isEmpty() || !agents.contains(entry)) {
            return false;
        }
        LOGGER.log(System.Logger.Level.DEBUG, "{0} is the {1}, not an application library", entry, AgentJars.LABEL);
        return true;
    }

    private static boolean isAgentJar(String entry, Set<Path> agents) {
        if (agents.isEmpty() || entry == null || entry.isBlank()) {
            return false;
        }
        try {
            return isAgentJar(Path.of(entry.trim()).toAbsolutePath().normalize(), agents);
        } catch (IllegalArgumentException | SecurityException ex) {
            return false;
        }
    }

    private List<DependencyDto> javaClassPathDependencies(Set<Path> agents) {
        String classPath = System.getProperty("java.class.path", "");
        if (classPath.isBlank()) {
            return List.of();
        }
        return List.of(classPath.split(Pattern.quote(File.pathSeparator))).stream()
                .filter(entry -> !isAgentJar(entry, agents))
                .map(this::dependencyFromClassPathEntry)
                .filter(dependency -> dependency != null)
                .toList();
    }

    private DependencyDto dependencyFromGradleCache(CensusArchive archive) {
        Path path = archive.file();
        if (path.getNameCount() < 7) {
            return null;
        }
        Path suffix = path.subpath(path.getNameCount() - 7, path.getNameCount());
        if (!"modules-2".equals(suffix.getName(0).toString())
                || !"files-2.1".equals(suffix.getName(1).toString())) {
            return null;
        }
        String group = suffix.getName(2).toString();
        String artifact = suffix.getName(3).toString();
        String version = suffix.getName(4).toString();
        if (!GRADLE_COORDINATE_SEGMENT.matcher(group).matches()
                || !GRADLE_COORDINATE_SEGMENT.matcher(artifact).matches()
                || !GRADLE_VERSION.matcher(version).matches()
                || version.contains("..")
                || !GRADLE_CACHE_HASH.matcher(suffix.getName(5).toString()).matches()
                || !(artifact + "-" + version + ".jar").equals(suffix.getName(6).toString())) {
            return null;
        }
        try {
            Path real = path.toRealPath();
            if (real.getNameCount() < 7
                    || !suffix.equals(real.subpath(real.getNameCount() - 7, real.getNameCount()))
                    || !Files.isRegularFile(real)
                    || hasAmbiguousEmbeddedIdentity(real)) {
                return null;
            }
            return new DependencyDto(
                    group,
                    artifact,
                    version,
                    group + ":" + artifact,
                    "Gradle module cache",
                    0,
                    "NONE",
                    List.of(),
                    DependencyAssessmentDto.unknown());
        } catch (IOException | SecurityException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not inspect Gradle cache archive {0}: {1}",
                    archive.name(),
                    ex.getClass().getSimpleName());
            return null;
        }
    }

    private DependencyDto dependencyFromLoaderRepository(CensusArchive archive) {
        try {
            Path path = archive.file();
            DependencyDto declared = dependencyFromClassPathEntry(path.toString());
            if (declared == null) {
                return null;
            }
            Path real = path.toRealPath();
            if (!Files.isRegularFile(real)) {
                return null;
            }
            DependencyDto resolved = dependencyFromClassPathEntry(real.toString());
            if (resolved == null || !key(declared).equals(key(resolved)) || hasAmbiguousEmbeddedIdentity(real)) {
                return null;
            }
            return resolved;
        } catch (IOException | SecurityException ex) {
            LOGGER.log(
                    System.Logger.Level.DEBUG,
                    "Could not inspect Maven repository archive {0}: {1}",
                    archive.name(),
                    ex.getClass().getSimpleName());
            return null;
        }
    }

    private static boolean hasAmbiguousEmbeddedIdentity(Path jarPath) throws IOException {
        try (JarFile jar = new JarFile(jarPath.toFile(), false)) {
            // Embedded descriptors may describe shaded contents; a cache/repository path must not add another identity.
            return jar.stream().anyMatch(entry -> {
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                return (name.startsWith("META-INF/maven/") && name.endsWith("/pom.properties"))
                        || lower.endsWith(".jar")
                        || lower.endsWith(".war")
                        || lower.endsWith(".zip");
            });
        }
    }

    private DependencyDto dependencyFromClassPathEntry(String entry) {
        if (entry == null || !entry.endsWith(".jar")) {
            return null;
        }
        Path jar = Path.of(entry).toAbsolutePath().normalize();
        Path versionPath = jar.getParent();
        Path artifactPath = versionPath == null ? null : versionPath.getParent();
        if (artifactPath == null || artifactPath.getParent() == null) {
            return null;
        }
        String artifactId = artifactPath.getFileName().toString();
        String version = versionPath.getFileName().toString();
        String fileName = jar.getFileName().toString();
        String expectedBaseName = artifactId + "-" + version;
        boolean mainArtifact = fileName.equals(expectedBaseName + ".jar");
        boolean classifiedArtifact =
                fileName.startsWith(expectedBaseName + "-") && fileName.length() > expectedBaseName.length() + 5;
        if ((!mainArtifact && !classifiedArtifact) || !fileName.endsWith(".jar")) {
            return null;
        }
        DependencyDto pomDependency = dependencyFromAdjacentPom(versionPath, artifactId, version);
        if (pomDependency != null) {
            return repositoryPathDisagreesWithGroup(artifactPath.getParent(), pomDependency.groupId())
                    ? null
                    : pomDependency;
        }
        String groupId = groupId(artifactPath.getParent());
        if (groupId == null) {
            return null;
        }
        String packageName = groupId + ":" + artifactId;
        return new DependencyDto(
                groupId,
                artifactId,
                version,
                packageName,
                "Java classpath",
                0,
                "NONE",
                List.of(),
                DependencyAssessmentDto.unknown());
    }

    private DependencyDto dependencyFromAdjacentPom(Path versionPath, String artifactId, String version) {
        Path pom = versionPath.resolve(artifactId + "-" + version + ".pom");
        if (!Files.isRegularFile(pom)) {
            return null;
        }
        try (InputStream input = Files.newInputStream(pom)) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            Element project = factory.newDocumentBuilder().parse(input).getDocumentElement();
            String pomArtifactId = childText(project, "artifactId");
            String pomGroupId = childText(project, "groupId");
            String pomVersion = childText(project, "version");
            Element parent = child(project, "parent");
            if (pomGroupId == null && parent != null) {
                pomGroupId = childText(parent, "groupId");
            }
            if (pomVersion == null && parent != null) {
                pomVersion = childText(parent, "version");
            }
            if (!artifactId.equals(pomArtifactId)
                    || !version.equals(pomVersion)
                    || pomGroupId == null
                    || pomGroupId.contains("${")) {
                return null;
            }
            String packageName = pomGroupId + ":" + artifactId;
            return new DependencyDto(
                    pomGroupId,
                    artifactId,
                    version,
                    packageName,
                    "Adjacent Maven POM",
                    0,
                    "NONE",
                    List.of(),
                    DependencyAssessmentDto.unknown());
        } catch (IOException | ParserConfigurationException | SAXException | IllegalArgumentException ex) {
            return null;
        }
    }

    private static String childText(Element parent, String name) {
        Element child = child(parent, name);
        return child == null ? null : BlankStrings.blankToNullTrimmed(child.getTextContent());
    }

    private static Element child(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node instanceof Element element
                    && (name.equals(element.getLocalName()) || name.equals(element.getNodeName()))) {
                return element;
            }
        }
        return null;
    }

    private static boolean repositoryPathDisagreesWithGroup(Path groupPath, String pomGroupId) {
        if (groupPath == null || pomGroupId == null || pomGroupId.isBlank()) {
            return false;
        }
        boolean hasRepositorySegment = false;
        for (int i = 0; i < groupPath.getNameCount(); i++) {
            if ("repository".equals(groupPath.getName(i).toString())) {
                hasRepositorySegment = true;
                break;
            }
        }
        if (!hasRepositorySegment) {
            return false;
        }
        String[] segments = pomGroupId.split("\\.");
        int groupStart = groupPath.getNameCount() - segments.length;
        if (groupStart <= 0
                || !"repository".equals(groupPath.getName(groupStart - 1).toString())) {
            return true;
        }
        for (int i = 0; i < segments.length; i++) {
            if (!segments[i].equals(groupPath.getName(groupStart + i).toString())) {
                return true;
            }
        }
        return false;
    }

    private String groupId(Path groupPath) {
        int repositoryIndex = -1;
        for (int i = groupPath.getNameCount() - 1; i >= 0; i--) {
            if ("repository".equals(groupPath.getName(i).toString())) {
                repositoryIndex = i;
                break;
            }
        }
        if (repositoryIndex < 0 || repositoryIndex + 1 >= groupPath.getNameCount()) {
            return null;
        }
        StringBuilder groupId = new StringBuilder();
        for (int i = repositoryIndex + 1; i < groupPath.getNameCount(); i++) {
            if (!groupId.isEmpty()) {
                groupId.append('.');
            }
            groupId.append(groupPath.getName(i));
        }
        return groupId.toString();
    }
}
