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
    public static final String ROOT = "BOOTUI_MAVEN_ROOT";

    private MavenWorkspace() {}

    record Selection(Path root, String notice) {}

    static Selection find(Path directory, Map<String, String> environment) {
        var selection = BuildTool.detect(directory, environment);
        if (selection.tool() != BuildTool.MAVEN) return null;
        return selection.pinned() ? new Selection(selection.directory(), null) : explicitRoot(selection.directory());
    }

    static Selection explicitRoot(Path directory) {
        Path root = directory.toAbsolutePath().normalize();
        if (!pom(root)) return null;
        var inputs = new MavenDoctorModel.Inputs();
        Path cursor = root;
        for (int i = 0; i < 12 && cursor.getParent() != null; i++) {
            if (Files.exists(cursor.resolve(".git"), LinkOption.NOFOLLOW_LINKS)
                    || Files.exists(cursor.resolve(".mvn"), LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(cursor)) break;
            cursor = cursor.getParent();
            if (Files.isSymbolicLink(cursor)) break;
            if (Files.notExists(cursor.resolve("pom.xml"), LinkOption.NOFOLLOW_LINKS)) continue;
            if (!pom(cursor)) break;
            try {
                if (!inputs.declares(cursor, root)) continue;
            } catch (IOException unreadable) {
                return new Selection(
                        root,
                        "BootUI could not verify an ancestor POM. Only the local project is selected. Check the parent XML and file size or set BOOTUI_MAVEN_ROOT.");
            }
            root = cursor;
        }
        return new Selection(root, null);
    }

    private static boolean pom(Path directory) {
        Path path = directory.resolve("pom.xml");
        return !Files.isSymbolicLink(directory)
                && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                && Files.isReadable(path);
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
        return base.resolve("builds").resolve(digest(root.toRealPath()));
    }

    static String checkoutId(Path root) throws IOException {
        return digest(root.toRealPath()).substring(0, 12);
    }

    static String historyId(Path directory) {
        return digest(directory).substring(0, 12);
    }

    private static String digest(Path path) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256").digest(path.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
