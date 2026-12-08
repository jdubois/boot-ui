package io.github.jdubois.bootui.autoconfigure.sqltrace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.jdubois.bootui.core.dto.RequestJournalProfileDto;
import io.github.jdubois.bootui.core.dto.RequestTimelineItemDto;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RequestJournalProfiles;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.sql.Connection;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class HikariPoolTimeoutCaptureTests {

    @Test
    void recordsHikariAcquisitionTimeoutAndInFlightLeaseWithoutExposingCredentials() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setPoolName("ordersHikariPool");
        config.setJdbcUrl("jdbc:h2:mem:hikari_timeout_test;DB_CLOSE_DELAY=-1");
        config.setUsername("sa");
        config.setPassword("top-secret-hikari-pw");
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(250L);

        try (HikariDataSource rawPool = new HikariDataSource(config);
                RuntimeJournal journal = new RuntimeJournal(
                        new RuntimeJournalSettings(true, 1_000, 10_000_000L, 1_000, 10, 10, JournalSource.all()),
                        RunIdentity.start())) {
            JournalAggregates aggregates = new JournalAggregates();
            journal.addListener(aggregates);

            SqlTraceRecorder recorder = new SqlTraceRecorder(true, true, false, false, 100, 100, 2000, 200, 5);
            recorder.setRuntimeEventSink(journal);
            SqlTraceDataSourceBeanPostProcessor bpp = new SqlTraceDataSourceBeanPostProcessor(provider(recorder));
            DataSource traced = (DataSource) bpp.postProcessAfterInitialization(rawPool, "ordersDataSource");

            try (Connection held = traced.getConnection()) {
                assertThat(recorder.openConnectionsSnapshot().leases())
                        .singleElement()
                        .satisfies(lease -> assertThat(lease.dataSource()).isEqualTo("ordersDataSource"));

                long requestStart = System.currentTimeMillis();
                try (BootUiCorrelation.Scope ignored =
                        BootUiCorrelation.open(CorrelationContext.forRequest("1122334455667788"))) {
                    assertThatThrownBy(traced::getConnection).isInstanceOf(SQLTransientConnectionException.class);
                }
                journal.offer(new RuntimeEvent(
                        JournalSource.HTTP,
                        requestStart,
                        300_000_000L,
                        "1122334455667788",
                        null,
                        null,
                        "http-nio-1",
                        ThreadKind.WORKER,
                        true,
                        new HttpPayload("GET", "/orders", "/orders", null, 503)));
            }

            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
            assertThat(recorder.openConnectionsSnapshot().leases()).isEmpty();

            List<ConnectionFailurePayload> failures = journal.entries().stream()
                    .map(JournalEntry::event)
                    .filter(e -> e.payload() instanceof ConnectionFailurePayload)
                    .map(e -> (ConnectionFailurePayload) e.payload())
                    .toList();
            assertThat(failures).singleElement().satisfies(failure -> {
                assertThat(failure.dataSource()).isEqualTo("ordersDataSource");
                assertThat(failure.waitNanos()).isGreaterThanOrEqualTo(180_000_000L);
                assertThat(failure.exceptionClass()).isEqualTo(SQLTransientConnectionException.class.getName());
            });

            RequestJournalProfiles profiles = new RequestJournalProfiles(journal, aggregates, 1_000L, 5, panel -> true);
            RequestJournalProfileDto profile = profiles.profile("1122334455667788");
            assertThat(profile.timeline())
                    .extracting(RequestTimelineItemDto::label)
                    .contains("Connection checkout failed from ordersDataSource");
            assertThat(profile.timeline().toString()).doesNotContain("top-secret-hikari-pw");
        }
    }

    private static <T> ObjectProvider<T> provider(T value) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) {
                return value;
            }

            @Override
            public T getIfAvailable() {
                return value;
            }

            @Override
            public T getIfUnique() {
                return value;
            }

            @Override
            public T getObject() {
                return value;
            }

            @Override
            public Iterator<T> iterator() {
                return List.of(value).iterator();
            }

            @Override
            public Stream<T> stream() {
                return Stream.of(value);
            }
        };
    }
}
