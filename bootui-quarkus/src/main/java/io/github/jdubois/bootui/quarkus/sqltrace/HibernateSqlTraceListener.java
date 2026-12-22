package io.github.jdubois.bootui.quarkus.sqltrace;

import io.github.jdubois.bootui.engine.sqltrace.SqlTraceRecorder;
import io.quarkus.agroal.runtime.AgroalDataSourceUtil;
import io.quarkus.arc.Arc;
import io.quarkus.datasource.common.runtime.DataSourceUtil;
import io.quarkus.hibernate.orm.runtime.integration.HibernateOrmIntegrationRuntimeInitListener;
import java.util.function.BiConsumer;
import org.hibernate.cfg.JdbcSettings;

/** Supply the same Agroal pool Quarkus selected, with BootUI's JDBC callbacks, before provider creation. */
public final class HibernateSqlTraceListener implements HibernateOrmIntegrationRuntimeInitListener {
    public static boolean customConnection(String key) {
        return key.startsWith("hibernate.connection.")
                || key.startsWith("jakarta.persistence.jdbc.")
                || key.startsWith("javax.persistence.jdbc.")
                || key.endsWith("DataSource")
                || key.equals("hibernate.multi_tenant_connection_provider");
    }

    @Override
    public void contributeRuntimeProperties(BiConsumer<String, Object> properties) {
        SqlTraceRecorder recorder =
                Arc.container().instance(SqlTraceRecorder.class).get();
        if (recorder.isEnabled()) {
            AgroalDataSourceUtil.dataSourceIfActive(DataSourceUtil.DEFAULT_DATASOURCE_NAME)
                    .ifPresent(pool -> properties.accept(
                            JdbcSettings.DATASOURCE, BootUiSqlTraceProducer.traceDataSource(pool, recorder)));
        }
    }
}
