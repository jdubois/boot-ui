package io.github.jdubois.bootui.sample.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/** Opt-in auxiliary Oracle pool; keeps the default sample database and migrations untouched. */
@Configuration(proxyBeanMethods = false)
@Profile("oracle-diagnostics")
public class OracleDiagnosticsConfiguration {

    @Bean(defaultCandidate = false, destroyMethod = "close")
    HikariDataSource oracleDiagnosticsDataSource(Environment environment) {
        HikariDataSource source = new HikariDataSource();
        source.setPoolName("oracle-diagnostics");
        source.setJdbcUrl(environment.getRequiredProperty("bootui.sample.oracle.url"));
        source.setUsername(environment.getRequiredProperty("bootui.sample.oracle.username"));
        source.setPassword(environment.getRequiredProperty("bootui.sample.oracle.password"));
        source.setDriverClassName("oracle.jdbc.OracleDriver");
        source.setMaximumPoolSize(2);
        source.setMinimumIdle(0);
        source.setConnectionTimeout(5000);
        return source;
    }
}
