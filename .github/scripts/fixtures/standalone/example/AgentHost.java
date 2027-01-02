package example;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.logging.LogManager;

/** This host compiles and runs without a single BootUI jar on its classpath. */
public class AgentHost {
    public static class HostLogManager extends LogManager {}

    public static void main(String[] args) throws Exception {
        System.setProperty("user.timezone", "GMT+03:00");
        System.setProperty("java.util.logging.manager", HostLogManager.class.getName());
        if (!TimeZone.getDefault().getID().equals("GMT+03:00")
                || !(LogManager.getLogManager() instanceof HostLogManager)) {
            throw new IllegalStateException("Premain initialized the host time zone or logging manager");
        }
        var loader = AgentHost.class.getClassLoader();
        if (Thread.currentThread().getContextClassLoader() != loader
                || loader.getResource("io/github/jdubois/bootui/standalone/BootUi.class") != null
                || loader.getResource("META-INF/resources/bootui/index.html") != null) {
            throw new IllegalStateException("Standalone leaked into the application");
        }
        var bridge = Class.forName("io.github.jdubois.bootui.agent.bridge.AgentBridge", false, null);
        var status = (Map<?, ?>) bridge.getMethod("status").invoke(null);
        if (!Boolean.TRUE.equals(status.get("attached")) || status.get("claim") != null) {
            throw new IllegalStateException("Expected the original, unclaimed agent");
        }
        if (args[0].equals("refused")) {
            if (!status.toString().contains("Standalone console unavailable (IllegalArgumentException)")) {
                throw new IllegalStateException("Expected an explicit startup refusal");
            }
            return;
        }
        String overview = query(args[0], "overview");
        String tools = query(args[0], "tools");
        if (!overview.contains("\"frameworkName\":\"Plain Java\"") || !tools.contains("get_threads")
                || tools.contains("architecture_scan")) {
            throw new IllegalStateException("Unexpected isolated console capabilities");
        }
    }

    private static String query(String jar, String command) throws Exception {
        var output = Path.of("agent-" + command + ".json");
        var cli = new ProcessBuilder("java", "-jar", jar, "--app", "Java application", "--json", command)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(output.toFile())
                .start();
        try {
            if (!cli.waitFor(30, TimeUnit.SECONDS) || cli.exitValue() != 0) {
                throw new IllegalStateException("The isolated standalone console was not reachable");
            }
            return Files.readString(output);
        } finally {
            if (cli.isAlive()) cli.destroyForcibly();
        }
    }
}
