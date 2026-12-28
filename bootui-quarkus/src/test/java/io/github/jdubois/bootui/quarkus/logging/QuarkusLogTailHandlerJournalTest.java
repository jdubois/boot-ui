package io.github.jdubois.bootui.quarkus.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.LogPayload;
import io.github.jdubois.bootui.engine.journal.LogSecretMatcher;
import io.github.jdubois.bootui.engine.journal.LogSecrets;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.logtail.LogTailBuffer;
import io.github.jdubois.bootui.engine.support.InternalPackageMatcher;
import io.github.jdubois.bootui.quarkus.config.QuarkusConfigProvider;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.smallrye.config.PropertiesConfigSource;
import io.smallrye.config.SmallRyeConfigBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.jboss.logmanager.ExtLogRecord;
import org.jboss.logmanager.ExtLogRecord.FormatStyle;
import org.junit.jupiter.api.Test;

class QuarkusLogTailHandlerJournalTest {

    /** An invented value, joined at run time. */
    private static final String PLANTED = String.join("-", "made", "up", "value", "0001");

    @Test
    void publishesWarningsAndErrorsWithTheirTemplateAndRequestButNeverTheirParameters() {
        List<RuntimeEvent> published = new ArrayList<>();
        QuarkusLogTailHandler handler = new QuarkusLogTailHandler(
                new LogTailBuffer(), new InternalPackageMatcher(List.of("io.github.jdubois.bootui")), published::add);

        try (BootUiCorrelation.Scope ignored =
                BootUiCorrelation.open(CorrelationContext.forRequest("0123456789abcdef"))) {
            handler.publish(record(Level.INFO, "com.example.Orders", "Order {0} placed", null));
            handler.publish(record(Level.WARNING, "com.example.Orders", "Payment {0} retried", null));
            handler.publish(
                    record(Level.SEVERE, "com.example.Orders", "Order {0} failed", new IllegalStateException()));
            handler.publish(record(Level.SEVERE, "io.github.jdubois.bootui.engine.X", "internal", null));
        }

        assertThat(published).hasSize(2).allSatisfy(event -> {
            assertThat(event.source()).isEqualTo(JournalSource.LOG);
            assertThat(event.requestId()).isEqualTo("0123456789abcdef");
        });
        assertThat(published.get(0).payload())
                .isEqualTo(new LogPayload("com.example.Orders", "WARN", "Payment {0} retried", null));
        assertThat(published.get(1).payload())
                .isEqualTo(new LogPayload(
                        "com.example.Orders", "ERROR", "Order {0} failed", "java.lang.IllegalStateException"));
        assertThat(published.get(1).failedOrSlow()).isTrue();
    }

    @Test
    void namesThePropertyWhoseValueAnArgumentOrACauseHeld() {
        List<RuntimeEvent> published = new ArrayList<>();
        QuarkusLogTailHandler handler = handler(published, new LogSecretMatcher(config()));

        handler.publish(planted(new LogRecord(Level.WARNING, "Payment refused for {0}")));
        handler.publish(planted(
                new ExtLogRecord(Level.WARNING, "Payment refused for %s", FormatStyle.PRINTF, "com.example.X")));
        LogRecord failed = new LogRecord(Level.SEVERE, "Payment failed");
        failed.setLoggerName("com.example.Payments");
        failed.setThrown(new IllegalStateException("outer", new IllegalArgumentException(PLANTED)));
        handler.publish(failed);
        handler.publish(record(Level.WARNING, "com.example.Payments", "Payment refused", null));

        LogSecrets found = new LogSecrets(List.of("payment.api-secret"), true);
        assertThat(published)
                .extracting(event -> ((LogPayload) event.payload()).secrets())
                .containsExactly(found, found, found, new LogSecrets(List.of(), true));
        assertThat(published.toString()).doesNotContain(PLANTED);
    }

    @Test
    void aFailingComparisonLeavesTheEventRecordedAndUncompared() {
        List<RuntimeEvent> published = new ArrayList<>();
        LogSecretMatcher failing = mock(LogSecretMatcher.class);
        when(failing.compare(any(), any())).thenThrow(new IllegalStateException("broken"));

        handler(published, failing).publish(record(Level.WARNING, "com.example.Payments", "Payment refused", null));

        verify(failing).compare("Payment refused", null);
        assertThat(published)
                .singleElement()
                .satisfies(event ->
                        assertThat(((LogPayload) event.payload()).secrets()).isNull());
    }

    @Test
    void anArgumentWhoseClassCannotBeLoadedNeverDisturbsTheApplicationsLogging() {
        List<RuntimeEvent> published = new ArrayList<>();
        QuarkusLogTailHandler handler = handler(published, new LogSecretMatcher(config()));
        Object broken = new Object() {
            @Override
            public String toString() {
                throw new NoClassDefFoundError("broken");
            }
        };
        List<LogRecord> records = List.of(
                new ExtLogRecord(Level.WARNING, "Refused for %s", FormatStyle.PRINTF, "com.example.X"),
                new LogRecord(Level.WARNING, "Refused for {0}"));

        for (LogRecord record : records) {
            record.setLoggerName("com.example.Payments");
            record.setParameters(new Object[] {broken});
            assertThatCode(() -> handler.publish(record))
                    .as(record.getMessage())
                    .doesNotThrowAnyException();
        }

        assertThat(published).hasSize(2);
    }

    @Test
    void aPausedJournalComparesNothing() {
        RuntimeEventSink paused = mock(RuntimeEventSink.class);
        when(paused.paused()).thenReturn(true);
        LogSecretMatcher secrets = mock(LogSecretMatcher.class);

        new QuarkusLogTailHandler(new LogTailBuffer(), new InternalPackageMatcher(List.of()), paused, secrets)
                .publish(record(Level.WARNING, "com.example.Payments", "Payment refused", null));

        verifyNoInteractions(secrets);
    }

    /** The argument stands for one that needs a lock which a thread that logs holds. */
    @Test
    void anotherThreadLogsWhileAnArgumentIsFormatted() {
        List<RuntimeEvent> published = new CopyOnWriteArrayList<>();
        QuarkusLogTailHandler handler = handler(published, new LogSecretMatcher(config()));
        AtomicBoolean logged = new AtomicBoolean();
        Object argument = new Object() {
            @Override
            public String toString() {
                Thread other =
                        new Thread(() -> handler.publish(record(Level.WARNING, "com.example.X", "Refused", null)));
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

        LogRecord record = new ExtLogRecord(Level.WARNING, "Refused %s", FormatStyle.PRINTF, "com.example.X");
        record.setLoggerName("com.example.Payments");
        record.setParameters(new Object[] {argument});
        handler.publish(record);

        assertThat(logged).as("the other thread logged within five seconds").isTrue();
        assertThat(published).hasSize(2);
    }

    private static QuarkusLogTailHandler handler(List<RuntimeEvent> published, LogSecretMatcher secrets) {
        return new QuarkusLogTailHandler(
                new LogTailBuffer(), new InternalPackageMatcher(List.of()), published::add, secrets);
    }

    private static LogRecord planted(LogRecord record) {
        record.setLoggerName("com.example.Payments");
        record.setParameters(new Object[] {PLANTED});
        return record;
    }

    private static QuarkusConfigProvider config() {
        return new QuarkusConfigProvider(new SmallRyeConfigBuilder()
                .withSources(new PropertiesConfigSource(Map.of("payment.api-secret", PLANTED), "test", 500))
                .build());
    }

    private static LogRecord record(Level level, String logger, String message, Throwable thrown) {
        LogRecord record = new LogRecord(level, message);
        record.setLoggerName(logger);
        record.setParameters(new Object[] {"secret-42"});
        record.setThrown(thrown);
        return record;
    }
}
