package io.github.jdubois.bootui.engine.archunit;

import com.tngtech.archunit.ArchConfiguration;
import com.tngtech.archunit.base.ArchUnitException;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.Location;
import com.tngtech.archunit.core.importer.Locations;
import java.io.File;
import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Shared entry point the engine advisor scanners (Architecture, REST API, GraalVM, CRaC) use to import the
 * host application's classes for ArchUnit analysis, bounded by the caller to the application's own base
 * packages.
 *
 * <p>While the import runs, ArchUnit's {@link ArchConfiguration} is pointed at
 * {@link OpenableLocationClassResolver} so classpath resolution never trips over a resource URL it cannot
 * open (see that class for the {@code quarkus:} motivation). Configuring an explicit {@code classResolver}
 * overrides {@code resolveMissingDependenciesFromClassPath} (ArchUnit only consults that flag when no
 * resolver is set), so the flag is intentionally left untouched and resolution stays fully enabled.
 *
 * <p>The configuration is applied through {@link ArchConfiguration#withThreadLocalScope(Function)}, which
 * runs the import against a thread-local copy of the global configuration and discards it afterwards (even
 * if the import throws). That keeps the change invisible to anything else sharing the JVM — notably the
 * engine's own build-time ArchUnit boundary tests, which must always observe the default resolver — without
 * mutating global state, and lets concurrent scans run independently.
 *
 * <p>Application class-file headers are checked through the importer's own per-class locations, without a
 * second classpath traversal. Unsupported, invalid, truncated or unreadable headers reject the import even
 * if ArchUnit returns a non-empty partial result. This checks headers, not semantic import completeness or
 * the completeness of classpath discovery; dependency resolution keeps its existing best-effort behavior.
 */
public final class ArchUnitClassImports {

    private ArchUnitClassImports() {}

    /** Adds only BootUI's value-free header diagnostic, never an arbitrary importer exception message. */
    public static String failureMessage(String summary, Throwable error) {
        return error instanceof IncompleteClassImportException ? summary + " " + error.getMessage() : summary;
    }

    /**
     * Imports the supplied base packages with the {@link OpenableLocationClassResolver} active for the
     * duration of the import. Throws when an encountered application class-file header cannot be read or
     * supported, rather than returning a success-shaped partial result.
     */
    public static JavaClasses importPackages(List<String> basePackages) {
        return importPackages(basePackages, packages -> {
            ClassFileImportCheck check = new ClassFileImportCheck();
            JavaClasses classes =
                    new ClassFileImporter().withImportOption(check).importLocations(packageLocations(packages));
            check.verify();
            return classes;
        });
    }

    static Set<Location> packageLocations(Collection<String> basePackages) {
        if (!hasUnsupportedContextClassLoaderUrl()) {
            try {
                Set<Location> locations = new LinkedHashSet<>();
                for (String name : basePackages) {
                    locations.addAll(Locations.ofPackage(name));
                }
                return locations;
            } catch (NullPointerException | ArchUnitException.LocationException ignored) {
                // Fall back to safe resource and archive enumeration below (for example Tomcat war: URLs).
            }
        }
        return resolvePackageLocationsSafely(basePackages);
    }

    private static boolean hasUnsupportedContextClassLoaderUrl() {
        for (URLClassLoader loader : contextUrlClassLoaders()) {
            for (URL url : loader.getURLs()) {
                if (!isArchUnitSupportedUrl(url)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isArchUnitSupportedUrl(URL url) {
        if (url == null) {
            return false;
        }
        URI uri;
        try {
            uri = url.toURI();
        } catch (URISyntaxException ex) {
            return false;
        }
        String scheme = uri.getScheme();
        if ("jar".equals(scheme)) {
            return uri.toString().contains("!/");
        }
        if ("file".equals(scheme) || "jrt".equals(scheme)) {
            return uri.getPath() != null;
        }
        return false;
    }

    private static Set<URLClassLoader> contextUrlClassLoaders() {
        Set<URLClassLoader> loaders = new LinkedHashSet<>();
        collectUrlClassLoaders(Thread.currentThread().getContextClassLoader(), loaders);
        collectUrlClassLoaders(ArchUnitClassImports.class.getClassLoader(), loaders);
        return loaders;
    }

    private static void collectUrlClassLoaders(ClassLoader loader, Set<URLClassLoader> result) {
        for (ClassLoader current = loader; current != null; current = current.getParent()) {
            if (current instanceof URLClassLoader urlClassLoader) {
                result.add(urlClassLoader);
            }
        }
    }

    private static Set<Location> resolvePackageLocationsSafely(Collection<String> basePackages) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) {
            loader = ArchUnitClassImports.class.getClassLoader();
        }
        Set<URI> standardRoots = new LinkedHashSet<>();
        List<URI> warRoots = new ArrayList<>();
        for (URLClassLoader urlLoader : contextUrlClassLoaders()) {
            for (URL url : urlLoader.getURLs()) {
                URI standard = toSupportedUri(url, false);
                if (standard != null) {
                    standardRoots.add(standard);
                } else {
                    URI warTranslated = toSupportedUri(url, true);
                    if (warTranslated != null) {
                        warRoots.add(warTranslated);
                    }
                }
            }
        }
        String classPath = System.getProperty("java.class.path", "");
        for (String entry : classPath.split(File.pathSeparator)) {
            if (!entry.isBlank()) {
                try {
                    Path path = Path.of(entry);
                    URI uri = path.toUri();
                    standardRoots.add(
                            entry.endsWith(".jar") && Files.isRegularFile(path)
                                    ? URI.create("jar:" + uri + "!/")
                                    : uri);
                } catch (RuntimeException ignored) {
                    // Ignore malformed classpath entries and rely on the remaining locations.
                }
            }
        }

        Set<Location> locations = new LinkedHashSet<>();
        for (String basePackage : basePackages) {
            String resourceName = basePackage.replace('.', '/').replaceAll("^/+|/+$", "");
            if (resourceName.isEmpty()) {
                continue;
            }
            Set<Location> perPackage = new LinkedHashSet<>();
            if (loader != null) {
                try {
                    for (URL url : Collections.list(loader.getResources(resourceName))) {
                        URI supported = toSupportedUri(url, true);
                        addLocationIfSupported(perPackage, supported);
                    }
                } catch (IOException ex) {
                    throw new ArchUnitException.LocationException(ex);
                }
            }
            for (URI root : standardRoots) {
                addMatchingRootLocation(perPackage, root, resourceName);
            }
            if (perPackage.isEmpty()) {
                for (URI warRoot : warRoots) {
                    addMatchingRootLocation(perPackage, warRoot, resourceName);
                }
            }
            locations.addAll(perPackage);
        }
        return locations;
    }

    private static URI toSupportedUri(URL url, boolean translateWarFile) {
        if (url == null) {
            return null;
        }
        URI uri;
        try {
            uri = url.toURI();
        } catch (URISyntaxException ex) {
            return null;
        }
        String scheme = uri.getScheme();
        if ("jar".equals(scheme)) {
            return uri.toString().contains("!/") ? uri : null;
        }
        if ("file".equals(scheme) || "jrt".equals(scheme)) {
            if (uri.getPath() == null) {
                return null;
            }
            if ("file".equals(scheme) && uri.getPath().endsWith(".jar")) {
                return URI.create("jar:" + uri + "!/");
            }
            return uri;
        }
        if (translateWarFile && "war".equals(scheme)) {
            String ssp = uri.getRawSchemeSpecificPart();
            if (ssp != null && ssp.startsWith("file:")) {
                int separator = ssp.indexOf("*/");
                if (separator > 0) {
                    String warFile = ssp.substring(0, separator);
                    String entry = ssp.substring(separator + 2);
                    if (!entry.endsWith(".jar")) {
                        return URI.create("jar:" + warFile + "!/" + entry);
                    }
                }
            }
        }
        return null;
    }

    private static void addMatchingRootLocation(Set<Location> target, URI root, String resourceName) {
        if ("file".equals(root.getScheme())) {
            try {
                Path dir = Path.of(root);
                Path candidate = dir.resolve(resourceName);
                if (Files.isDirectory(candidate)) {
                    target.add(Location.of(candidate));
                }
            } catch (RuntimeException ignored) {
                // Unresolvable file root.
            }
            return;
        }
        if (!"jar".equals(root.getScheme())) {
            return;
        }
        String text = root.toString();
        int bang = text.lastIndexOf("!/");
        if (bang < 0) {
            return;
        }
        String jarBase = text.substring(0, bang + 2);
        String prefix = text.substring(bang + 2);
        String normalizedPrefix = prefix.isEmpty() || prefix.endsWith("/") ? prefix : prefix + "/";
        String entryDir = normalizedPrefix + resourceName;
        String entryPrefix = entryDir + "/";
        try {
            var connection = (JarURLConnection) URI.create(jarBase).toURL().openConnection();
            connection.setUseCaches(false);
            try (JarFile jar = connection.getJarFile()) {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (name.equals(entryDir) || name.startsWith(entryPrefix)) {
                        addLocationIfSupported(target, URI.create(jarBase + entryDir));
                        break;
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Unreadable archive root.
        }
    }

    private static void addLocationIfSupported(Set<Location> target, URI uri) {
        if (uri == null) {
            return;
        }
        try {
            target.add(Location.of(uri));
        } catch (ArchUnitException.LocationException ignored) {
            // Skip locations ArchUnit cannot open.
        }
    }

    // Visible for testing: the seam lets a test observe the ArchConfiguration that is active during the
    // import (and run the real importer) without reaching into ArchUnit's global state itself.
    static JavaClasses importPackages(List<String> basePackages, Function<List<String>, JavaClasses> importer) {
        return withScopedConfiguration(() -> importer.apply(basePackages));
    }

    static <T> T withScopedConfiguration(Supplier<T> importer) {
        return ArchConfiguration.withThreadLocalScope(config -> {
            config.setClassResolver(OpenableLocationClassResolver.class);
            // Clear any inherited arguments: OpenableLocationClassResolver only has a no-arg constructor,
            // and ArchUnit would otherwise look for a List<String> constructor when arguments are present.
            config.setClassResolverArguments();
            return importer.get();
        });
    }
}
