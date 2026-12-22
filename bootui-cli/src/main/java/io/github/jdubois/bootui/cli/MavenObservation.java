package io.github.jdubois.bootui.cli;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** One Maven fork. No raw console output, JVM options, paths or arbitrary CLI arguments go into history. */
final class MavenObservation {
    private static final Pattern CHECKOUT = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern RECORDING =
            Pattern.compile("[0-9]{13}-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\\.events");
    private static final long RETENTION_MS = Duration.ofDays(30).toMillis();
    private static final int MAX_CHECKOUT_ENTRIES = 1024;
    private static final int MAX_HISTORY_ENTRIES = 128;
    private static final Set<String> PHASES = Set.of(
            "clean",
            "validate",
            "initialize",
            "generate-sources",
            "generate-resources",
            "process-resources",
            "compile",
            "test-compile",
            "test",
            "package",
            "integration-test",
            "verify",
            "install",
            "deploy",
            "site",
            "spring-boot:run",
            "quarkus:dev");
    private final Path extension;
    private final Path events;
    private final long start = System.nanoTime();
    private final long headerBytes;
    private boolean finished;

    private MavenObservation(Path extension, Path events, long headerBytes) {
        this.extension = extension;
        this.events = events;
        this.headerBytes = headerBytes;
    }

    static MavenObservation begin(
            Path project, Path root, Path work, List<String> arguments, PrintWriter out, boolean windows)
            throws IOException {
        for (String key :
                List.of("MAVEN_OPTS", "MAVEN_ARGS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
            if (conflict(System.getenv(key))) throw new IOException("An existing Maven extension path is configured.");
        }
        checkConfiguration(project, work);
        if (arguments.stream().anyMatch(MavenObservation::conflict)) {
            throw new IOException("Do not override the observer or Maven extension path.");
        }
        Path extension = work.toRealPath().resolve("bootui-maven-spy.jar");
        try (var stream = MavenObservation.class.getResourceAsStream("/bootui-maven-spy.jar")) {
            if (stream == null) throw new IOException("Use the runnable BootUI CLI with the Maven observer.");
            Files.copy(stream, extension);
        }
        Path directory = MavenWorkspace.historyDirectory(root, System.getenv());
        String historyId = MavenWorkspace.historyId(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Refusing a symbolic link in the build history.");
        boolean posix = directory.getFileSystem().supportedFileAttributeViews().contains("posix");
        if (posix) {
            Files.createDirectories(
                    directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else Files.createDirectories(directory);
        directory = directory.toRealPath();
        // Reject only the optional observation before creating a recording or pruning history.
        RunCommand.Launch.checkWrapperArguments(windows, List.of(extension.toString(), directory.toString()));
        long startedAt = System.currentTimeMillis();
        Path events = directory.resolve(startedAt + "-" + UUID.randomUUID() + ".events");
        if (posix)
            Files.createFile(
                    events, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(events);
        var owner = ProcessHandle.current();
        String goals = String.join(
                ",", arguments.stream().filter(PHASES::contains).limit(30).toList());
        Files.writeString(
                events,
                "START\t" + startedAt + "\t" + owner.pid() + "\t"
                        + owner.info()
                                .startInstant()
                                .map(java.time.Instant::toEpochMilli)
                                .orElse(0L) + "\t" + goals + "\n",
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        prune(events, startedAt, out);
        out.println("Maven checkout: " + MavenWorkspace.checkoutId(root) + " · History: " + historyId + " ("
                + root.resolve("pom.xml") + ")");
        return new MavenObservation(extension, events, Files.size(events));
    }

    // The wrapper's .mvn is independent of the project selected for reports. A pinned child can inherit it.
    static void checkConfiguration(Path project, Path work) throws IOException {
        checkOptions(work.resolve(".mvn"));
        for (Path dir = project.toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path config = dir.resolve(".mvn");
            if (Files.notExists(config, LinkOption.NOFOLLOW_LINKS)) continue;
            checkOptions(config);
            break;
        }
    }

    private static void checkOptions(Path config) throws IOException {
        if (Files.isSymbolicLink(config)) throw new IOException("Cannot inspect linked Maven configuration.");
        for (String name : List.of(
                "maven.config", "jvm.config", "maven-user.properties", "maven-system.properties", "maven.properties")) {
            Path file = config.resolve(name);
            if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Cannot inspect non-regular Maven configuration.");
            }
            try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(1024 * 1024 + 1);
                if (bytes.length > 1024 * 1024 || conflict(new String(bytes, StandardCharsets.UTF_8))) {
                    throw new IOException("Cannot safely append an observer to the project's Maven configuration.");
                }
            }
        }
    }

    static void prune(Path recording, long now, PrintWriter out) {
        Path current = recording.getParent();
        long cutoff = now - RETENTION_MS;
        boolean complete = pruneCheckout(current, recording, cutoff);
        try (var entries = Files.list(current.getParent())) {
            var checkouts = entries.limit(MAX_CHECKOUT_ENTRIES + 1).toList();
            if (checkouts.size() > MAX_CHECKOUT_ENTRIES) complete = false;
            for (Path checkout : checkouts) {
                if (!checkout.equals(current)
                        && CHECKOUT.matcher(checkout.getFileName().toString()).matches()
                        && Files.isDirectory(checkout, LinkOption.NOFOLLOW_LINKS)) {
                    complete &= pruneCheckout(checkout, null, cutoff);
                }
            }
        } catch (IOException | UncheckedIOException failure) {
            complete = false;
        }
        if (!complete) out.println("BootUI: could not clean up some Maven build history. Recording will continue.");
    }

    private static boolean pruneCheckout(Path directory, Path recording, long cutoff) {
        boolean complete = true;
        try (var entries = Files.list(directory)) {
            var paths = entries.limit(MAX_HISTORY_ENTRIES + 1).toList();
            if (paths.size() > MAX_HISTORY_ENTRIES) complete = false;
            int previous = 0;
            for (Path file : paths.stream()
                    .filter(path -> !path.equals(recording)
                            && RECORDING.matcher(path.getFileName().toString()).matches())
                    .sorted(Comparator.reverseOrder())
                    .toList()) {
                try {
                    var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!attributes.isRegularFile()) continue;
                    previous++;
                    boolean overLimit = recording != null && previous > 9;
                    if ((overLimit || attributes.lastModifiedTime().toMillis() < cutoff) && inactive(file)) {
                        Files.deleteIfExists(file);
                    }
                } catch (NoSuchFileException removedByAnotherRecording) {
                    continue;
                } catch (IOException failure) {
                    complete = false;
                }
            }
        } catch (IOException | UncheckedIOException failure) {
            return false;
        }
        return complete;
    }

    private static boolean conflict(String value) {
        return value != null && (value.contains("maven.ext.class.path") || value.contains("bootui.observation.file"));
    }

    // A long-lived bootui run can outlast many short verification builds.
    static boolean inactive(Path events) throws IOException {
        try (var input = Files.newInputStream(events, LinkOption.NOFOLLOW_LINKS)) {
            String[] header = new String(input.readNBytes(128), StandardCharsets.UTF_8).split("\t", 5);
            if (header.length != 5 || !header[0].equals("START") || Long.parseLong(header[1]) <= 0) return false;
            long pid = Long.parseLong(header[2]);
            long start = Long.parseLong(header[3]);
            if (pid <= 0 || start < 0) return false;
            var owner = ProcessHandle.of(pid).filter(ProcessHandle::isAlive);
            // Missing process metadata is not evidence that a live PID has been reused.
            return owner.isEmpty()
                    || (start > 0
                            && owner.get()
                                    .info()
                                    .startInstant()
                                    .map(time -> time.toEpochMilli() != start)
                                    .orElse(false));
        } catch (NoSuchFileException | NumberFormatException changed) {
            return false;
        }
    }

    List<String> arguments(List<String> requested) {
        List<String> result = new ArrayList<>();
        result.add("-Dmaven.ext.class.path=" + extension);
        result.add("-Dbootui.observation.file=" + events);
        result.addAll(requested);
        return result;
    }

    synchronized void finish(String status, PrintWriter out) throws IOException {
        if (finished) return;
        finished = true;
        if (Files.size(events) <= headerBytes) {
            out.println("Maven did not report build events. Only the process outcome is available.");
        }
        Files.writeString(
                events,
                "END\t" + status + "\t" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) + "\n",
                StandardOpenOption.APPEND,
                LinkOption.NOFOLLOW_LINKS);
    }
}
