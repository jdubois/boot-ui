package io.github.jdubois.bootui.autoconfigure.journal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.LoggingEvent;
import io.github.jdubois.bootui.autoconfigure.config.SpringConfigProvider;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

class RuntimeJournalLogAppenderTests {

    /** An invented value, joined at run time. */
    private static final String PLANTED = String.join("-", "made", "up", "value", "0001");

    private final List<RuntimeEvent> published = new CopyOnWriteArrayList<>();

    private RuntimeJournalLogAppender appender;

    @AfterEach
    void uninstall() {
        if (appender != null) {
            appender.destroy();
        }
    }

    @Test
    void recordsWarningsAndErrorsWithTheirTemplateAndRequestButNeverTheirArguments() {
        appender = RuntimeJournalLogAppender.install(published::add);
        Logger logger = LoggerFactory.getLogger("com.example.orders.OrderService");

        try (BootUiCorrelation.Scope ignored =
                BootUiCorrelation.open(CorrelationContext.forRequest("0123456789abcdef"))) {
            logger.info("Order {} placed", 42);
            logger.warn("Payment for order {} retried with token {}", 42, "secret-token");
            logger.error("Order {} failed", 43, new IllegalStateException("boom"));
        }

        assertThat(published).hasSize(2).allSatisfy(event -> {
            assertThat(event.source()).isEqualTo(JournalSource.LOG);
            assertThat(event.requestId()).isEqualTo("0123456789abcdef");
            assertThat(event.thread()).isEqualTo(Thread.currentThread().getName());
        });
        assertThat(published.get(0).payload())
                .isEqualTo(new LogPayload(
                        "com.example.orders.OrderService", "WARN", "Payment for order {} retried with token {}", null));
        assertThat(published.get(0).failedOrSlow()).isFalse();
        assertThat(published.get(1).payload())
                .isEqualTo(new LogPayload(
                        "com.example.orders.OrderService",
                        "ERROR",
                        "Order {} failed",
                        "java.lang.IllegalStateException"));
        assertThat(published.get(1).failedOrSlow()).isTrue();
    }

    @Test
    void namesThePropertyWhoseValueAnArgumentOrACauseHeld() {
        appender = RuntimeJournalLogAppender.install(published::add, secrets());
        Logger logger = LoggerFactory.getLogger("com.example.orders.OrderService");

        logger.warn("Payment refused for {}", PLANTED);
        logger.error("Payment failed", new IllegalStateException("outer", new IllegalArgumentException(PLANTED)));
        logger.warn("Payment refused");

        assertThat(published)
                .extracting(event -> ((LogPayload) event.payload()).secrets())
                .containsExactly(
                        new LogSecrets(List.of("payment.api-secret"), true),
                        new LogSecrets(List.of("payment.api-secret"), true),
                        new LogSecrets(List.of(), true));
        assertThat(published.toString()).doesNotContain(PLANTED);
    }

    @Test
    void aFailingComparisonLeavesTheEventRecordedAndUncompared() {
        LogSecretMatcher failing = mock(LogSecretMatcher.class);
        when(failing.compare(any(), any())).thenThrow(new IllegalStateException("broken"));
        appender = RuntimeJournalLogAppender.install(published::add, failing);

        LoggerFactory.getLogger("com.example.orders.OrderService").warn("Payment refused");

        verify(failing).compare("Payment refused", null);
        assertThat(published)
                .singleElement()
                .satisfies(event ->
                        assertThat(((LogPayload) event.payload()).secrets()).isNull());
    }

    /** The argument stands for one that needs a lock which a thread that logs holds. */
    @Test
    void anotherThreadLogsWhileAnArgumentIsFormatted() {
        appender = RuntimeJournalLogAppender.install(published::add, secrets());
        AtomicBoolean logged = new AtomicBoolean();
        Object argument = new Object() {
            @Override
            public String toString() {
                Thread other = new Thread(() -> appender.doAppend(event("Refused")));
                other.setDaemon(true);
                other.start();
                try {
                    other.join(5_000);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
                logged.set(!other.isAlive());
                return "order 42";
            }
        };

        // Handed to the appender directly: another appender would format the event first and keep the text.
        appender.doAppend(event("Refused {}", argument));

        assertThat(logged).as("the other thread logged within five seconds").isTrue();
        assertThat(published).hasSize(2);
    }

    @Test
    void anArgumentThatLogsItselfIsNotFormattedAgainAndAgain() {
        appender = RuntimeJournalLogAppender.install(published::add, secrets());
        AtomicInteger formatted = new AtomicInteger();
        Object argument = new Object() {
            @Override
            public String toString() {
                if (formatted.incrementAndGet() < 50) {
                    appender.doAppend(event("Loading {}", this));
                }
                return "order 42";
            }
        };

        appender.doAppend(event("Refused {}", argument));

        assertThat(formatted).hasValue(1);
        assertThat(published).hasSize(1);
    }

    @Test
    void anEventWhoseExceptionIsNotAtHandIsNotCompared() {
        appender = RuntimeJournalLogAppender.install(published::add, secrets());
        LoggingEvent event = spy(event("Refused"));
        when(event.getThrowableProxy()).thenReturn(mock(IThrowableProxy.class));

        appender.doAppend(event);

        assertThat(published)
                .singleElement()
                .satisfies(recorded ->
                        assertThat(((LogPayload) recorded.payload()).secrets()).isNull());
    }

    private static LoggingEvent event(String message, Object... arguments) {
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger("com.example.orders.OrderService");
        return new LoggingEvent("test", logger, Level.WARN, message, null, arguments);
    }

    private static LogSecretMatcher secrets() {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of("payment.api-secret", PLANTED)));
        return new LogSecretMatcher(new SpringConfigProvider(environment, null));
    }

    @Test
    void skipsBootUisOwnLoggersAndDetachesOnDestroy() {
        appender = RuntimeJournalLogAppender.install(published::add);

        LoggerFactory.getLogger("io.github.jdubois.bootui.engine.Something").warn("BootUI internal warning");
        // The samples live under BootUI's group but are application code: their warnings are recorded.
        LoggerFactory.getLogger("io.github.jdubois.bootui.sample.Shop").warn("Sample warning");
        appender.destroy();
        LoggerFactory.getLogger("com.example.Late").warn("After the context closed");
        appender = null;

        assertThat(published)
                .singleElement()
                .satisfies(event -> assertThat(((LogPayload) event.payload()).logger())
                        .isEqualTo("io.github.jdubois.bootui.sample.Shop"));
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        assertThat(context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)
                        .getAppender(RuntimeJournalLogAppender.APPENDER_NAME))
                .isNull();
    }

    @Test
    void installingAgainReplacesThePreviousAppender() {
        List<RuntimeEvent> previous = new CopyOnWriteArrayList<>();
        RuntimeJournalLogAppender first = RuntimeJournalLogAppender.install(previous::add);
        appender = RuntimeJournalLogAppender.install(published::add);

        LoggerFactory.getLogger("com.example.Restarted").warn("After a DevTools restart");

        assertThat(first.isStarted()).isFalse();
        assertThat(previous).isEmpty();
        assertThat(published).hasSize(1);
    }
}
