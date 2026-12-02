package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.LockModeType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.acme.hibcache.CatalogItem;
import org.acme.hibcache.Country;
import org.acme.hibcache.PriceList;
import org.acme.hibcache.PublishedPriceList;
import org.acme.hibcache.Region;
import org.acme.hibcache.Sku;
import org.acme.hibcache.StockLevel;
import org.acme.hibcache.Warehouse;
import org.hibernate.Session;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.stat.EntityStatistics;
import org.hibernate.stat.NaturalIdStatistics;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;

/**
 * Real entity-cache mutation and concurrency workloads on the Quarkus 4 second-level cache. They prove the cache the
 * advisor observes as enabled is really serving reads, and that the behaviour each HIB-CACHE rule warns about
 * actually happens: uncached associations and natural-id-only caching still hit the database, and a READ_ONLY
 * strategy rejects updates to a writable entity.
 */
@QuarkusTest
class BootUiQuarkusHibernateCacheWorkloadTest {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    @Inject
    EntityManager entityManager;

    @Inject
    EntityManagerFactory entityManagerFactory;

    @Inject
    DataSource dataSource;

    @Test
    void secondReadOfACachedEntityIsServedFromTheSecondLevelCache() {
        long id = persist(stockLevel(7));
        entityManagerFactory.getCache().evict(StockLevel.class);
        Counts before = counts(StockLevel.class);

        assertThat(readQuantity(id)).isEqualTo(7);
        Counts first = counts(StockLevel.class);
        assertThat(first.loads() - before.loads()).isEqualTo(1);
        assertThat(first.misses() - before.misses()).isEqualTo(1);
        assertThat(first.puts() - before.puts()).isEqualTo(1);
        assertThat(first.hits() - before.hits()).isZero();
        assertThat(entityManagerFactory.getCache().contains(StockLevel.class, id))
                .isTrue();

        assertThat(readQuantity(id)).isEqualTo(7);
        Counts second = counts(StockLevel.class);
        assertThat(second.hits() - first.hits()).isEqualTo(1);
        assertThat(second.loads() - first.loads()).isZero();
    }

    @Test
    void cachedEntityStillLoadsItsUncachedAssociationFromTheDatabase() {
        long warehouseId = QuarkusTransaction.requiringNew().call(() -> {
            Country country = new Country();
            country.setName("France");
            Region region = new Region();
            region.setName("Europe");
            Warehouse warehouse = new Warehouse();
            warehouse.setName("Lyon");
            warehouse.setCountry(country);
            warehouse.setRegion(region);
            entityManager.persist(country);
            entityManager.persist(region);
            entityManager.persist(warehouse);
            return warehouse.getId();
        });
        entityManagerFactory.getCache().evictAll();
        readWarehouseGraph(warehouseId);

        Counts warehouseBefore = counts(Warehouse.class);
        Counts regionBefore = counts(Region.class);
        Counts countryBefore = counts(Country.class);
        assertThat(readWarehouseGraph(warehouseId)).isEqualTo("Lyon/France/Europe");

        assertThat(counts(Warehouse.class).hits() - warehouseBefore.hits()).isEqualTo(1);
        assertThat(counts(Warehouse.class).loads() - warehouseBefore.loads()).isZero();
        assertThat(counts(Region.class).hits() - regionBefore.hits()).isEqualTo(1);
        assertThat(counts(Region.class).loads() - regionBefore.loads()).isZero();
        assertThat(counts(Country.class).loads() - countryBefore.loads())
                .as("the uncached association HIB-CACHE-001 reports is loaded from the database on every read")
                .isEqualTo(1);
    }

    @Test
    void naturalIdCacheWithoutEntityCacheStillLoadsTheEntityFromTheDatabase() {
        String sku = "SKU-" + SEQUENCE.incrementAndGet();
        String item = "ITEM-" + SEQUENCE.incrementAndGet();
        QuarkusTransaction.requiringNew().run(() -> {
            Sku uncached = new Sku();
            uncached.setCode(sku);
            CatalogItem cached = new CatalogItem();
            cached.setCode(item);
            entityManager.persist(uncached);
            entityManager.persist(cached);
        });
        loadByNaturalId(Sku.class, sku);
        loadByNaturalId(CatalogItem.class, item);

        Counts skuBefore = counts(Sku.class);
        NaturalIdStatistics skuNaturalIds = statistics().getNaturalIdStatistics(Sku.class.getName());
        long skuNaturalIdHits = skuNaturalIds.getCacheHitCount();
        long skuNaturalIdQueries = skuNaturalIds.getExecutionCount();
        assertThat(loadByNaturalId(Sku.class, sku)).isNotNull();
        assertThat(statistics().getNaturalIdStatistics(Sku.class.getName()).getCacheHitCount() - skuNaturalIdHits)
                .isEqualTo(1);
        assertThat(statistics().getNaturalIdStatistics(Sku.class.getName()).getExecutionCount() - skuNaturalIdQueries)
                .isZero();
        assertThat(counts(Sku.class).loads() - skuBefore.loads())
                .as("HIB-CACHE-004: the cached natural id still needs a database load of the entity")
                .isEqualTo(1);

        Counts itemBefore = counts(CatalogItem.class);
        long itemNaturalIdHits =
                statistics().getNaturalIdStatistics(CatalogItem.class.getName()).getCacheHitCount();
        assertThat(loadByNaturalId(CatalogItem.class, item)).isNotNull();
        assertThat(statistics()
                                .getNaturalIdStatistics(CatalogItem.class.getName())
                                .getCacheHitCount()
                        - itemNaturalIdHits)
                .isEqualTo(1);
        assertThat(counts(CatalogItem.class).hits() - itemBefore.hits()).isEqualTo(1);
        assertThat(counts(CatalogItem.class).loads() - itemBefore.loads()).isZero();
    }

    @Test
    void readOnlyStrategyRejectsUpdatesToTheWritableEntityButNotTheImmutableControl() throws SQLException {
        long writable = QuarkusTransaction.requiringNew().call(() -> {
            PriceList priceList = new PriceList();
            priceList.setName("draft");
            entityManager.persist(priceList);
            return priceList.getId();
        });
        long immutable = QuarkusTransaction.requiringNew().call(() -> {
            PublishedPriceList priceList = new PublishedPriceList();
            priceList.setName("published");
            entityManager.persist(priceList);
            return priceList.getId();
        });

        assertThatThrownBy(() -> QuarkusTransaction.requiringNew()
                        .run(() -> entityManager.find(PriceList.class, writable).setName("changed")))
                .rootCause()
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("read-only");
        assertThat(storedValue("PriceList", "name", writable)).isEqualTo("draft");
        assertThat(QuarkusTransaction.requiringNew()
                        .call(() ->
                                entityManager.find(PriceList.class, writable).getName()))
                .isEqualTo("draft");

        QuarkusTransaction.requiringNew()
                .run(() ->
                        entityManager.find(PublishedPriceList.class, immutable).setName("changed"));
        assertThat(storedValue("PublishedPriceList", "name", immutable)).isEqualTo("published");
    }

    @Test
    void concurrentReadWriteWorkloadKeepsTheCacheConsistentWithTheDatabase() throws Exception {
        int writers = 4;
        int increments = 25;
        int readers = 2;
        int total = writers * increments;
        long id = persist(stockLevel(0));
        Counts before = counts(StockLevel.class);

        ExecutorService executor = Executors.newFixedThreadPool(writers + readers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < writers; i++) {
                futures.add(executor.submit(task(start, () -> {
                    for (int n = 0; n < increments; n++) {
                        QuarkusTransaction.requiringNew().run(() -> {
                            StockLevel level = entityManager.find(StockLevel.class, id, LockModeType.PESSIMISTIC_WRITE);
                            level.setQuantity(level.getQuantity() + 1);
                        });
                    }
                    return increments;
                })));
            }
            for (int i = 0; i < readers; i++) {
                futures.add(executor.submit(task(start, () -> {
                    for (int n = 0; n < 50; n++) {
                        assertThat(readQuantity(id)).isBetween(0, total);
                    }
                    return 0;
                })));
            }
            start.countDown();
            int written = 0;
            for (Future<Integer> future : futures) {
                written += future.get(2, TimeUnit.MINUTES);
            }
            assertThat(written).isEqualTo(total);
        } finally {
            executor.shutdownNow();
        }

        assertThat(storedValue("StockLevel", "quantity", id)).isEqualTo(total);
        assertThat(counts(StockLevel.class).updates() - before.updates()).isEqualTo(total);
        assertThat(readQuantity(id)).isEqualTo(total);
        Counts settled = counts(StockLevel.class);
        assertThat(readQuantity(id)).as("the cached state after the workload").isEqualTo(total);
        assertThat(counts(StockLevel.class).hits() - settled.hits()).isEqualTo(1);
        assertThat(counts(StockLevel.class).loads() - settled.loads()).isZero();
    }

    private static <T> Callable<T> task(CountDownLatch start, Callable<T> body) {
        return () -> {
            assertThat(start.await(1, TimeUnit.MINUTES)).isTrue();
            return body.call();
        };
    }

    private static StockLevel stockLevel(int quantity) {
        StockLevel level = new StockLevel();
        level.setQuantity(quantity);
        return level;
    }

    private long persist(StockLevel level) {
        return QuarkusTransaction.requiringNew().call(() -> {
            entityManager.persist(level);
            return level.getId();
        });
    }

    private int readQuantity(long id) {
        return QuarkusTransaction.requiringNew()
                .call(() -> entityManager.find(StockLevel.class, id).getQuantity());
    }

    private String readWarehouseGraph(long id) {
        return QuarkusTransaction.requiringNew().call(() -> {
            Warehouse warehouse = entityManager.find(Warehouse.class, id);
            return warehouse.getName() + "/" + warehouse.getCountry().getName() + "/"
                    + warehouse.getRegion().getName();
        });
    }

    private <T> T loadByNaturalId(Class<T> entity, String code) {
        return QuarkusTransaction.requiringNew()
                .call(() -> entityManager
                        .unwrap(Session.class)
                        .bySimpleNaturalId(entity)
                        .load(code));
    }

    private Object storedValue(String table, String column, long id) throws SQLException {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement =
                        connection.prepareStatement("select " + column + " from " + table + " where id = ?")) {
            statement.setLong(1, id);
            try (ResultSet rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getObject(1);
            }
        }
    }

    private Statistics statistics() {
        return entityManagerFactory.unwrap(SessionFactoryImplementor.class).getStatistics();
    }

    private Counts counts(Class<?> entity) {
        EntityStatistics stats = statistics().getEntityStatistics(entity.getName());
        return new Counts(
                stats.getLoadCount(),
                stats.getCacheHitCount(),
                stats.getCacheMissCount(),
                stats.getCachePutCount(),
                stats.getUpdateCount());
    }

    private record Counts(long loads, long hits, long misses, long puts, long updates) {}
}
