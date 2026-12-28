package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

final class GradleWorkspace {
    static final int MAX_PROJECTS = 128;
    static final List<String> SETTINGS = List.of("settings.gradle", "settings.gradle.kts");
    static final List<String> SCRIPTS = List.of("build.gradle", "build.gradle.kts");

    private GradleWorkspace() {}

    static MavenWorkspace.Selection find(Path directory) throws IOException {
        Path start = directory.toAbsolutePath().normalize();
        if (BuildTool.GRADLE.file(start) == null) throw new IOException("Select a local Gradle project.");
        var inputs = new Inputs();
        Path cursor = start;
        for (int depth = 0; depth <= 12 && cursor != null; depth++, cursor = cursor.getParent()) {
            if (Files.isSymbolicLink(cursor)) break;
            for (String name : SETTINGS) {
                Path file = cursor.resolve(name);
                if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
                if (cursor.equals(start)) return new MavenWorkspace.Selection(start, null);
                try {
                    var layout = GradleDoctorScript.layout(inputs.read(file), name);
                    if (layout.remapped())
                        return new MavenWorkspace.Selection(
                                start,
                                "The Gradle project layout is remapped. Only the local project is selected. Check BOOTUI_GRADLE_ROOT.");
                    for (String project : layout.projects().keySet()) {
                        if (start.equals(module(cursor, project))) return new MavenWorkspace.Selection(cursor, null);
                    }
                    if (layout.computed())
                        return new MavenWorkspace.Selection(
                                start,
                                "Cannot verify computed Gradle includes. Only the local project is selected. Check BOOTUI_GRADLE_ROOT.");
                } catch (IOException unsafe) {
                    return new MavenWorkspace.Selection(
                            start,
                            "Cannot verify ancestor settings. Only the local project is selected. Check BOOTUI_GRADLE_ROOT.");
                }
                break;
            }
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) break;
        }
        return new MavenWorkspace.Selection(start, null);
    }

    static Path module(Path root, String project) {
        String name = project.startsWith(":") ? project.substring(1) : project;
        if (name.isBlank() || name.length() > 180) return null;
        Path path = root;
        for (String part : name.split(":", -1)) {
            if (!part.matches("[a-zA-Z0-9_.-]+") || part.equals(".") || part.equals("..")) return null;
            path = path.resolve(part);
            if (Files.isSymbolicLink(path)) return null;
        }
        return path;
    }

    static final class Inputs {
        private static final int MAX_FILE = 1024 * 1024;
        private int remaining = 8 * MAX_FILE;

        String read(Path path) throws IOException {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unsafe Gradle input.");
            int limit = Math.min(remaining, MAX_FILE);
            try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = stream.readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException("Gradle inputs exceed the scan budget.");
                remaining -= bytes.length;
                var charset = path.getFileName().toString().endsWith(".properties")
                        ? java.nio.charset.StandardCharsets.ISO_8859_1
                        : java.nio.charset.StandardCharsets.UTF_8;
                String text = charset.newDecoder()
                        .decode(java.nio.ByteBuffer.wrap(bytes))
                        .toString();
                if (text.indexOf('\0') >= 0) throw new IOException("Invalid Gradle text input.");
                return text;
            }
        }
    }
}
