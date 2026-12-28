package example;

import io.github.jdubois.bootui.client.JsonValue;
import io.github.jdubois.bootui.standalone.BootUi;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/** Plain Java consumer shared by the distribution smoke test and the browser suite. */
public class PlainJava {
    public static void main(String[] args) throws Exception {
        try (var console = BootUi.start()) {
            if (args.length == 1 && args[0].equals("disabled")) {
                if (console.url().isPresent()) throw new IllegalStateException("Active without opt-in");
                return;
            }
            URI url = console.url().orElseThrow();
            if (!url.getHost().equals("127.0.0.1") || url.getPort() <= 0) {
                throw new IllegalStateException("Expected a bound loopback listener");
            }
            if (args.length == 0) {
                System.out.println(url);
                System.in.read();
            } else {
                verifyConsumer(url, args[0]);
            }
        }
    }

    private static void verifyConsumer(URI url, String cli) throws Exception {
        var request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10)).build();
        var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || !response.body().contains("id=\"app\"")) {
            throw new IllegalStateException("The standalone dependency did not supply the UI");
        }
        Path output = Path.of("threads.json");
        var process = new ProcessBuilder("java", "-jar", cli, "--app", "Java application", "--json", "threads",
                        "--limit", "1")
                .redirectOutput(output.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IllegalStateException("The CLI could not query the plain Java instance");
            }
            if (JsonValue.parseStrict(Files.readString(output)).get("threads").size() != 1) {
                throw new IllegalStateException("Expected one live thread from the CLI");
            }
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
