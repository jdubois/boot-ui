package io.github.jdubois.bootui.cli.observer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.maven.eventspy.AbstractEventSpy;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;
import org.eclipse.aether.RepositoryEvent;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.transfer.ArtifactNotFoundException;

/** Loaded in Maven's process only. The CLI owns the file, its header, and the final process result. */
public final class BootUiBuildSpy extends AbstractEventSpy {
    private static final String FILE = "bootui.observation.file";
    private static final String SKIP_CACHE = "maven.build.cache.skipCache";
    private static final int MAX_BYTES = 1024 * 1024 - 256;
    private static final int MAX_RECORDS = 20000 - 2; // Leave room for LIMIT and the CLI's END.
    private static final int MAX_PENDING = 4096;
    private static final int MAX_REPORT_BYTES = 4 * 1024 * 1024;
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_.:+-]{1,120}");
    private static final Pattern VERSION = Pattern.compile("[0-9][0-9.]{0,39}(?:[-+][A-Za-z0-9_.+-]{1,60})?");
    private static final Pattern CACHE_FILE =
            Pattern.compile("cache-report\\.[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}\\.xml");
    private static final Pattern TEST_FILE = Pattern.compile("TEST-.+\\.xml");

    private final Set<String> limits = new HashSet<>();
    private final Map<MavenProject, Long> modules = new IdentityHashMap<>();
    private final Map<MojoExecution, Long> goals = new IdentityHashMap<>();
    private final Map<MojoExecution, Snapshot> tests = new IdentityHashMap<>();
    private final Map<Transfer, Long> downloads = new HashMap<>();
    private final Set<String> cacheCandidates = new HashSet<>();
    private final Set<String> cacheRecorded = new HashSet<>();
    private Snapshot cache;
    private FileChannel output;
    private boolean initialized;
    private long origin;
    private int records;
    // Test reports arrive throughout the reactor; the single cache report arrives only at session end.
    private final ReportBudget testBudget = new ReportBudget(TEST_FILE, "TEST_REPORTS", 64 * 1024 * 1024);
    private final ReportBudget cacheBudget = new ReportBudget(CACHE_FILE, "CACHE_REPORT", MAX_REPORT_BYTES);

    @Override
    public synchronized void onEvent(Object event) {
        try {
            if (!initialized) {
                if (event instanceof MavenExecutionRequest request) {
                    open(request);
                } else if (event instanceof ExecutionEvent execution) {
                    open(execution.getSession().getRequest());
                }
            }
            if (output == null) {
                return;
            }
            long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - origin);
            if (event instanceof ExecutionEvent execution) {
                execution(execution, now);
            } else if (event instanceof RepositoryEvent repository) {
                download(repository, now);
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            if (output == null) {
                System.err.println("BootUI: cannot open the private Maven observation file.");
            } else {
                limit("OBSERVER_ERROR");
            }
        }
    }

    private void open(MavenExecutionRequest request) throws IOException {
        initialized = true;
        String value = request.getUserProperties().getProperty(FILE, System.getProperty(FILE));
        if (value == null) {
            return;
        }
        Path path = Path.of(value);
        if (!path.isAbsolute() || !Files.isRegularFile(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException();
        }
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")
                && !Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
                        .containsAll(Files.getPosixFilePermissions(path, NOFOLLOW_LINKS))) {
            throw new IOException();
        }
        if (path.getFileSystem().supportedFileAttributeViews().contains("unix")
                && !Integer.valueOf(1).equals(Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS))) {
            throw new IOException();
        }
        output = FileChannel.open(path, StandardOpenOption.APPEND, NOFOLLOW_LINKS);
        origin = System.nanoTime();
        emit(
                "ENV",
                version(MavenSession.class.getPackage().getImplementationVersion()),
                version(Runtime.version().toString()));
    }

    private void execution(ExecutionEvent event, long now) {
        MavenSession session = event.getSession();
        MavenProject project = event.getProject();
        switch (event.getType()) {
            case ProjectDiscoveryStarted, SessionStarted -> {
                // Maven 3 initializes the request's start time after dispatching the request itself.
                if (session.getStartTime() != null) {
                    long elapsed = Math.max(
                            0,
                            System.currentTimeMillis() - session.getStartTime().getTime());
                    origin = System.nanoTime() - TimeUnit.MILLISECONDS.toNanos(elapsed);
                }
                if (event.getType() == ExecutionEvent.Type.SessionStarted) {
                    var request = session.getRequest();
                    int workers = request.getDegreeOfConcurrency();
                    if (workers > 0) {
                        String builder = request.getBuilderId();
                        // Direct plugin goals can aggregate projects or include application uptime.
                        boolean lifecycle = !request.getGoals().isEmpty()
                                && request.getGoals().stream().noneMatch(goal -> goal.contains(":"));
                        String mode = "OTHER";
                        if (lifecycle && "multithreaded".equals(builder)) mode = "MULTI";
                        if (lifecycle && "singlethreaded".equals(builder)) mode = "SINGLE";
                        emit("REACTOR", workers, session.getProjects().size(), mode);
                    }
                }
            }
            case ProjectStarted, ProjectSucceeded, ProjectFailed, ProjectSkipped -> {
                String status = status(event);
                long start = timing(modules, project, status, now);
                emit("MODULE", id(project.getArtifactId()), start, now - start, status, upstream(session, project));
                if (event.getType() == ExecutionEvent.Type.ProjectSucceeded
                        || event.getType() == ExecutionEvent.Type.ProjectFailed) {
                    cacheStatus(session, project);
                }
            }
            case MojoStarted, MojoSucceeded, MojoFailed, MojoSkipped -> {
                MojoExecution mojo = event.getMojoExecution();
                String status = status(event);
                long start = timing(goals, mojo, status, now);
                emit(
                        "GOAL",
                        id(project.getArtifactId()),
                        id(mojo.getArtifactId()),
                        id(mojo.getGoal()),
                        start,
                        now - start,
                        status);
                testReports(project, mojo, status);
            }
            case SessionEnded -> {
                // CacheLifecycleParticipant writes its report in afterSessionEnd, before EventSpy.close().
                var root = session.getRequest().getMultiModuleProjectDirectory();
                if (root != null && !cacheCandidates.isEmpty()) {
                    cache = snapshot(root.toPath().resolve("target/maven-incremental"), cacheBudget);
                }
            }
            default -> {}
        }
    }

    private static String status(ExecutionEvent event) {
        return switch (event.getType()) {
            case MojoStarted, ProjectStarted -> "RUNNING";
            case MojoSucceeded, ProjectSucceeded -> "SUCCESS";
            case MojoFailed, ProjectFailed -> "FAILED";
            default -> "SKIPPED";
        };
    }

    private <T> long timing(Map<T, Long> pending, T key, String status, long now) {
        if ("RUNNING".equals(status)) {
            if (pending.size() < MAX_PENDING) {
                pending.put(key, now);
            } else {
                limit("EVENTS");
            }
            return now;
        }
        Long start = pending.remove(key);
        return start == null ? now : start;
    }

    private String upstream(MavenSession session, MavenProject project) {
        var graph = session.getProjectDependencyGraph();
        if (graph == null) {
            limit("UPSTREAM");
            return "";
        }
        var projects = graph.getUpstreamProjects(project, false);
        if (projects.size() > 128) {
            limit("UPSTREAM");
        }
        var names = new StringBuilder();
        for (var dependency : projects.subList(0, Math.min(128, projects.size()))) {
            if (!names.isEmpty()) {
                names.append(',');
            }
            names.append(id(dependency.getArtifactId()));
        }
        return names.toString();
    }

    private record Transfer(
            Object trace, Object repository, String coordinate, String version, String classifier, String extension) {}

    @SuppressWarnings("deprecation") // Resolver versions bundled with earlier Maven 3 releases lack getPath().
    private void download(RepositoryEvent event, long now) {
        if (event.getType() != RepositoryEvent.EventType.ARTIFACT_DOWNLOADING
                && event.getType() != RepositoryEvent.EventType.ARTIFACT_DOWNLOADED) {
            return;
        }
        var artifact = event.getArtifact();
        String coordinate = id(artifact.getGroupId()) + ":" + id(artifact.getArtifactId());
        var key = new Transfer(
                event.getTrace(),
                event.getRepository(),
                coordinate,
                artifact.getVersion(),
                artifact.getClassifier(),
                artifact.getExtension());
        if (event.getType() == RepositoryEvent.EventType.ARTIFACT_DOWNLOADING) {
            if (downloads.size() >= MAX_PENDING || downloads.putIfAbsent(key, now) != null) {
                limit("DOWNLOADS");
            }
            return;
        }
        Long start = downloads.remove(key);
        if (start == null) {
            limit("DOWNLOADS");
            return;
        }
        boolean success = event.getException() == null;
        long bytes = 0;
        if (success) {
            var file = event.getFile();
            if (file == null || !Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) {
                limit("DOWNLOADS");
            } else {
                bytes = file.length();
            }
        }
        String mirror = "UNKNOWN";
        if (event.getRepository() instanceof RemoteRepository remote) {
            mirror = remote.getMirroredRepositories().isEmpty() ? "NOT_REPORTED" : "MIRROR";
        }
        emit(
                "DOWNLOAD",
                id(coordinate),
                now - start,
                bytes,
                success ? "SUCCESS" : "FAILED",
                mirror,
                success ? "NONE" : failureReason(event.getException()));
    }

    private String failureReason(Throwable failure) {
        // Maven supplies different HTTP transports. Never parse or persist their messages or response bodies.
        for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause()) {
            if (failure instanceof ArtifactNotFoundException) {
                return "NOT_FOUND";
            }
            switch (failure.getClass().getName()) {
                case "org.apache.http.client.HttpResponseException",
                        "org.eclipse.aether.spi.connector.transport.http.HttpTransporterException",
                        "org.eclipse.aether.spi.connector.transport.http.RFC9457.HttpRFC9457Exception" -> {
                    try {
                        Object code = failure.getClass().getMethod("getStatusCode").invoke(failure);
                        return Integer.valueOf(429).equals(code) ? "HTTP_429" : "UNKNOWN";
                    } catch (ReflectiveOperationException | SecurityException unavailable) {
                        limit("DOWNLOADS");
                        return "UNKNOWN";
                    }
                }
                default -> {}
            }
        }
        return "UNKNOWN";
    }

    private void testReports(MavenProject project, MojoExecution mojo, String status) {
        if (!"org.apache.maven.plugins".equals(mojo.getGroupId())) {
            return;
        }
        if ("RUNNING".equals(status) && goals.containsKey(mojo)) {
            String directory;
            if ("maven-surefire-plugin".equals(mojo.getArtifactId()) && "test".equals(mojo.getGoal())) {
                directory = "surefire-reports";
            } else if ("maven-failsafe-plugin".equals(mojo.getArtifactId())
                    && "integration-test".equals(mojo.getGoal())) {
                directory = "failsafe-reports";
            } else {
                return;
            }
            Path build = Path.of(project.getBuild().getDirectory()).normalize();
            Path path = build.resolve(directory);
            var configuration = mojo.getConfiguration();
            var reports = configuration == null ? null : configuration.getChild("reportsDirectory");
            if (reports != null
                    && reports.getValue() != null
                    && !reports.getValue().isBlank()) {
                String value = reports.getValue().replace("${project.build.directory}", build.toString());
                if (value.contains("${") || project.getBasedir() == null) {
                    limit("TEST_REPORTS");
                    return;
                }
                path = project.getBasedir().toPath().resolve(value).normalize();
                if (!path.startsWith(build)) {
                    limit("TEST_REPORTS");
                    return;
                }
            }
            for (var active : tests.entrySet()) {
                if (active.getValue() != null && path.equals(active.getValue().directory())) {
                    // A shared directory makes attribution to concurrent executions ambiguous.
                    Snapshot ambiguous = new Snapshot(path, -1, Map.of());
                    active.setValue(ambiguous);
                    tests.put(mojo, ambiguous);
                    limit("TEST_REPORTS");
                    return;
                }
            }
            tests.put(mojo, snapshot(path, testBudget));
            return;
        }
        Snapshot before = tests.remove(mojo);
        if (before == null || before.started() < 0 || "SKIPPED".equals(status)) {
            return;
        }
        Snapshot after = snapshot(before.directory(), testBudget);
        if (after == null) {
            return;
        }
        for (var entry : after.files().entrySet()) {
            Path path = entry.getKey();
            Stamp stamp = entry.getValue();
            if (stamp.equals(before.files().get(path))
                    || stamp.modified().toMillis() < before.started()
                    || stamp.modified().toMillis() > after.started()) {
                continue;
            }
            try {
                var xml = reader(path, stamp, testBudget);
                try {
                    if (xml.nextTag() != XMLStreamConstants.START_ELEMENT || !"testsuite".equals(xml.getLocalName())) {
                        throw new XMLStreamException();
                    }
                    int run = count(xml, "tests");
                    int failed = count(xml, "failures");
                    int errors = count(xml, "errors");
                    int skipped = count(xml, "skipped");
                    if ((long) failed + errors + skipped > run) {
                        throw new XMLStreamException();
                    }
                    while (xml.hasNext()) {
                        xml.next();
                    }
                    emit("TESTS", run, failed, errors, skipped);
                } finally {
                    xml.close();
                }
            } catch (IOException | XMLStreamException | RuntimeException failure) {
                limit("TEST_REPORTS");
            }
        }
    }

    private static int count(XMLStreamReader xml, String name) throws XMLStreamException {
        String value = xml.getAttributeValue(null, name);
        if (value == null || !value.matches("[0-9]{1,8}")) {
            throw new XMLStreamException();
        }
        return Integer.parseInt(value);
    }

    private void cacheStatus(MavenSession session, MavenProject project) {
        if (Boolean.parseBoolean(session.getUserProperties().getProperty(SKIP_CACHE))
                || Boolean.parseBoolean(session.getSystemProperties().getProperty(SKIP_CACHE))
                || Boolean.parseBoolean(project.getProperties().getProperty(SKIP_CACHE))) {
            return;
        }
        String module = id(project.getArtifactId());
        Object status = project.getContextValue("maven.build.cache.status");
        if (status == null) {
            if (project.getGroupId() != null
                    && IDENTIFIER.matcher(project.getGroupId()).matches()
                    && module.equals(project.getArtifactId())) {
                cacheCandidates.add(project.getGroupId() + ":" + module);
            }
        } else if (status instanceof String value) {
            switch (value) {
                case "HIT" -> recordCache(module, "HIT", "RESTORED");
                case "PARTIAL_HIT" -> recordCache(module, "PARTIAL", "PARTIAL_HIT");
                case "MISS" -> recordCache(module, "MISS", "CHECKSUM_MISS");
                case "RESTORE_FAILED" -> recordCache(module, "MISS", "RESTORE_FAILED");
                default -> {}
            }
        }
    }

    private void recordCache(String module, String status, String reason) {
        if (cacheRecorded.add(module)) {
            emit("CACHE", module, status, reason);
        }
    }

    private void cacheReport() throws IOException, XMLStreamException {
        Snapshot after = snapshot(cache.directory(), cacheBudget);
        if (after == null) {
            return;
        }
        after.files().keySet().removeAll(cache.files().keySet());
        if (after.files().size() > 1) {
            limit("CACHE_AMBIGUOUS");
            return;
        }
        for (var entry : after.files().entrySet()) {
            if (entry.getValue().modified().toMillis() < cache.started()
                    || entry.getValue().modified().toMillis() > after.started()) {
                continue;
            }
            var xml = reader(entry.getKey(), entry.getValue(), cacheBudget);
            try {
                readCache(xml);
            } finally {
                xml.close();
            }
        }
    }

    private void readCache(XMLStreamReader xml) throws XMLStreamException {
        if (xml.nextTag() != XMLStreamConstants.START_ELEMENT
                || !"cacheReport".equals(xml.getLocalName())
                || xml.getNamespaceURI() == null
                || !xml.getNamespaceURI().startsWith("http://maven.apache.org/BUILD-CACHE-REPORT/")) {
            throw new XMLStreamException();
        }
        Map<String, String> outcomes = new HashMap<>();
        if (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
            require(xml, "projects");
            while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
                require(xml, "project");
                Map<String, String> fields = new HashMap<>();
                while (xml.nextTag() == XMLStreamConstants.START_ELEMENT) {
                    String key = xml.getLocalName();
                    if (fields.put(key, xml.getElementText()) != null || fields.size() > 16) {
                        throw new XMLStreamException();
                    }
                }
                String module = fields.get("artifactId");
                if (!cacheCandidates.contains(fields.get("groupId") + ":" + module)) {
                    continue;
                }
                String checksum = fields.get("checksumMatched");
                String lifecycle = fields.get("lifecycleMatched");
                String source = fields.get("source");
                if ("true".equals(checksum)
                        && "true".equals(lifecycle)
                        && ("LOCAL".equals(source) || "REMOTE".equals(source))) {
                    outcomes.put(module, source);
                } else if ("false".equals(checksum)
                        && "false".equals(lifecycle)
                        && ("BUILD".equals(source) || "null".equals(source))) {
                    outcomes.put(module, "CHECKSUM_MISS");
                } else {
                    // Checksum-only matches include both failed restorations and partial hits.
                    limit("CACHE_AMBIGUOUS");
                }
            }
            if (xml.nextTag() != XMLStreamConstants.END_ELEMENT) {
                throw new XMLStreamException();
            }
        }
        require(xml, "cacheReport");
        while (xml.hasNext()) {
            xml.next();
        }
        outcomes.forEach(
                (module, reason) -> recordCache(id(module), "CHECKSUM_MISS".equals(reason) ? "MISS" : "HIT", reason));
    }

    private static void require(XMLStreamReader xml, String name) throws XMLStreamException {
        if (!name.equals(xml.getLocalName())) {
            throw new XMLStreamException();
        }
    }

    private record Stamp(Object key, FileTime modified, long size) {
        static Stamp read(Path path) throws IOException {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()) {
                throw new IOException();
            }
            return new Stamp(attributes.fileKey(), attributes.lastModifiedTime(), attributes.size());
        }
    }

    private record Snapshot(Path directory, long started, Map<Path, Stamp> files) {}

    private static final class ReportBudget {
        private final Pattern pattern;
        private final String code;
        private int remainingEntries = 65_536;
        private int remainingBytes;

        private ReportBudget(Pattern pattern, String code, int bytes) {
            this.pattern = pattern;
            this.code = code;
            this.remainingBytes = bytes;
        }
    }

    private Snapshot snapshot(Path directory, ReportBudget budget) {
        var snapshot = new Snapshot(directory, System.currentTimeMillis(), new HashMap<>());
        try {
            if (Files.notExists(directory, NOFOLLOW_LINKS)) {
                return snapshot;
            }
            if (!directory.equals(directory.toRealPath())) {
                throw new IOException();
            }
            try (var paths = Files.newDirectoryStream(directory)) {
                for (Path path : paths) {
                    if (--budget.remainingEntries < 0 || snapshot.files().size() >= MAX_PENDING) {
                        throw new IOException();
                    }
                    if (budget.pattern.matcher(path.getFileName().toString()).matches()) {
                        snapshot.files().put(path, Stamp.read(path));
                    }
                }
            }
            return snapshot;
        } catch (IOException | RuntimeException failure) {
            limit(budget.code);
            return null;
        }
    }

    private XMLStreamReader reader(Path path, Stamp stamp, ReportBudget budget) throws IOException, XMLStreamException {
        if (stamp.size() > Math.min(budget.remainingBytes, MAX_REPORT_BYTES)) {
            throw new IOException();
        }
        budget.remainingBytes -= (int) stamp.size();
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes((int) stamp.size() + 1);
            if (data.length != stamp.size() || !stamp.equals(Stamp.read(path))) {
                throw new IOException();
            }
            var factory = XMLInputFactory.newDefaultFactory();
            factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
            factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
            factory.setProperty("jdk.xml.maxElementDepth", 64);
            return factory.createXMLStreamReader(new ByteArrayInputStream(data));
        }
    }

    private static String id(String value) {
        return value != null && IDENTIFIER.matcher(value).matches() ? value : "unknown";
    }

    private static String version(String value) {
        return value != null && VERSION.matcher(value).matches() ? value : "0";
    }

    private void limit(String code) {
        if (limits.add(code)) {
            System.err.println("BootUI: incomplete Maven observation (" + code + ").");
            emit("LIMIT", code);
        }
    }

    private void emit(String type, Object... fields) {
        if (output == null) {
            return;
        }
        StringBuilder line = new StringBuilder(type);
        for (Object field : fields) {
            line.append('\t').append(field);
        }
        ByteBuffer data = StandardCharsets.UTF_8.encode(line.append('\n').toString());
        try {
            long available = MAX_BYTES - output.size();
            boolean full = ++records > MAX_RECORDS || data.remaining() + 32 > available;
            if (full) {
                data = StandardCharsets.UTF_8.encode(records > MAX_RECORDS ? "LIMIT\tEVENTS\n" : "LIMIT\tFILE_SIZE\n");
                System.err.println("BootUI: Maven observation reached the event or file size limit.");
            }
            while (data.hasRemaining() && data.remaining() <= available) {
                if (output.write(data) == 0) {
                    throw new IOException();
                }
            }
            if (full) {
                stop();
            }
        } catch (IOException failure) {
            System.err.println("BootUI: cannot append to the Maven observation file.");
            stop();
        }
    }

    @Override
    public synchronized void close() {
        try {
            if (output != null && !downloads.isEmpty()) {
                limit("DOWNLOADS");
            }
            if (output != null && (!modules.isEmpty() || !goals.isEmpty())) {
                limit("EVENTS");
            }
            if (output != null && cache != null) {
                cacheReport();
            }
        } catch (IOException | XMLStreamException | RuntimeException | LinkageError failure) {
            limit("CACHE_REPORT");
        } finally {
            stop();
        }
    }

    private void stop() {
        if (output != null) {
            try {
                output.close();
            } catch (IOException failure) {
                System.err.println("BootUI: cannot close the Maven observation file.");
            }
            output = null;
        }
    }
}
