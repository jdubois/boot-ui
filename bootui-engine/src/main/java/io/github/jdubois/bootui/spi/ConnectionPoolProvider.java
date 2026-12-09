package io.github.jdubois.bootui.spi;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Framework-neutral seam behind the Database Connection Pools panel: it reports the host application's JDBC
 * connection pools as <em>unmasked</em>, framework-neutral snapshots, while the engine
 * {@code ConnectionPoolService} owns the neutral concerns — masking the JDBC URL and username (behind the
 * {@link ExposurePolicy} SPI), sorting, counting, and assembling the wire DTOs.
 *
 * <p>The split mirrors the Cache panel's {@link CacheProvider}. <strong>Pool discovery</strong> (which pools
 * exist, their configuration and live connection counts) is framework-specific and lives here: the Spring
 * adapter implements it over {@code com.zaxxer.hikari.HikariDataSource} beans and their
 * {@code HikariPoolMXBean}; the Quarkus adapter over {@code io.agroal.api.AgroalDataSource} and its
 * {@code AgroalDataSourceMetrics}. <strong>Masking</strong> is identical on both frameworks (it is purely a
 * function of the {@link ExposurePolicy} decision plus the URL/credential text), so it is a sanctioned engine
 * concern and is shared — keeping the Spring panel's wire output byte-identical after the extraction.</p>
 *
 * <p>The panel is strictly read-only: implementations only read pool configuration getters and live counters,
 * never borrowing a connection, executing SQL, or mutating the pool. There is therefore no state-changing
 * action and no write gate. When no pool backend is present the adapter supplies no {@code ConnectionPoolProvider}
 * at all (the engine is given {@code null} and renders the panel unavailable); a present backend with zero
 * pools configured returns an empty {@link #pools()} list and the panel renders its empty state.</p>
 */
public interface ConnectionPoolProvider {

    /**
     * The application's connection pools as framework-neutral, <em>unsorted</em> and <em>unmasked</em>
     * snapshots. The engine sorts them by pool name, masks the JDBC URL and username, and assembles the wire
     * report. Returns an empty list when no pools are configured.
     */
    List<ConnectionPoolInfo> pools();

    /**
     * Already-created connection pools safe to inspect on passive background or summary reads (such as Runtime Insights
     * and durable-journal metadata heartbeats) without instantiating lazy beans, resolving dynamic AOP targets, or
     * borrowing connections. Defaults to {@link #pools()} for runtimes whose active-pool enumeration is already
     * passive.
     */
    default List<ConnectionPoolInfo> existingPools() {
        return pools();
    }

    /**
     * The pool that physically backs {@code dataSource}, so a consumer that holds a datasource (the Hibernate
     * advisor, through the persistence unit's connection provider) can read that pool's settings. The scalar
     * {@link ConnectionPoolInfo} carries no {@code DataSource} reference, so this lookup is the only seam from a
     * datasource to its pool.
     *
     * <p>{@code dataSource} may be BootUI's SQL Trace proxy or a framework wrapper: an implementation reduces it
     * to the physical pool object and matches that by <em>identity</em>. It never borrows a connection or executes
     * SQL, and is meant for explicit, user-triggered scans rather than page load. When nothing matches, several pools match, or the
     * pool library is not one this provider reads, it returns an empty {@link Optional}; a caller must treat that as
     * unknown, never guess. The default is empty, for providers that cannot attribute a datasource.</p>
     */
    default Optional<ConnectionPoolInfo> poolFor(DataSource dataSource) {
        return Optional.empty();
    }

    /**
     * The driver properties each pool passes to its JDBC driver (HikariCP {@code dataSourceProperties}, Agroal's JDBC
     * properties), keyed by {@link ConnectionPoolInfo#beanName()}. It exists for the Database Advisor, which judges
     * driver settings that may be configured here rather than in the JDBC URL.
     *
     * <p>An implementation returns only the names of the engine's driver-setting allow-list
     * ({@code DriverSettingCatalog}), compared case-insensitively, with each value capped at 64 characters. It never
     * returns {@code user}, {@code password} or any other name, and never borrows a connection. The default is empty,
     * for providers that cannot read them.</p>
     */
    default Map<String, Map<String, String>> driverProperties() {
        return Map.of();
    }

    /**
     * Verified external configuration property mapping for {@code pool}'s maximum pool size, or {@code null} when the
     * provider supplies none. Never borrows a connection, mutates a bean, or guesses a property prefix for custom
     * datasources whose binding cannot be proven.
     */
    default PoolConfigMapping configMapping(ConnectionPoolInfo pool) {
        return null;
    }

    /**
     * Whether BootUI's JDBC checkout instrumentation covers {@code pool}. Defaults to {@code true}; runtimes that wrap
     * only a subset of datasources (such as Quarkus, whose {@code @Alternative} {@link DataSource} proxy instruments
     * only the unnamed default Agroal datasource) return {@code false} for uninstrumented pools so sizing guidance
     * reports {@code observed.captureActive=false} rather than asking for traffic that will never record checkouts.
     */
    default boolean isCheckoutCaptureSupported(ConnectionPoolInfo pool) {
        return true;
    }
}
