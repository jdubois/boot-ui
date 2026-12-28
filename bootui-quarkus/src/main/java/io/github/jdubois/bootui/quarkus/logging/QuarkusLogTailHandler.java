package io.github.jdubois.bootui.quarkus.logging;

import io.github.jdubois.bootui.core.dto.LogLineDto;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.journal.ThrowableMarks;
import io.github.jdubois.bootui.engine.logtail.LogTailBuffer;
import io.github.jdubois.bootui.engine.support.InternalPackageMatcher;
import io.github.jdubois.bootui.quarkus.QuarkusActivation;
import io.github.jdubois.bootui.quarkus.correlation.QuarkusRequestCorrelation;
import java.text.MessageFormat;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.jboss.logmanager.ExtLogRecord;

/**
 * Quarkus capture side of the Log Tail panel: a {@code java.util.logging} {@link Handler} attached to the
 * root logger (the JBoss LogManager runs as a {@code java.util.logging.LogManager}) that pushes each
 * record into the shared {@link LogTailBuffer}. It is the Quarkus analogue of the Spring adapter's
 * {@code BootUiLogAppender}; the buffer (capping, replay snapshot, live fan-out) is shared, so both
 * platforms serve the identical {@code /recent} + SSE {@code /stream} wire.
 *
 * <p>BootUI's own loggers are dropped so the panel never tails its own internals. The handler is silent on every path
 * and the buffer carries a re-entrancy guard, so capture can never recurse into the logging system.</p>
 */
public final class QuarkusLogTailHandler extends Handler {

    private final LogTailBuffer buffer;
    private final InternalPackageMatcher internalPackages;
    private final RuntimeEventSink journal;
    private final LogSecretMatcher secrets;

    public QuarkusLogTailHandler(LogTailBuffer buffer, InternalPackageMatcher internalPackages) {
        this(buffer, internalPackages, null);
    }

    /**
     * @param journal the runtime journal, which receives each {@code WARN} and {@code ERROR} event with its template
     *     and the request it was logged in ({@code docs/PLAN-v2.md} §5.2); {@code null} publishes nothing
     */
    public QuarkusLogTailHandler(
            LogTailBuffer buffer, InternalPackageMatcher internalPackages, RuntimeEventSink journal) {
        this(buffer, internalPackages, journal, null);
    }

    /**
     * @param secrets what compares each {@code WARN} and {@code ERROR} event's text with the sensitive values, or {@code
     *     null} to compare none
     */
    public QuarkusLogTailHandler(
            LogTailBuffer buffer,
            InternalPackageMatcher internalPackages,
            RuntimeEventSink journal,
            LogSecretMatcher secrets) {
        this.buffer = buffer;
        this.internalPackages = internalPackages;
        this.journal = journal == null ? RuntimeEventSink.NONE : journal;
        this.secrets = secrets;
    }

    boolean capturePaused() {
        return QuarkusActivation.isNativeInactive() || buffer.paused();
    }

    @Override
    public void publish(LogRecord record) {
        if (QuarkusActivation.isNativeInactive() || record == null || buffer.paused()) {
            return;
        }
        String logger = record.getLoggerName();
        if (internalPackages.matchesName(logger)) {
            return;
        }
        String level = QuarkusLoggerProvider.canonicalName(record.getLevel());
        buffer.add(new LogLineDto(
                record.getMillis(),
                level,
                logger == null ? "ROOT" : logger,
                formatMessage(record),
                Thread.currentThread().getName()));
        if (LogPayload.isRecorded(level)) {
            publish(record, logger, level);
        }
    }

    private void publish(LogRecord record, String logger, String level) {
        try {
            Throwable thrown = record.getThrown();
            journal.offer(RuntimeEvent.of(
                    JournalSource.LOG,
                    record.getMillis(),
                    -1,
                    QuarkusRequestCorrelation.current(),
                    Thread.currentThread().getName(),
                    null,
                    "ERROR".equals(level) || "FATAL".equals(level),
                    new LogPayload(
                            logger == null ? "ROOT" : logger,
                            level,
                            record.getMessage(),
                            thrown == null ? null : thrown.getClass().getName(),
                            ThrowableMarks.of(thrown),
                            compare(record, thrown))));
        } catch (RuntimeException ex) {
            // Recording never disturbs the application's logging.
        }
    }

    /** The sensitive properties the event's text held; a failure leaves the event uncompared, never unrecorded. */
    private LogSecrets compare(LogRecord record, Throwable thrown) {
        if (secrets == null || journal.paused()) {
            return null;
        }
        try {
            // formatMessage knows only {0} placeholders, while a JBoss record can also be printf-style.
            return secrets.compare(
                    record instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : formatMessage(record),
                    thrown);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static String formatMessage(LogRecord record) {
        String message = record.getMessage();
        if (message == null) {
            return "";
        }
        Object[] params = record.getParameters();
        if (params == null || params.length == 0 || !message.contains("{0")) {
            return message;
        }
        try {
            return MessageFormat.format(message, params);
        } catch (RuntimeException | LinkageError ex) {
            return message;
        }
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}
}
