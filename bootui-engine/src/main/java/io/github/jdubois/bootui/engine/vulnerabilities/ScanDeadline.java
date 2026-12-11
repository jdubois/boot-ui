package io.github.jdubois.bootui.engine.vulnerabilities;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Shared whole-scan deadline and bounded HTTP execution helper for dependency vulnerability providers and
 * optional EPSS enrichment.
 */
public final class ScanDeadline {

    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);
    public static final Duration DEFAULT_SCAN_TIMEOUT = Duration.ofSeconds(60);

    public record RequestBudget(Duration timeout, boolean cappedByDeadline) {}

    private final String deadlineMessage;
    private final long startNanos = System.nanoTime();
    private final long budgetNanos;
    private volatile boolean expired;

    public ScanDeadline(Duration scanTimeout) {
        this(scanTimeout, "Vulnerability scan deadline exceeded");
    }

    public ScanDeadline(Duration scanTimeout, String deadlineMessage) {
        Duration effective = scanTimeout == null || scanTimeout.isNegative() || scanTimeout.isZero()
                ? DEFAULT_SCAN_TIMEOUT
                : scanTimeout;
        this.budgetNanos = effective.toNanos();
        this.deadlineMessage = Objects.requireNonNull(deadlineMessage, "deadlineMessage");
    }

    public long remainingNanos() {
        long remaining = budgetNanos - (System.nanoTime() - startNanos);
        if (remaining <= 0L) {
            expired = true;
            return 0L;
        }
        return remaining;
    }

    public boolean checkExpired() {
        return expired || remainingNanos() == 0L;
    }

    public boolean isExpired() {
        return expired;
    }

    public void markExpired() {
        expired = true;
    }

    public RequestBudget requestBudget(Duration perRequestTimeout) throws IOException {
        long remaining = remainingNanos();
        if (remaining <= 0L) {
            throw new IOException(deadlineMessage);
        }
        Duration effectiveRequest =
                perRequestTimeout == null || perRequestTimeout.isNegative() || perRequestTimeout.isZero()
                        ? DEFAULT_REQUEST_TIMEOUT
                        : perRequestTimeout;
        if (remaining <= effectiveRequest.toNanos()) {
            return new RequestBudget(Duration.ofNanos(Math.max(1_000_000L, remaining)), true);
        }
        return new RequestBudget(effectiveRequest, false);
    }

    public IOException translateFailure(IOException ex, RequestBudget budget) {
        if ((ex instanceof HttpTimeoutException && budget.cappedByDeadline()) || checkExpired()) {
            expired = true;
            return new IOException(deadlineMessage, ex);
        }
        return ex;
    }

    public HttpResponse<String> sendBounded(
            HttpClient httpClient, HttpRequest request, HttpResponse.BodyHandler<String> handler, RequestBudget budget)
            throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        CompletableFuture<HttpResponse<String>> future = httpClient.sendAsync(request, handler);
        try {
            return future.get(budget.timeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            throw translateFailure(new HttpTimeoutException("request timed out"), budget);
        } catch (InterruptedException ex) {
            future.cancel(true);
            throw ex;
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof IOException ioEx) {
                throw translateFailure(ioEx, budget);
            }
            if (cause instanceof InterruptedException interruptedEx) {
                throw interruptedEx;
            }
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            throw translateFailure(new IOException(cause), budget);
        }
    }

    /**
     * Validates and normalizes a configured HTTP(S) base URI without query, fragment, or embedded user-info
     * credentials. Returns {@code null} when blank or invalid so callers can fail closed without throwing at
     * startup or echoing credentials.
     */
    public static URI parseSafeBaseUri(String rawUri) {
        if (rawUri == null || rawUri.isBlank()) {
            return null;
        }
        String trimmed = rawUri.trim();
        if (trimmed.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))) {
            return null;
        }
        final URI parsed;
        try {
            parsed = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        String scheme = parsed.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))
                || parsed.getHost() == null
                || parsed.getHost().isBlank()
                || parsed.getRawUserInfo() != null
                || parsed.getRawQuery() != null
                || parsed.getRawFragment() != null) {
            return null;
        }
        String path = parsed.getRawPath();
        while (path != null && path.endsWith("/") && path.length() > 1) {
            path = path.substring(0, path.length() - 1);
        }
        if ("/".equals(path)) {
            path = "";
        }
        return URI.create(scheme + "://" + parsed.getRawAuthority() + (path == null ? "" : path));
    }

    /** Resolves {@code relativePath} (starting with {@code /}) underneath {@code baseUri}'s path prefix. */
    public static URI resolvePath(URI baseUri, String relativePath) {
        String basePath = baseUri.getRawPath();
        String prefix = basePath == null || "/".equals(basePath) ? "" : basePath;
        String suffix = relativePath.startsWith("/") ? relativePath : "/" + relativePath;
        return URI.create(baseUri.getScheme() + "://" + baseUri.getRawAuthority() + prefix + suffix);
    }

    /** Sanitizes an exception message so raw credentials or control characters never enter scan status text. */
    public static String safeErrorMessage(Throwable ex) {
        if (ex == null || ex.getMessage() == null || ex.getMessage().isBlank()) {
            return ex == null ? "unknown error" : ex.getClass().getSimpleName();
        }
        String cleaned = ex.getMessage()
                .replaceAll("(?i)(basic|bearer|token)\\s+[^\\s,;\"']+", "$1 ******")
                .replaceAll("(?i)(https?://)[^/@\\s]+@", "$1******@")
                .replaceAll("[\\p{Cntrl}]", " ")
                .trim();
        return cleaned.length() > 240 ? cleaned.substring(0, 240) + "..." : cleaned;
    }
}
