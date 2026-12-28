package io.github.jdubois.bootui.engine.safety;

import java.io.IOException;
import java.io.InputStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Fixed, read-only queries. Neither executable paths nor daemon addresses come from the browser or project. */
final class TailscaleTransport {
    private static final int LIMIT = 1024 * 1024;
    private static final Path SOCKET = Path.of("/var/run/tailscale/tailscaled.sock");

    private TailscaleTransport() {}

    static List<TailscaleDiscovery.Source> sources(TailscaleDiscovery.Decoder decoder) {
        var sources = new ArrayList<TailscaleDiscovery.Source>();
        String os = System.getProperty("os.name", "");
        if (os.equals("Linux") && Files.exists(SOCKET)) {
            sources.add(sharing -> decoder.decode(bounded(() -> localApi(SOCKET, sharing))));
        }
        List<String> paths = os.startsWith("Windows")
                ? List.of("C:\\Program Files\\Tailscale\\tailscale.exe")
                : os.startsWith("Mac")
                        ? List.of(
                                "/Applications/Tailscale.app/Contents/MacOS/Tailscale",
                                "/opt/homebrew/bin/tailscale",
                                "/usr/local/bin/tailscale")
                        : List.of("/usr/bin/tailscale", "/usr/local/bin/tailscale");
        paths.stream()
                .map(Path::of)
                .filter(path -> Files.isRegularFile(path) && Files.isExecutable(path))
                .findFirst()
                .ifPresent(path -> sources.add(new Client(path, decoder)));
        return sources;
    }

    record Client(Path executable, TailscaleDiscovery.Decoder decoder) implements TailscaleDiscovery.Source {
        @Override
        public String name() {
            return "CLI";
        }

        @Override
        public Map<?, ?> read(boolean sharing) throws IOException, InterruptedException {
            var command = sharing
                    ? new ProcessBuilder(executable.toString(), "serve", "status", "--json")
                    : new ProcessBuilder(executable.toString(), "status", "--json", "--peers=false");
            command.environment().put("TAILSCALE_BE_CLI", "1");
            Process process =
                    command.redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                process.getOutputStream().close();
                byte[] data = bounded(() -> {
                    byte[] bytes = readLimited(process.getInputStream());
                    if (process.waitFor() != 0) throw new IOException("Tailscale status failed");
                    return bytes;
                });
                return decoder.decode(data);
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        }
    }

    static byte[] localApi(Path socket, boolean sharing) throws IOException {
        String endpoint = sharing ? "serve-config" : "status?peers=false";
        // HTTP/1.0 requests a close-delimited response, without chunked transfer encoding.
        var request = StandardCharsets.US_ASCII.encode("GET /localapi/v0/" + endpoint
                + " HTTP/1.0\r\nHost: local-tailscaled.sock\r\nConnection: close\r\n\r\n");
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX)) {
            channel.connect(UnixDomainSocketAddress.of(socket));
            while (request.hasRemaining()) channel.write(request);
            byte[] response = readLimited(Channels.newInputStream(channel));
            String text = new String(response, StandardCharsets.ISO_8859_1);
            int end = text.indexOf("\r\n\r\n");
            if (end < 0 || !(text.startsWith("HTTP/1.0 200 ") || text.startsWith("HTTP/1.1 200 "))) {
                throw new IOException("Tailscale LocalAPI refused the request");
            }
            if (sharing && text.substring(end + 4).strip().equals("null"))
                return "{}".getBytes(StandardCharsets.US_ASCII);
            return Arrays.copyOfRange(response, end + 4, response.length);
        } catch (UnsupportedOperationException unsupported) {
            throw new IOException("Unix sockets unavailable", unsupported);
        }
    }

    private static byte[] readLimited(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(LIMIT + 1);
        if (bytes.length > LIMIT) throw new IOException("Tailscale response too large");
        return bytes;
    }

    private static byte[] bounded(Callable<byte[]> operation) throws IOException, InterruptedException {
        var task = new FutureTask<>(operation);
        var thread = new Thread(task, "bootui-tailscale-read");
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(3, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException failure) {
            throw new IOException("Cannot read Tailscale status within the limit", failure);
        } finally {
            task.cancel(true);
        }
    }
}
