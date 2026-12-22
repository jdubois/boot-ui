package io.github.jdubois.bootui.engine.sqltrace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.engine.correlation.BootUiCorrelation;
import io.github.jdubois.bootui.engine.journal.ConnectionPayload;
import io.github.jdubois.bootui.engine.journal.JournalSource;
import io.github.jdubois.bootui.engine.journal.RuntimeEvent;
import io.github.jdubois.bootui.engine.journal.RuntimeEventSink;
import io.github.jdubois.bootui.engine.journal.SqlPayload;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.CapturedStatement;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.Category;
import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder.StatementType;
import io.github.jdubois.bootui.spi.CorrelationContext;
import java.io.Closeable;
import java.lang.reflect.Proxy;
import java.sql.BatchUpdateException;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Verifies the hand-written JDBC tracing proxy intercepts the right calls while
 * delegating everything else. JDBC objects are Mockito mocks so the proxy can be
 * exercised without a live database.
 */
class SqlTracingProxiesTests {

    private SqlTraceRecorder recorder() {
        return new SqlTraceRecorder(true, true, true, false, 100, 100, 2000, 200, 5);
    }

    @Test
    void capturesPreparedQueryWithParametersThreadAndConnectionId() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        String sql = "select * from account where id = ?";
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        try (Connection c = traced.getConnection()) {
            PreparedStatement p = c.prepareStatement(sql);
            p.setLong(1, 42L);
            assertThat(p.executeQuery()).isSameAs(rs);
        }

        assertThat(recorder.recent()).hasSize(1);
        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.sql()).isEqualTo(sql);
        assertThat(entry.statementType()).isEqualTo(StatementType.PREPARED);
        assertThat(entry.executed()).isTrue();
        assertThat(entry.category()).isEqualTo(Category.SELECT);
        assertThat(entry.success()).isTrue();
        assertThat(entry.connectionId()).startsWith("conn-");
        assertThat(entry.thread()).isEqualTo(Thread.currentThread().getName());
        assertThat(entry.parameters()).containsExactly("42");
    }

    @Test
    void publishesEachLogicalConnectionOnceWithItsWaitHoldStatementsAndCheckoutRequest() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(published::add);
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        when(ds.getConnection()).thenAnswer(invocation -> {
            Thread.sleep(5);
            return conn;
        });
        when(conn.prepareStatement("select 1")).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(mock(ResultSet.class));
        DataSource traced = SqlTracingProxies.wrapNamed(ds, recorder, "ordersDataSource");

        Connection connection;
        long before = System.nanoTime();
        try (BootUiCorrelation.Scope ignored =
                BootUiCorrelation.open(CorrelationContext.forRequest("0123456789abcdef"))) {
            connection = traced.getConnection();
            connection.prepareStatement("select 1").executeQuery();
            connection.prepareStatement("select 1").executeQuery();
        }

        connection.close();
        connection.close();

        List<RuntimeEvent> connections = published.stream()
                .filter(event -> event.source() == JournalSource.CONNECTION)
                .toList();
        assertThat(connections).singleElement().satisfies(event -> {
            assertThat(event.requestId()).as("the request that checked it out").isEqualTo("0123456789abcdef");
            assertThat(event.thread()).isEqualTo(Thread.currentThread().getName());
            assertThat(event.durationNanos()).isNotNegative();
            ConnectionPayload payload = (ConnectionPayload) event.payload();
            assertThat(payload.dataSource()).isEqualTo("ordersDataSource");
            assertThat(payload.statements()).isEqualTo(2);
            assertThat(payload.waitNanos()).isGreaterThanOrEqualTo(4_000_000L);
            assertThat(payload.checkoutNanos())
                    .as("the monotonic time it was obtained, after the wait")
                    .isGreaterThanOrEqualTo(before + payload.waitNanos());
        });
        verify(conn, times(2)).close();
    }

    @Test
    void namedSqlEventsKeepTheirPoolEvenWhenConnectionsAreNotRecorded() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(new RuntimeEventSink() {
            @Override
            public boolean offer(RuntimeEvent event) {
                published.add(event);
                return true;
            }

            @Override
            public boolean records(JournalSource source) {
                return source == JournalSource.SQL;
            }
        });
        DataSource ds = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("select 1")).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(rs);
        when(rs.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);

        ResultSet result = SqlTracingProxies.wrapNamed(ds, recorder, "ordersDataSource")
                .getConnection()
                .prepareStatement("select 1")
                .executeQuery();
        assertThat(result.next()).isFalse();

        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.source()).isEqualTo(JournalSource.SQL);
            assertThat(((SqlPayload) event.payload()).dataSource()).isEqualTo("ordersDataSource");
            assertThat(((SqlPayload) event.payload()).executed()).isTrue();
        });
    }

    @Test
    void keepsFollowingConnectionsForTheJournalWhileThePanelIsPaused() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(published::add);
        recorder.setRecording(false);
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenReturn(mock(Connection.class));

        SqlTracingProxies.wrap(ds, recorder).getConnection().close();

        assertThat(recorder.recent()).isEmpty();
        assertThat(published).singleElement().extracting(RuntimeEvent::source).isEqualTo(JournalSource.CONNECTION);
    }

    @Test
    void followsNoConnectionWhenTheJournalDoesNotRecordConnections() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        when(ds.getConnection()).thenReturn(mock(Connection.class));

        SqlTracingProxies.wrap(ds, recorder).getConnection().close();

        assertThat(recorder.checkoutConnection("primary", 0)).isNull();
    }

    @Test
    void capturesUpdateCountAndCategory() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("update account set name = ?")).thenReturn(ps);
        when(ps.executeUpdate()).thenReturn(3);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        PreparedStatement p = traced.getConnection().prepareStatement("update account set name = ?");
        p.setString(1, "alice");
        assertThat(p.executeUpdate()).isEqualTo(3);

        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.category()).isEqualTo(Category.UPDATE);
        assertThat(entry.affectedRows()).isEqualTo(3L);
        assertThat(entry.parameters()).containsExactly("'alice'");
    }

    @Test
    void publishesExactUpdateAndBatchCountsButLeavesSentinelsAndDdlUnknown() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement update = mock(PreparedStatement.class);
        PreparedStatement batch = mock(PreparedStatement.class);
        Statement ddl = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("update account set active = ?")).thenReturn(update);
        when(conn.prepareStatement("insert into account values (?)")).thenReturn(batch);
        when(conn.createStatement()).thenReturn(ddl);
        when(update.executeUpdate()).thenReturn(0);
        when(batch.executeBatch()).thenReturn(new int[] {2, 3});
        when(batch.executeLargeBatch()).thenReturn(new long[] {Long.MAX_VALUE, 1});
        when(ddl.executeUpdate("create table audit_log (id bigint)")).thenReturn(0);

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        connection.prepareStatement("update account set active = ?").executeUpdate();
        connection.prepareStatement("insert into account values (?)").executeBatch();
        connection.prepareStatement("insert into account values (?)").executeLargeBatch();
        connection.createStatement().executeUpdate("create table audit_log (id bigint)");

        assertThat(published)
                .extracting(event -> ((SqlPayload) event.payload()).rowCount())
                .containsExactly(0L, 5L, null, null);
    }

    @Test
    void executeKeepsSentinelAndUnsupportedLargeCountsUnknownWithoutFailing() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement sentinel = mock(Statement.class);
        Statement fallback = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(sentinel, fallback);
        when(sentinel.execute("update account set active = false")).thenReturn(false);
        when(sentinel.getLargeUpdateCount()).thenReturn(-1L);
        when(fallback.execute("update account set active = true")).thenReturn(false);
        when(fallback.getLargeUpdateCount()).thenThrow(new UnsupportedOperationException());
        when(fallback.getUpdateCount()).thenReturn(4);

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        assertThat(connection.createStatement().execute("update account set active = false"))
                .isFalse();
        assertThat(connection.createStatement().execute("update account set active = true"))
                .isFalse();

        assertThat(sqlPayloads(published)).extracting(SqlPayload::rowCount).containsExactly(null, 4L);
        assertThat(sqlPayloads(published)).extracting(SqlPayload::failed).containsExactly(false, false);
    }

    @Test
    void ddlAndScrollableResultSetsNeverPublishExactRowCounts() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement ddl = mock(Statement.class);
        PreparedStatement scrollable = mock(PreparedStatement.class);
        PreparedStatement unsupported = mock(PreparedStatement.class);
        ResultSet ddlResult = mock(ResultSet.class);
        ResultSet scrollableResult = mock(ResultSet.class);
        ResultSet unsupportedResult = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(ddl);
        when(conn.prepareStatement(
                        "select id from account", ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY))
                .thenReturn(scrollable);
        when(conn.prepareStatement("select id from unsupported")).thenReturn(unsupported);
        when(ddl.execute("create table audit_log (id bigint)")).thenReturn(true);
        when(ddl.getResultSet()).thenReturn(ddlResult);
        when(ddlResult.next()).thenReturn(false);
        when(scrollable.executeQuery()).thenReturn(scrollableResult);
        when(scrollableResult.getType()).thenReturn(ResultSet.TYPE_SCROLL_INSENSITIVE);
        when(scrollableResult.next()).thenReturn(true, false);
        when(unsupported.executeQuery()).thenReturn(unsupportedResult);
        when(unsupportedResult.getType()).thenThrow(new SQLFeatureNotSupportedException());
        when(unsupportedResult.next()).thenReturn(false);

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        Statement ddlStatement = connection.createStatement();
        assertThat(ddlStatement.execute("create table audit_log (id bigint)")).isTrue();
        while (ddlStatement.getResultSet().next()) {
            // Exhaustion does not make a DDL result's row count meaningful.
        }
        ddlStatement.close();
        ResultSet cursor = connection
                .prepareStatement(
                        "select id from account", ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY)
                .executeQuery();
        while (cursor.next()) {
            // Scrollable results can be repositioned, so traversal cannot prove an exact total.
        }
        cursor.close();
        connection.prepareStatement("select id from unsupported").executeQuery().close();

        assertThat(sqlPayloads(published)).extracting(SqlPayload::rowCount).containsExactly(null, null, null);
    }

    @Test
    void plainStatementBatchWithDdlBeyondThePreviewRemainsUnknown() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[] {1, 0}, new int[] {1, 1, 1, 1, 1, 0, 1});

        Statement batch = SqlTracingProxies.wrap(ds, recorder).getConnection().createStatement();
        batch.addBatch("insert into account values (1)");
        batch.addBatch("create table audit_log (id bigint)");
        batch.executeBatch();
        for (int i = 0; i < 6; i++) {
            batch.addBatch("insert into account values (" + i + ")");
        }
        batch.addBatch("create table audit_log (id bigint)");
        batch.executeBatch();

        assertThat(sqlPayloads(published)).extracting(SqlPayload::rowCount).containsExactly(null, null);
    }

    @Test
    void publishesQueryCountOnlyAfterForwardTraversalIsExhausted() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("select id from account")).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(rs.next()).thenReturn(true, true, false);

        PreparedStatement statement =
                SqlTracingProxies.wrap(ds, recorder).getConnection().prepareStatement("select id from account");
        ResultSet result = statement.executeQuery();

        assertThat(result).isNotSameAs(rs);
        assertThat(result.getStatement()).isSameAs(statement);
        assertThat(sqlPayloads(published)).isEmpty();
        int rows = 0;
        while (result.next()) {
            rows++;
        }

        assertThat(rows).isEqualTo(2);
        assertThat(sqlPayloads(published))
                .singleElement()
                .extracting(SqlPayload::rowCount)
                .isEqualTo(2L);
    }

    @Test
    void publishesUnknownForAnEarlyCloseOrUnsupportedCursorMovement() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement earlyStatement = mock(PreparedStatement.class);
        PreparedStatement movedStatement = mock(PreparedStatement.class);
        ResultSet earlyResult = mock(ResultSet.class);
        ResultSet movedResult = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("select id from early")).thenReturn(earlyStatement);
        when(conn.prepareStatement("select id from moved")).thenReturn(movedStatement);
        when(earlyStatement.executeQuery()).thenReturn(earlyResult);
        when(movedStatement.executeQuery()).thenReturn(movedResult);
        when(earlyResult.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(movedResult.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(earlyResult.next()).thenReturn(true);
        when(movedResult.next()).thenReturn(true, false);

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        connection.prepareStatement("select id from early").executeQuery().close();
        ResultSet moved = connection.prepareStatement("select id from moved").executeQuery();
        moved.beforeFirst();
        while (moved.next()) {
            // Exhausting after a cursor repositioning cannot establish an exact forward-traversal count.
        }

        assertThat(sqlPayloads(published)).extracting(SqlPayload::rowCount).containsExactly(null, null);
    }

    @Test
    void connectionCommitEndsAnIncompleteResultSetWithUnknownCount() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("select id from account")).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(rs.next()).thenReturn(true);

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        ResultSet result = connection.prepareStatement("select id from account").executeQuery();
        assertThat(result.next()).isTrue();
        connection.commit();

        assertThat(sqlPayloads(published))
                .singleElement()
                .extracting(SqlPayload::rowCount)
                .isNull();
    }

    @Test
    void executeResultSetPublishesAfterStatementCloseAndKeepsItsCount() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement target = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(target);
        when(target.execute("select id from account")).thenReturn(true);
        when(target.getResultSet()).thenReturn(rs);
        when(rs.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(rs.next()).thenReturn(false);

        Statement statement =
                SqlTracingProxies.wrap(ds, recorder).getConnection().createStatement();
        assertThat(statement.execute("select id from account")).isTrue();
        ResultSet result = statement.getResultSet();
        assertThat(result.next()).isFalse();
        assertThat(sqlPayloads(published)).isEmpty();
        statement.close();

        assertThat(sqlPayloads(published))
                .singleElement()
                .extracting(SqlPayload::rowCount)
                .isEqualTo(0L);
    }

    @Test
    void reexecutionKeepsAnExhaustedExecuteResultCount() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(published));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement target = mock(Statement.class);
        ResultSet first = mock(ResultSet.class);
        ResultSet second = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(target);
        when(target.execute("select id from account")).thenReturn(true);
        when(target.getResultSet()).thenReturn(first, second);
        when(first.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(second.getType()).thenReturn(ResultSet.TYPE_FORWARD_ONLY);
        when(first.next()).thenReturn(true, true, false);
        when(second.next()).thenReturn(false);

        Statement statement =
                SqlTracingProxies.wrap(ds, recorder).getConnection().createStatement();
        assertThat(statement.execute("select id from account")).isTrue();
        ResultSet firstResult = statement.getResultSet();
        while (firstResult.next()) {
            // The first result is fully traversed before the statement is reused.
        }
        assertThat(statement.execute("select id from account")).isTrue();
        ResultSet secondResult = statement.getResultSet();
        assertThat(secondResult.next()).isFalse();
        statement.close();

        assertThat(sqlPayloads(published)).extracting(SqlPayload::rowCount).containsExactly(2L, 0L);
    }

    @Test
    void deferredQueryIsNotPublishedIntoAReplacementSink() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> original = new ArrayList<>();
        List<RuntimeEvent> replacement = new ArrayList<>();
        recorder.setRuntimeEventSink(sqlSink(original));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("select id from account")).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);

        ResultSet result = SqlTracingProxies.wrap(ds, recorder)
                .getConnection()
                .prepareStatement("select id from account")
                .executeQuery();
        recorder.setRuntimeEventSink(sqlSink(replacement));
        assertThat(result.next()).isFalse();

        assertThat(sqlPayloads(original)).isEmpty();
        assertThat(sqlPayloads(replacement)).isEmpty();
    }

    @Test
    void capturesPlainStatementAndClassifiesByKeyword() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(stmt);
        when(stmt.execute("/* hint */ SELECT 1")).thenReturn(true);
        when(stmt.executeQuery("SELECT 1")).thenReturn(rs);
        when(stmt.executeUpdate("delete from account")).thenReturn(2);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        Statement s = traced.getConnection().createStatement();
        s.executeQuery("SELECT 1");
        s.execute("/* hint */ SELECT 1");
        s.executeUpdate("delete from account");

        assertThat(recorder.recent())
                .extracting(CapturedStatement::statementType)
                .containsOnly(StatementType.STATEMENT);
        assertThat(recorder.recent())
                .extracting(CapturedStatement::category)
                .containsExactly(Category.DELETE, Category.SELECT, Category.SELECT);
    }

    @Test
    void capturesBatchSizeCategoryAndSummedRows() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("insert into account(name) values (?)")).thenReturn(ps);
        when(ps.executeBatch()).thenReturn(new int[] {1, 1, 1});

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        PreparedStatement p = traced.getConnection().prepareStatement("insert into account(name) values (?)");
        p.setString(1, "a");
        p.addBatch();
        p.setString(1, "b");
        p.addBatch();
        p.executeBatch();

        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.category()).isEqualTo(Category.INSERT);
        assertThat(entry.batchSize()).isEqualTo(2);
        assertThat(entry.affectedRows()).isEqualTo(3L);
        assertThat(entry.parameters()).containsExactly("batch 1: ['a']", "batch 2: ['b']");
    }

    @Test
    void publishesTheBatchSizeOfEachExecutionToTheJournalApartFromThePanels() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> published = new ArrayList<>();
        recorder.setRuntimeEventSink(published::add);
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        Statement stmt = mock(Statement.class);
        String insert = "insert into account(name) values (?)";
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(insert)).thenReturn(ps);
        when(conn.createStatement()).thenReturn(stmt);
        when(ps.executeUpdate()).thenReturn(1);
        when(ps.executeBatch()).thenReturn(new int[] {1, 1, 1});
        when(stmt.executeBatch()).thenReturn(new int[] {1});
        when(stmt.executeLargeBatch()).thenReturn(new long[] {1L, 1L, 1L});

        Connection connection = SqlTracingProxies.wrap(ds, recorder).getConnection();
        PreparedStatement p = connection.prepareStatement(insert);
        p.setString(1, "single");
        p.executeUpdate();
        for (int i = 0; i < 3; i++) {
            p.setString(1, "batched");
            p.addBatch();
        }
        p.executeBatch();
        p.setString(1, "one");
        p.addBatch();
        p.executeBatch();
        // A batch whose size was never tracked is unknown, never an ordinary execution.
        p.executeBatch();
        Statement s = connection.createStatement();
        s.addBatch("delete from account where id = 1");
        s.addBatch("delete from account where id = 2");
        s.executeBatch();
        s.addBatch("delete from account where id = 3");
        s.addBatch("delete from account where id = 4");
        s.addBatch("delete from account where id = 5");
        s.executeLargeBatch();

        assertThat(published)
                .filteredOn(event -> event.source() == JournalSource.SQL)
                .extracting(event -> ((SqlPayload) event.payload()).batchSize())
                .containsExactly(1, 3, 1, 0, 2, 3);
        assertThat(recorder.recent())
                .extracting(CapturedStatement::batchSize)
                .as("the panel keeps its own count, zero for an ordinary execution")
                .containsExactly(3, 2, 0, 1, 3, 0);
    }

    @Test
    void keepsPreparedBatchStateAndRenderedParameterPreviewBounded() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        String sql = "insert into account values (?, ?, ?, ?, ?, ?, ?)";
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeBatch()).thenReturn(new int[0]);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        PreparedStatement p = traced.getConnection().prepareStatement(sql);
        String oversizedParameter = "x".repeat(SqlTracingProxies.MAX_BATCH_PARAMETER_PREVIEW_CHARS * 8);
        int batchSize = 10_000;
        for (int i = 0; i < batchSize; i++) {
            p.setString(1, oversizedParameter);
            for (int parameter = 2; parameter <= 7; parameter++) {
                p.setInt(parameter, parameter);
            }
            p.addBatch();
        }

        assertThat(proxyHandlerField(p, "batchSize")).isEqualTo(batchSize);
        assertThat((List<?>) proxyHandlerField(p, "batchParameterPreviews"))
                .hasSize(SqlTracingProxies.MAX_BATCH_PREVIEW_ITEMS);

        p.executeBatch();

        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.batchSize()).isEqualTo(batchSize);
        assertThat(entry.parameters())
                .hasSize(SqlTracingProxies.MAX_BATCH_PREVIEW_ITEMS + 1)
                .endsWith("… (+9995 more parameter sets)");
        assertThat(entry.parameters().subList(0, SqlTracingProxies.MAX_BATCH_PREVIEW_ITEMS))
                .allSatisfy(preview -> assertThat(preview)
                        .contains("…, 2, 3, 4, 5, … (+2 more values)]")
                        .hasSizeLessThan(200));
        assertThat(recorder.report(false).entries().get(0).parameters()).isEmpty();
        assertThat(proxyHandlerField(p, "batchSize")).isEqualTo(0);
        assertThat((List<?>) proxyHandlerField(p, "batchParameterPreviews")).isEmpty();
    }

    @Test
    void keepsSmallPlainBatchSqlUseful() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[] {1, 2});

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        Statement s = traced.getConnection().createStatement();
        s.addBatch("insert into account(name) values ('alice')");
        s.addBatch("update account set active = true");
        s.executeBatch();

        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.batchSize()).isEqualTo(2);
        assertThat(entry.sql())
                .isEqualTo("insert into account(name) values ('alice');\nupdate account set active = true");
        assertThat(entry.category()).isEqualTo(Category.INSERT);
    }

    @Test
    void keepsPlainBatchStateAndRenderedSqlPreviewBounded() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement statement = mock(Statement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.createStatement()).thenReturn(statement);
        when(statement.executeBatch()).thenReturn(new int[0]);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        Statement s = traced.getConnection().createStatement();
        String oversizedSql = "insert into audit_log(payload) values ('"
                + "x".repeat(SqlTracingProxies.MAX_BATCH_SQL_PREVIEW_CHARS * 8)
                + "')";
        int batchSize = 10_000;
        for (int i = 0; i < batchSize; i++) {
            s.addBatch(oversizedSql);
        }

        assertThat(proxyHandlerField(s, "batchSize")).isEqualTo(batchSize);
        assertThat((List<?>) proxyHandlerField(s, "batchSqlPreviews"))
                .hasSize(SqlTracingProxies.MAX_BATCH_PREVIEW_ITEMS)
                .allSatisfy(sql -> assertThat((String) sql)
                        .hasSize(SqlTracingProxies.MAX_BATCH_SQL_PREVIEW_CHARS + 1)
                        .endsWith("…"));

        s.executeBatch();

        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.batchSize()).isEqualTo(batchSize);
        assertThat(entry.sql()).endsWith("-- … (+9995 more statements)").doesNotContain(oversizedSql);
        assertThat(entry.sql().length()).isLessThan(1_500);
        assertThat(proxyHandlerField(s, "batchSize")).isEqualTo(0);
        assertThat((List<?>) proxyHandlerField(s, "batchSqlPreviews")).isEmpty();
    }

    @Test
    void recordsFailuresAndRethrows() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("update account set name = ?")).thenReturn(ps);
        when(ps.executeUpdate()).thenThrow(new SQLException("duplicate key", "23505"));

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        PreparedStatement p = traced.getConnection().prepareStatement("update account set name = ?");

        assertThatThrownBy(p::executeUpdate).isInstanceOf(SQLException.class).hasMessage("duplicate key");
        CapturedStatement entry = recorder.recent().get(0);
        assertThat(entry.success()).isFalse();
        assertThat(entry.errorMessage()).isEqualTo("java.sql.SQLException (SQLState 23505)");
    }

    @Test
    void driverMessagesCannotReintroduceHiddenParametersInFailedBatches() throws Exception {
        for (boolean capture : List.of(false, true)) {
            var recorder = new SqlTraceRecorder(true, true, capture, false, 10, 100, 2000, 200, 5);
            DataSource ds = mock(DataSource.class);
            Connection connection = mock(Connection.class);
            PreparedStatement driver = mock(PreparedStatement.class);
            String sql = "insert into account(name) values (?)";
            var failure = new BatchUpdateException("Batch entry 0: values ('private-name')", "23505", new int[0]);
            when(ds.getConnection()).thenReturn(connection);
            when(connection.prepareStatement(sql)).thenReturn(driver);
            when(driver.executeBatch()).thenThrow(failure);

            var statement = SqlTracingProxies.wrap(ds, recorder).getConnection().prepareStatement(sql);
            statement.setString(1, "private-name");
            statement.addBatch();
            assertThatThrownBy(statement::executeBatch).isSameAs(failure);
            assertThat(recorder.recent().get(0).errorMessage())
                    .isEqualTo("java.sql.BatchUpdateException (SQLState 23505)");
            assertThat(recorder.report(false).toString()).doesNotContain("private-name");
        }
    }

    @Test
    void delegatesUnwrapToTargetAndAvoidsDoubleWrapping() throws Exception {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);
        when(ds.unwrap(DataSource.class)).thenReturn(ds);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        assertThat(traced).isInstanceOf(SqlTracedDataSource.class);
        assertThat(traced.unwrap(DataSource.class)).isSameAs(ds);
        // Wrapping an already-traced data source returns it unchanged.
        assertThat(SqlTracingProxies.wrap(traced, recorder)).isSameAs(traced);
    }

    @Test
    void usesFixedRegistrableInterfaceSetsForEveryProxy() throws Exception {
        SqlTraceRecorder recorder = recorder();
        recorder.setRuntimeEventSink(sqlSink(new ArrayList<>()));
        DataSource ds = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        CallableStatement cs = mock(CallableStatement.class);
        Statement stmt = mock(Statement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ds.getConnection()).thenReturn(conn);
        when(conn.prepareStatement("select 1")).thenReturn(ps);
        when(conn.prepareCall("{call p()}")).thenReturn(cs);
        when(conn.createStatement()).thenReturn(stmt);
        when(ps.executeQuery()).thenReturn(rs);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        Connection c = traced.getConnection();

        // The proxy interface sets must match SqlTraceRuntimeHints exactly (order included), otherwise the
        // proxies created at runtime would not match the JDK proxies registered for the native image.
        assertThat(traced.getClass().getInterfaces()).containsExactly(SqlTracingProxies.DATA_SOURCE_INTERFACES);
        assertThat(c.getClass().getInterfaces()).containsExactly(SqlTracingProxies.CONNECTION_INTERFACES);
        assertThat(c.prepareStatement("select 1").getClass().getInterfaces())
                .containsExactly(SqlTracingProxies.PREPARED_STATEMENT_INTERFACES);
        assertThat(c.prepareCall("{call p()}").getClass().getInterfaces())
                .containsExactly(SqlTracingProxies.CALLABLE_STATEMENT_INTERFACES);
        assertThat(c.createStatement().getClass().getInterfaces())
                .containsExactly(SqlTracingProxies.STATEMENT_INTERFACES);
        ResultSet result = c.prepareStatement("select 1").executeQuery();
        assertThat(result.getClass().getInterfaces()).containsExactly(SqlTracingProxies.resultSetInterfaces());
    }

    private static RuntimeEventSink sqlSink(List<RuntimeEvent> published) {
        return new RuntimeEventSink() {
            @Override
            public boolean offer(RuntimeEvent event) {
                if (event.source() == JournalSource.SQL) {
                    published.add(event);
                }
                return true;
            }

            @Override
            public boolean records(JournalSource source) {
                return source == JournalSource.SQL;
            }
        };
    }

    private static List<SqlPayload> sqlPayloads(List<RuntimeEvent> events) {
        return events.stream()
                .filter(event -> event.source() == JournalSource.SQL)
                .map(event -> (SqlPayload) event.payload())
                .toList();
    }

    @Test
    void closeIsNoOpWhenTargetDataSourceIsNotCloseable() {
        SqlTraceRecorder recorder = recorder();
        DataSource ds = mock(DataSource.class);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);

        // The proxy advertises AutoCloseable for Spring's destroy-method inference; closing it must not fail
        // even though the underlying DataSource mock is not AutoCloseable.
        assertThat(traced).isInstanceOf(AutoCloseable.class);
        assertThatNoCloseFailure((AutoCloseable) traced);
    }

    @Test
    void closeIsDelegatedWhenTargetDataSourceIsCloseable() throws Exception {
        SqlTraceRecorder recorder = recorder();
        CloseableDataSource ds = mock(CloseableDataSource.class);

        DataSource traced = SqlTracingProxies.wrap(ds, recorder);
        ((AutoCloseable) traced).close();

        verify(ds).close();
    }

    @Test
    void wrapsDataSourceWhoseClassLoaderCannotSeeBootUiMarker() throws Exception {
        SqlTraceRecorder recorder = recorder();
        // Reproduces Spring Boot DevTools: the data source class is loaded by a parent loader (its
        // driver/pool jar) that cannot see SqlTracedDataSource, which lives in the child RestartClassLoader
        // alongside BootUI's classes. Building the proxy with the data source's own loader used to fail with
        // "SqlTracedDataSource ... is not visible from class loader" because that interface was invisible.
        DataSource isolated = newDataSourceWithoutBootUiVisibility();
        assertThat(loaderSees(isolated.getClass().getClassLoader(), SqlTracedDataSource.class.getName()))
                .isFalse();

        DataSource traced = SqlTracingProxies.wrap(isolated, recorder);

        assertThat(traced).isInstanceOf(SqlTracedDataSource.class);
        assertThat(traced.getConnection()).isNull();
    }

    private static DataSource newDataSourceWithoutBootUiVisibility() throws Exception {
        ClassLoader isolated = new BootUiBlindClassLoader();
        Class<?> type = Class.forName(IsolatedTestDataSource.class.getName(), true, isolated);
        assertThat(type.getClassLoader()).isSameAs(isolated);
        return (DataSource) type.getDeclaredConstructor().newInstance();
    }

    @Test
    void unwrapsAndRewrapsAForeignClassLoaderTracedProxy() throws Exception {
        SqlTraceRecorder recorder = recorder();
        // Reproduces a DataSource preserved across a Spring Boot DevTools restart (e.g. via @RestartScope):
        // it is already a BootUI tracing proxy, but built by the *previous* RestartClassLoader, so its
        // SqlTracedDataSource marker is a different Class than this loader's and instanceof misses it.
        DataSource realPool = mock(DataSource.class);
        Connection conn = mock(Connection.class);
        Statement st = mock(Statement.class);
        when(realPool.getConnection()).thenReturn(conn);
        when(realPool.unwrap(DataSource.class)).thenReturn(realPool);
        when(conn.createStatement()).thenReturn(st);
        when(st.execute("select 1")).thenReturn(true);

        DataSource foreign = newForeignTracedProxy(realPool);
        assertThat(foreign).isNotInstanceOf(SqlTracedDataSource.class);

        DataSource traced = SqlTracingProxies.wrap(foreign, recorder);

        // Re-wrapped with THIS loader's marker (so it is recognised next time), over the real pool rather
        // than nested over the stale foreign proxy — which would double-count and pin the old class loader.
        assertThat(traced).isInstanceOf(SqlTracedDataSource.class);
        assertThat(proxyTarget(traced)).isSameAs(realPool);

        // And it still traces: a statement executed through it is recorded exactly once.
        try (Connection c = traced.getConnection()) {
            c.createStatement().execute("select 1");
        }
        assertThat(recorder.recent()).hasSize(1);
    }

    @Test
    void stampsReleaseBeforeUnderlyingPoolHandsConnectionToNextBorrower() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> connectionEvents = java.util.Collections.synchronizedList(new ArrayList<>());
        recorder.setRuntimeEventSink(new RuntimeEventSink() {
            @Override
            public boolean offer(RuntimeEvent event) {
                if (event.source() == JournalSource.CONNECTION) {
                    connectionEvents.add(event);
                }
                return true;
            }

            @Override
            public boolean records(JournalSource source) {
                return source == JournalSource.CONNECTION;
            }
        });

        // Single-slot blocking pool where Connection.close() hands the slot to a parked borrower and pauses 10 ms
        // BEFORE returning to the caller, reproducing HikariCP ConcurrentBag handoff inside delegate.close().
        java.util.concurrent.ArrayBlockingQueue<Object> singleSlot = new java.util.concurrent.ArrayBlockingQueue<>(1);
        singleSlot.add(new Object());
        DataSource singleConnectionPool = (DataSource) Proxy.newProxyInstance(
                SqlTracingProxiesTests.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        Object token = singleSlot.take();
                        return Proxy.newProxyInstance(
                                SqlTracingProxiesTests.class.getClassLoader(),
                                new Class<?>[] {Connection.class},
                                (cProxy, cMethod, cArgs) -> {
                                    if ("close".equals(cMethod.getName()) && cMethod.getParameterCount() == 0) {
                                        singleSlot.put(token);
                                        Thread.sleep(10L);
                                        return null;
                                    }
                                    if (cMethod.getDeclaringClass() == Object.class) {
                                        return "PooledConn";
                                    }
                                    return null;
                                });
                    }
                    return null;
                });

        DataSource traced = SqlTracingProxies.wrapNamed(singleConnectionPool, recorder, "singleSlotPool");
        Connection first = traced.getConnection();
        java.util.concurrent.CountDownLatch waiterStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CompletableFuture<Void> secondBorrower =
                java.util.concurrent.CompletableFuture.runAsync(() -> {
                    waiterStarted.countDown();
                    try (Connection second = traced.getConnection()) {
                        assertThat(recorder.openConnectionsSnapshot().leases()).hasSize(1);
                    } catch (SQLException ex) {
                        throw new RuntimeException(ex);
                    }
                });

        waiterStarted.await();
        Thread.sleep(5L);
        first.close();
        secondBorrower.join();

        assertThat(connectionEvents).hasSize(2);
        RuntimeEvent firstEvent = connectionEvents.stream()
                .min(java.util.Comparator.comparingLong(e -> ((ConnectionPayload) e.payload()).checkoutNanos()))
                .orElseThrow();
        RuntimeEvent secondEvent = connectionEvents.stream()
                .max(java.util.Comparator.comparingLong(e -> ((ConnectionPayload) e.payload()).checkoutNanos()))
                .orElseThrow();
        long firstEnd = ((ConnectionPayload) firstEvent.payload()).checkoutNanos() + firstEvent.durationNanos();
        long secondStart = ((ConnectionPayload) secondEvent.payload()).checkoutNanos();
        assertThat(firstEnd).isLessThanOrEqualTo(secondStart);
    }

    @Test
    void concurrentClosePreservesEarliestCloseTimestampAndDoesNotCountClosingCheckoutAsUnclosedLeak() throws Exception {
        SqlTraceRecorder recorder = recorder();
        List<RuntimeEvent> connectionEvents = java.util.Collections.synchronizedList(new ArrayList<>());
        recorder.setRuntimeEventSink(new RuntimeEventSink() {
            @Override
            public boolean offer(RuntimeEvent event) {
                if (event.source() == JournalSource.CONNECTION) {
                    connectionEvents.add(event);
                }
                return true;
            }

            @Override
            public boolean records(JournalSource source) {
                return source == JournalSource.CONNECTION;
            }
        });

        java.util.concurrent.CountDownLatch insideFirstClose = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseFirstClose = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean firstEntered = new java.util.concurrent.atomic.AtomicBoolean();

        DataSource ds = (DataSource) Proxy.newProxyInstance(
                SqlTracingProxiesTests.class.getClassLoader(),
                new Class<?>[] {DataSource.class},
                (proxy, method, args) -> {
                    if ("getConnection".equals(method.getName())) {
                        return Proxy.newProxyInstance(
                                SqlTracingProxiesTests.class.getClassLoader(),
                                new Class<?>[] {Connection.class},
                                (cProxy, cMethod, cArgs) -> {
                                    if ("close".equals(cMethod.getName()) && cMethod.getParameterCount() == 0) {
                                        if (firstEntered.compareAndSet(false, true)) {
                                            insideFirstClose.countDown();
                                            releaseFirstClose.await(5, java.util.concurrent.TimeUnit.SECONDS);
                                        }
                                        return null;
                                    }
                                    return null;
                                });
                    }
                    return null;
                });

        DataSource traced = SqlTracingProxies.wrapNamed(ds, recorder, "concurrentClosePool");
        Connection conn = traced.getConnection();

        java.util.concurrent.CompletableFuture<Void> closerA = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                conn.close();
            } catch (SQLException ex) {
                throw new RuntimeException(ex);
            }
        });

        assertThat(insideFirstClose.await(5, java.util.concurrent.TimeUnit.SECONDS))
                .isTrue();
        long afterFirstCloseEnteredNanos = System.nanoTime();
        Thread.sleep(20L);
        // Second caller finishes close() immediately while closerA is still parked inside delegate.close().
        conn.close();
        releaseFirstClose.countDown();
        closerA.join();

        assertThat(connectionEvents).hasSize(1);
        RuntimeEvent event = connectionEvents.get(0);
        long recordedEnd = ((ConnectionPayload) event.payload()).checkoutNanos() + event.durationNanos();
        assertThat(recordedEnd).isLessThanOrEqualTo(afterFirstCloseEnteredNanos);

        // Verify a closing checkout whose proxy reference is cleared before release() is never counted as leaked.
        ConnectionCheckout closingCheckout = recorder.checkoutConnection("closingGcPool", 1_000L);
        Object ephemeralHandle = new Object();
        recorder.trackOpenCheckout(closingCheckout, ephemeralHandle);
        closingCheckout.beginClose(System.nanoTime());
        ephemeralHandle = null;
        for (int attempt = 0; attempt < 5; attempt++) {
            System.gc();
            Thread.sleep(5L);
        }
        assertThat(recorder.openConnectionsSnapshot().collectedUnclosed()).isZero();
    }

    private static DataSource newForeignTracedProxy(DataSource realTarget) throws Exception {
        ForeignMarkerClassLoader loader = new ForeignMarkerClassLoader();
        Class<?> foreignMarker = Class.forName(SqlTracedDataSource.class.getName(), true, loader);
        assertThat(foreignMarker).isNotSameAs(SqlTracedDataSource.class);
        Class<?>[] interfaces = {DataSource.class, foreignMarker};
        return (DataSource) Proxy.newProxyInstance(loader, interfaces, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == (args == null ? null : args[0]);
                    case "toString" -> "ForeignTracedProxy";
                    default -> null;
                };
            }
            return method.invoke(realTarget, args);
        });
    }

    private static Object proxyTarget(Object proxy) throws Exception {
        return proxyHandlerField(proxy, "target");
    }

    private static Object proxyHandlerField(Object proxy, String fieldName) throws Exception {
        Object handler = Proxy.getInvocationHandler(proxy);
        for (Class<?> type = handler.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field.get(handler);
            } catch (NoSuchFieldException ignored) {
                // Walk up to the handler superclass that declares the field.
            }
        }
        throw new NoSuchFieldException(fieldName);
    }

    private static boolean loaderSees(ClassLoader loader, String className) {
        try {
            Class.forName(className, false, loader);
            return true;
        } catch (ClassNotFoundException ex) {
            return false;
        }
    }

    private static void assertThatNoCloseFailure(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ex) {
            throw new AssertionError("close() on a non-closeable traced DataSource must be a no-op", ex);
        }
    }

    /** A {@link DataSource} that is also {@link Closeable}, like Hikari's pool, for the delegation test. */
    private interface CloseableDataSource extends DataSource, Closeable {}

    /**
     * Loads {@link IsolatedTestDataSource} itself (defining it from the test classpath bytes) while
     * delegating only to the JDK platform loader, so the resulting data source class cannot see any BootUI
     * type. This mirrors how DevTools keeps third-party jars in the base loader, separate from BootUI's
     * classes in the child {@code RestartClassLoader}.
     */
    private static final class BootUiBlindClassLoader extends ClassLoader {

        private final ClassLoader source = SqlTracingProxiesTests.class.getClassLoader();

        BootUiBlindClassLoader() {
            super(ClassLoader.getPlatformClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(IsolatedTestDataSource.class.getName())) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        loaded = defineFromSource(name);
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }

        private Class<?> defineFromSource(String name) throws ClassNotFoundException {
            String resource = name.replace('.', '/') + ".class";
            try (java.io.InputStream in = source.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (java.io.IOException ex) {
                throw new ClassNotFoundException(name, ex);
            }
        }
    }

    /**
     * Defines its own copy of {@link SqlTracedDataSource} from the test classpath bytes while delegating
     * everything else (including {@link DataSource}) to the test class loader. The locally-defined marker is
     * a distinct {@link Class} with the same name, so a proxy built against it mimics a tracing proxy left
     * behind by a previous DevTools {@code RestartClassLoader}.
     */
    private static final class ForeignMarkerClassLoader extends ClassLoader {

        private final ClassLoader source = SqlTracingProxiesTests.class.getClassLoader();

        ForeignMarkerClassLoader() {
            super(SqlTracingProxiesTests.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(SqlTracedDataSource.class.getName())) {
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        loaded = defineFromSource(name);
                    }
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
            }
            return super.loadClass(name, resolve);
        }

        private Class<?> defineFromSource(String name) throws ClassNotFoundException {
            String resource = name.replace('.', '/') + ".class";
            try (java.io.InputStream in = source.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                byte[] bytes = in.readAllBytes();
                return defineClass(name, bytes, 0, bytes.length);
            } catch (java.io.IOException ex) {
                throw new ClassNotFoundException(name, ex);
            }
        }
    }
}
