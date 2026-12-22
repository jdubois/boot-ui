package io.github.jdubois.bootui.quarkus4.sqltrace;

import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.github.jdubois.bootui.quarkus4.nativeconsole.BootUiNativeActivation;
import io.quarkus.hibernate.orm.PersistenceUnitExtension;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.concurrent.atomic.AtomicBoolean;
import org.hibernate.resource.jdbc.spi.StatementInspector;

/** Preparation-only fallback when BootUI cannot trace the default unit through JDBC. */
@Singleton
@PersistenceUnitExtension
public class BootUiHibernateStatementInspector implements StatementInspector {

    private static final long serialVersionUID = 1L;

    // This identifies the default persistence unit, not necessarily its physical pool.
    private static final String DATA_SOURCE_NAME = "<default>";

    private final transient Instance<SqlTraceRecorder> recorder;
    private final transient AtomicBoolean registered = new AtomicBoolean(false);

    @Inject
    public BootUiHibernateStatementInspector(Instance<SqlTraceRecorder> recorder) {
        this.recorder = recorder;
        if (!BootUiNativeActivation.isNativeInactive() && recorder.isResolvable()) {
            recorder.get()
                    .registerCaptureSource(
                            DATA_SOURCE_NAME,
                            io.github.jdubois.bootui.engine.journal.SqlPayload.Provenance.PREPARATION);
        }
    }

    @Override
    public String inspect(String sql) {
        // A StatementInspector is Serializable (the Hibernate SPI contract) and our collaborators are
        // transient; guard against a deserialized instance with null fields rather than NPE on every
        // subsequent ORM query. Not reachable under the dev/test-only @PersistenceUnitExtension wiring
        // (Quarkus does not serialize the SessionFactory at runtime), but cheap and strictly correct.
        if (BootUiNativeActivation.isNativeInactive() || recorder == null || registered == null || sql == null) {
            return sql;
        }
        SqlTraceRecorder rec = recorder.isResolvable() ? recorder.get() : null;
        if (rec != null && rec.isEnabled() && sql != null) {
            if (registered.compareAndSet(false, true)) {
                rec.registerCaptureSource(
                        DATA_SOURCE_NAME, io.github.jdubois.bootui.engine.journal.SqlPayload.Provenance.PREPARATION);
                rec.registerDataSource(DATA_SOURCE_NAME);
            }
            rec.recordPreparation(sql, DATA_SOURCE_NAME);
        }
        return sql;
    }
}
