package io.github.jdubois.bootui.autoconfigure.journal;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.UnsynchronizedAppenderBase;
import ch.qos.logback.core.util.ReentryGuard;
import ch.qos.logback.core.util.ReentryGuardFactory;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.journal.ThrowableMarks;
import io.github.jdubois.bootui.engine.support.InternalPackageMatcher;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

/**
 * Records each application {@code WARN} and {@code ERROR} log event in the runtime journal ({@code docs/PLAN-v2.md}
 * §5.2), with its unformatted template and the request it was logged in, never its formatted message. Installed on
 * Logback's root logger when the application context starts, unlike Log Tail's appender, which waits for the panel to
 * open, and removed when the context closes, so a DevTools restart never leaves it behind. BootUI's own loggers are
 * skipped. The text is compared with the application's sensitive values here, and only the names of the matched
 * properties are recorded. Not synchronized, since formatting the text runs the application's {@code toString()}.
 */
public final class RuntimeJournalLogAppender extends UnsynchronizedAppenderBase<ILoggingEvent>
        implements DisposableBean {

    static final String APPENDER_NAME = "BOOTUI_RUNTIME_JOURNAL";

    private final RuntimeEventSink journal;
    private final LogSecretMatcher secrets;

    RuntimeJournalLogAppender(RuntimeEventSink journal, LogSecretMatcher secrets) {
        this.journal = journal;
        this.secrets = secrets;
    }

    /** Installs an appender that compares no text, as {@link #install(RuntimeEventSink, LogSecretMatcher)} does. */
    public static RuntimeJournalLogAppender install(RuntimeEventSink journal) {
        return install(journal, null);
    }

    /**
     * Installs an appender on Logback's root logger, or returns {@code null} when Logback is not the logger.
     *
     * @param secrets what compares each event's text with the sensitive values, or {@code null} to compare none
     */
    public static RuntimeJournalLogAppender install(RuntimeEventSink journal, LogSecretMatcher secrets) {
        ILoggerFactory factory = LoggerFactory.getILoggerFactory();
        if (!(factory instanceof LoggerContext context)) {
            return null;
        }
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (root.getAppender(APPENDER_NAME) instanceof RuntimeJournalLogAppender previous) {
            previous.destroy();
        }
        RuntimeJournalLogAppender appender = new RuntimeJournalLogAppender(journal, secrets);
        appender.setContext(context);
        appender.setName(APPENDER_NAME);
        appender.start();
        root.addAppender(appender);
        return appender;
    }

    /** An argument's {@code toString()} can log, even itself, while its event is formatted here. */
    @Override
    protected ReentryGuard buildReentryGuard() {
        return ReentryGuardFactory.makeGuard(ReentryGuardFactory.GuardType.THREAD_LOCAL);
    }

    @Override
    protected void append(ILoggingEvent event) {
        if (journal.paused()) {
            return;
        }
        if (!event.getLevel().isGreaterOrEqual(Level.WARN)) {
            return;
        }
        String logger = event.getLoggerName();
        if (InternalPackageMatcher.BOOTUI.matchesName(logger)) {
            return;
        }
        try {
            IThrowableProxy throwable = event.getThrowableProxy();
            journal.offer(RuntimeEvent.of(
                    JournalSource.LOG,
                    event.getTimeStamp(),
                    -1,
                    BootUiCorrelation.current(),
                    event.getThreadName(),
                    null,
                    event.getLevel().isGreaterOrEqual(Level.ERROR),
                    new LogPayload(
                            logger,
                            event.getLevel().toString(),
                            event.getMessage(),
                            throwable == null ? null : throwable.getClassName(),
                            throwable instanceof ThrowableProxy proxy ? ThrowableMarks.of(proxy.getThrowable()) : null,
                            compare(event, throwable))));
        } catch (RuntimeException ex) {
            // Recording never disturbs the application's logging.
        }
    }

    /** The sensitive properties the event's text held; a failure leaves the event uncompared, never unrecorded. */
    private LogSecrets compare(ILoggingEvent event, IThrowableProxy throwable) {
        if (secrets == null || (throwable != null && !(throwable instanceof ThrowableProxy))) {
            return null;
        }
        try {
            return secrets.compare(
                    event.getFormattedMessage(),
                    throwable instanceof ThrowableProxy proxy ? proxy.getThrowable() : null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @Override
    public void destroy() {
        if (getContext() instanceof LoggerContext context) {
            context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).detachAppender(this);
        }
        stop();
    }
}
