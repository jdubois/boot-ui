package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

final class GradleDoctorScanner {
    private final GradleWorkspace.Inputs inputs = new GradleWorkspace.Inputs();
    private final GradleDoctorModel model = new GradleDoctorModel();
    private final Path root;
    private int entries = 4096;

    private GradleDoctorScanner(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    static BuildDoctor scan(Path root) throws IOException {
        return scan(root, null);
    }

    static BuildDoctor scan(Path root, String notice) throws IOException {
        if (root == null || BuildTool.GRADLE.file(root) == null)
            throw new IOException("Select a local Gradle project.");
        var scanner = new GradleDoctorScanner(root);
        if (notice != null) {
            scanner.model.limit(notice);
            scanner.model.opaque = true;
            scanner.model.unverifiedRoot = true;
        }
        return scanner.scan();
    }

    private BuildDoctor scan() throws IOException {
        model.wrapper = regular("gradlew") | regular("gradlew.bat");
        model.wrapperJar = regular("gradle/wrapper/gradle-wrapper.jar");
        for (String name : List.of(
                "gradle/wrapper/gradle-wrapper.properties",
                "gradle/libs.versions.toml",
                "gradle/verification-metadata.xml",
                "init.gradle",
                "init.gradle.kts")) read(root.resolve(name));
        project(root);
        Set<Path> projects = new HashSet<>();
        var missing = new LinkedHashMap<String, Set<Integer>>();
        projects.add(root);
        for (String name : GradleWorkspace.SETTINGS) {
            String text = read(root.resolve(name));
            if (text == null) continue;
            var layout = GradleDoctorScript.layout(text, name);
            model.buildLogic |= layout.buildLogic();
            if (layout.computed() || layout.remapped()) {
                model.computedIncludes = true;
                model.opaque = true;
                model.limit(
                        "Computed includes, includeFlat, remapped project layouts and external builds are not evaluated.");
            }
            if (layout.remapped()) continue;
            for (var include : layout.projects().entrySet()) {
                Path module = GradleWorkspace.module(root, include.getKey());
                if (module == null) {
                    model.opaque = true;
                    model.computedIncludes = true;
                    model.limit("Unsafe or external project locations were not evaluated.");
                    continue;
                }
                if (!projects.add(module)) continue;
                if (projects.size() > GradleWorkspace.MAX_PROJECTS) throw new IOException("Too many Gradle projects.");
                if (Files.notExists(module, LinkOption.NOFOLLOW_LINKS)) {
                    model.computedIncludes = true;
                    missing.computeIfAbsent(name, ignored -> new java.util.LinkedHashSet<>())
                            .add(include.getValue());
                    model.limit("A declared project directory is missing.");
                    continue;
                }
                project(module);
            }
        }
        model.hasBuildSrc = directory("buildSrc");
        if (model.hasBuildSrc) walk(root.resolve("buildSrc"), 0, false);
        if (model.buildLogic) {
            if (directory("build-logic")) walk(root.resolve("build-logic"), 0, false);
            else {
                model.opaque = true;
                model.limit("Included build-logic is not available.");
            }
        }
        if (directory(".github/workflows")) walk(root.resolve(".github/workflows"), 0, true);
        GradleDoctorData.read(model);
        if (model.major != 0) {
            var rule = model.major >= 9 ? GradleDoctorRules.MODEL_101 : GradleDoctorRules.MODEL_103;
            missing.forEach((name, lines) -> lines.forEach(line -> model.check(rule, true, name, line, "include")));
        }
        GradleDoctorScript.scan(model);
        GradleDoctorData.finish(model);
        if (model.computedIncludes) model.incompleteProjects();
        return model.report();
    }

    private void project(Path path) throws IOException {
        model.projects++;
        for (String script : GradleWorkspace.SCRIPTS) {
            Path file = path.resolve(script);
            if (read(file) != null)
                model.projectScripts.add(root.relativize(file).toString().replace('\\', '/'));
        }
        read(path.resolve("gradle.properties"));
        read(path.resolve("gradle.lockfile"));
    }

    private boolean regular(String name) throws IOException {
        Path path = root.resolve(name);
        check(path);
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }

    private boolean directory(String name) throws IOException {
        Path path = root.resolve(name);
        check(path);
        return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
    }

    private void check(Path path) throws IOException {
        for (Path cursor = path; !cursor.equals(root); cursor = cursor.getParent()) {
            if (Files.isSymbolicLink(cursor)) throw new IOException("Linked Gradle input.");
        }
    }

    private String read(Path path) throws IOException {
        check(path);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        String name = root.relativize(path).toString().replace('\\', '/');
        if (!model.files.containsKey(name)) model.files.put(name, inputs.read(path));
        return model.files.get(name);
    }

    private void walk(Path path, int depth, boolean workflows) throws IOException {
        if (depth > 32) throw new IOException("Gradle input nesting limit exceeded.");
        try (var children = Files.newDirectoryStream(path)) {
            for (Path child : children) {
                if (--entries < 0) throw new IOException("Too many Gradle inputs.");
                String name = child.getFileName().toString();
                if (name.equals(".git")
                        || name.equals(".gradle")
                        || depth == 0 && (name.equals("build") || name.equals("out"))) continue;
                check(child);
                if (Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    if (!workflows) walk(child, depth + 1, false);
                } else if (workflows
                        ? name.endsWith(".yml") || name.endsWith(".yaml")
                        : name.endsWith(".gradle")
                                || name.endsWith(".kt")
                                || name.endsWith(".kts")
                                || name.endsWith(".groovy")) {
                    read(child);
                }
            }
        } catch (DirectoryIteratorException failure) {
            throw failure.getCause();
        }
    }
}
