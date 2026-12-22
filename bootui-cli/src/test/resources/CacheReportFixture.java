import io.github.jdubois.bootui.cli.observer.BootUiBuildSpy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import org.apache.maven.execution.DefaultMavenExecutionRequest;
import org.apache.maven.execution.DefaultMavenExecutionResult;
import org.apache.maven.execution.ExecutionEvent;
import org.apache.maven.execution.MavenSession;
import org.apache.maven.model.Build;
import org.apache.maven.model.Plugin;
import org.apache.maven.plugin.MojoExecution;
import org.apache.maven.project.MavenProject;

// Run with Maven's own APIs, not the dependency-free CLI classpath.
class CacheReportFixture {
    private record Event(Type getType, MavenSession getSession, MavenProject getProject, MojoExecution getMojoExecution)
            implements ExecutionEvent {
        public Exception getException() {
            return null;
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of("").toRealPath();
        Path events = Files.createFile(root.resolve("build.events"));
        if (events.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(events, PosixFilePermissions.fromString("rw-------"));
        }
        var request = new DefaultMavenExecutionRequest();
        request.setMultiModuleProjectDirectory(root.toFile());
        request.getUserProperties().setProperty("bootui.observation.file", events.toString());
        var session = new MavenSession(null, null, request, new DefaultMavenExecutionResult());
        var project = new MavenProject();
        project.setGroupId("example");
        project.setArtifactId("app");
        var build = new Build();
        build.setDirectory(root.resolve("target").toString());
        project.setBuild(build);
        var plugin = new Plugin();
        plugin.setArtifactId("maven-surefire-plugin");
        var test = new MojoExecution(plugin, "test", "unit");

        var spy = new BootUiBuildSpy();
        spy.onEvent(request);
        spy.onEvent(new Event(ExecutionEvent.Type.ProjectStarted, session, project, null));
        spy.onEvent(new Event(ExecutionEvent.Type.MojoStarted, session, project, test));
        Path reports = Files.createDirectories(root.resolve("target/surefire-reports"));
        String suite = "<testsuite tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\"/>";
        String full = suite + " ".repeat(4 * 1024 * 1024 - suite.length());
        for (int i = 0; i < 17; i++) {
            writeReport(reports.resolve("TEST-" + i + ".xml"), full);
        }
        spy.onEvent(new Event(ExecutionEvent.Type.MojoSucceeded, session, project, test));
        spy.onEvent(new Event(ExecutionEvent.Type.ProjectSucceeded, session, project, null));
        spy.onEvent(new Event(ExecutionEvent.Type.SessionEnded, session, null, null));
        Path cache = Files.createDirectories(root.resolve("target/maven-incremental"));
        writeReport(cache.resolve("cache-report.00000000-0000-0000-0000-000000000001.xml"), """
                <cacheReport xmlns="http://maven.apache.org/BUILD-CACHE-REPORT/1.4.0">
                  <projects><project><groupId>example</groupId><artifactId>app</artifactId>
                    <checksumMatched>true</checksumMatched><lifecycleMatched>true</lifecycleMatched>
                    <source>LOCAL</source></project></projects>
                </cacheReport>
                """);
        spy.close();
    }

    private static void writeReport(Path path, String content) throws Exception {
        Files.writeString(path, content);
        // Filesystem timestamps can lag the wall clock used for the observer's freshness check.
        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
    }
}
