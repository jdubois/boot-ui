package io.github.jdubois.bootui.engine.build;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/** Shared by the offline CLI and the running application. Never guess a project from a user home or repository cache. */
public final class MavenWorkspace {
    private MavenWorkspace() {}

    public static Path find(Path directory) {
        if (Files.exists(directory.resolve("build.gradle")) || Files.exists(directory.resolve("build.gradle.kts"))) {
            return null;
        }
        return explicitRoot(directory);
    }

    static Path explicitRoot(Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        if (!pom(root)) return null;
        for (int i = 0;
                i < 12
                        && !Files.exists(root.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                        && !Files.isDirectory(root.resolve(".mvn"), LinkOption.NOFOLLOW_LINKS)
                        && root.getParent() != null
                        && pom(root.getParent());
                i++) {
            root = root.getParent();
        }
        return root;
    }

    private static boolean pom(Path directory) {
        return Files.isRegularFile(directory.resolve("pom.xml"), LinkOption.NOFOLLOW_LINKS);
    }

    static boolean sameProcess(long pid, long start) {
        return pid > 0
                && ProcessHandle.of(pid)
                        .filter(ProcessHandle::isAlive)
                        .flatMap(handle -> handle.info().startInstant())
                        .map(time -> time.toEpochMilli() == start)
                        .orElse(false);
    }

    public static Path historyDirectory(Path root, Map<String, String> environment) throws IOException {
        String configured = environment.get("BOOTUI_HOME");
        Path home = configured == null || configured.isBlank()
                ? Path.of(System.getProperty("user.home"), ".bootui")
                : Path.of(configured);
        Path base = home.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(base) || Files.isSymbolicLink(base.resolve("builds"))) {
            throw new IOException("The BootUI build history directory cannot be a symbolic link.");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(root.toRealPath().toString().getBytes(StandardCharsets.UTF_8));
            return base.resolve("builds").resolve(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
