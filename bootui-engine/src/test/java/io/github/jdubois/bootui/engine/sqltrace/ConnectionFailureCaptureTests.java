package io.github.jdubois.bootui.engine.sqltrace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.RequestJournalProfileDto;
import io.github.jdubois.bootui.core.dto.RequestTimelineItemDto;
import io.github.jdubois.bootui.engine.activity.BootUiJdbcCaptureGuard;
import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.correlation.RunIdentity;
import io.github.jdubois.bootui.engine.journal.ConnectionFailurePayload;
import io.github.jdubois.bootui.engine.journal.HttpPayload;
import io.github.jdubois.bootui.engine.journal.JournalAggregates;
import io.github.jdubois.bootui.engine.journal.JournalEntry;
import io.github.jdubois.bootui.engine.journal.JournalEntryCodec;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.OpenConnectionLease;
import io.github.jdubois.bootui.engine.journal.RequestJournalProfiles;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.journal.RuntimeJournal;
import io.github.jdubois.bootui.engine.journal.RuntimeJournalSettings;
import io.github.jdubois.bootui.spi.CorrelationContext;
import io.github.jdubois.bootui.spi.ThreadKind;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class ConnectionFailureCaptureTests {

    private static SqlTraceRecorder recorder() {
        return new SqlTraceRecorder(true, true, false, false, 100, 100, 2000, 200, 5);
    }

    @Test
    void rethrowsIdenticalThrowableRecordsOnceWithoutMessageOrCredentialsAndExtractsNestedSqlState() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> events = new ArrayList<>();
        recorder.setRuntimeEventSink(events::add);

        SQLException rootCause = new SQLException(
                "FATAL: password authentication failed for user \"admin\" at db.secret.internal", "28P01");
        SQLTransientConnectionException poolEx = new SQLTransientConnectionException(
                "HikariPool-1 - Connection is not available, timed out", (String) null, rootCause);

        DataSource ds = mock(DataSource.class);
        when(ds.getConnection("admin", "s3cr3t-pass")).thenAnswer(inv -> {
            Thread.sleep(5);
            throw poolEx;
        });

        DataSource traced = SqlTracingProxies.wrapNamed(ds, recorder, "primary");
        long before = System.nanoTime();
        try (BootUiCorrelation.Scope ignored = BootUiCorrelation.open(CorrelationContext.forRequest("req-fail-1"))) {
            assertThatThrownBy(() -> traced.getConnection("admin", "s3cr3t-pass"))
                    .isSameAs(poolEx);
        }

        assertThat(events).singleElement().satisfies(event -> {
            assertThat(event.source()).isEqualTo(JournalSource.CONNECTION);
            assertThat(event.durationNanos()).isZero();
            assertThat(event.failedOrSlow()).isTrue();
            assertThat(event.requestId()).isEqualTo("req-fail-1");
            ConnectionFailurePayload payload = (ConnectionFailurePayload) event.payload();
            assertThat(payload.dataSource()).isEqualTo("primary");
            assertThat(payload.waitNanos()).isGreaterThanOrEqualTo(4_000_000L);
            assertThat(payload.startNanos()).isGreaterThanOrEqualTo(before);
            assertThat(payload.exceptionClass()).isEqualTo(SQLTransientConnectionException.class.getName());
            assertThat(payload.sqlState()).isEqualTo("28P01");

            // Round-trip codec check and verification that no message, host, or password was serialized
            // (JournalEntryCodec writes chars as UTF-16BE, so strip NULs before scanning ASCII substrings).
            byte[] encoded = JournalEntryCodec.encode(new JournalEntry(1L, event, 0));
            String stripped = new String(encoded, StandardCharsets.ISO_8859_1).replace("\u0000", "");
            assertThat(stripped)
                    .contains("primary")
                    .contains("28P01")
                    .doesNotContain("s3cr3t-pass")
                    .doesNotContain("admin")
                    .doesNotContain("db.secret.internal")
                    .doesNotContain("timed out");
            JournalEntry decoded = JournalEntryCodec.decode(encoded);
            assertThat(decoded.event().payload()).isEqualTo(payload);
        });
    }

    @Test
    void sinkErrorNeverReplacesApplicationThrowableAndGuardSuppressesBootUiOwnCheckouts() throws Exception {
        SqlTraceRecorder recorder = recorder();
        recorder.setRuntimeEventSink(new RuntimeEventSink() {
            @Override
            public boolean offer(RuntimeEvent event) {
                throw new AssertionError("boom inside sink");
            }

            @Override
            public boolean records(JournalSource source) {
                return true;
            }
        });

        SQLException appEx = new SQLException("boom", "08006");
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenThrow(appEx);
        DataSource traced = SqlTracingProxies.wrapNamed(ds, recorder, "primary");

        assertThatThrownBy(traced::getConnection).isSameAs(appEx);

        List<RuntimeEvent> captured = new ArrayList<>();
        recorder.setRuntimeEventSink(captured::add);
        BootUiJdbcCaptureGuard.runSuppressed(
                () -> assertThatThrownBy(traced::getConnection).isSameAs(appEx));
        assertThat(captured).isEmpty();
    }

    @Test
    void tracksOpenConnectionsUntilReleasedWithoutInflatingHeldConnectionCountsInAggregates() throws Exception {
        try (RuntimeJournal journal = new RuntimeJournal(
                new RuntimeJournalSettings(true, 1_000, 10_000_000L, 1_000, 10, 10, JournalSource.all()),
                RunIdentity.start())) {
            JournalAggregates aggregates = new JournalAggregates();
            journal.addListener(aggregates);

            SqlTraceRecorder recorder = recorder();
            recorder.setRuntimeEventSink(journal);

            DataSource ds = mock(DataSource.class);
            Connection rawConn = mock(Connection.class);
            when(ds.getConnection())
                    .thenAnswer(inv -> {
                        Thread.sleep(5);
                        return rawConn;
                    })
                    .thenAnswer(inv -> {
                        Thread.sleep(6);
                        throw new SQLTransientConnectionException("timeout");
                    });
            DataSource traced = SqlTracingProxies.wrapNamed(ds, recorder, "orders");

            Connection held = traced.getConnection();
            OpenConnectionLease.Snapshot whileOpen = recorder.openConnectionsSnapshot();
            assertThat(whileOpen.leases()).singleElement().satisfies(lease -> {
                assertThat(lease.dataSource()).isEqualTo("orders");
                assertThat(whileOpen.snapshotNanos() - lease.obtainedNanos()).isNotNegative();
            });

            long reqStart = System.currentTimeMillis();
            try (BootUiCorrelation.Scope ignored =
                    BootUiCorrelation.open(CorrelationContext.forRequest("fedcba9876543210"))) {
                assertThatThrownBy(traced::getConnection).isInstanceOf(SQLTransientConnectionException.class);
            }
            journal.offer(new RuntimeEvent(
                    JournalSource.HTTP,
                    reqStart,
                    25_000_000L,
                    "fedcba9876543210",
                    null,
                    null,
                    "http-1",
                    ThreadKind.WORKER,
                    true,
                    new HttpPayload("GET", "/orders", "/orders", null, 503)));

            held.close();
            assertThat(journal.awaitDrained(Duration.ofSeconds(5))).isTrue();
            assertThat(recorder.openConnectionsSnapshot().leases()).isEmpty();

            JournalAggregates.AggregatesSnapshot snap = aggregates.snapshot();
            // Only the 1 successful checkout counts as a held connection; the failed checkout adds connectionWaitNanos
            // only.
            assertThat(snap.run().events().getOrDefault(JournalSource.CONNECTION, 0L))
                    .isEqualTo(1L);
            JournalAggregates.RouteStats route = snap.routes().stream()
                    .filter(r -> r.route().equals("GET /orders"))
                    .findFirst()
                    .orElseThrow();
            assertThat(route.childCounts().getOrDefault(JournalSource.CONNECTION, 0L))
                    .isZero();
            assertThat(route.connectionWaitNanos()).isGreaterThanOrEqualTo(4_000_000L);

            RequestJournalProfiles profiles = new RequestJournalProfiles(journal, aggregates, 1_000L, 5, panel -> true);
            RequestJournalProfileDto profile = profiles.profile("fedcba9876543210");
            assertThat(profile.timeline())
                    .extracting(RequestTimelineItemDto::label)
                    .contains("Connection checkout failed from orders");
        }
    }

    @Test
    void sanitizesMalformedSqlStateValues() {
        assertThat(ConnectionFailurePayload.sanitizeSqlState("08001")).isEqualTo("08001");
        assertThat(ConnectionFailurePayload.sanitizeSqlState("HY000")).isEqualTo("HY000");
        assertThat(ConnectionFailurePayload.sanitizeSqlState("08")).isEqualTo("08");
        assertThat(ConnectionFailurePayload.sanitizeSqlState("08001;password=secret"))
                .isNull();
        assertThat(ConnectionFailurePayload.sanitizeSqlState("x")).isNull();
        assertThat(ConnectionFailurePayload.sanitizeSqlState(null)).isNull();
    }
}
