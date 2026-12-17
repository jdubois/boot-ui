package io.github.jdubois.bootui.sample.optimizer;

import io.github.jdubois.bootui.sample.catalog.Product;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Map;

/**
 * Triggers a Hypersistence Optimizer runtime finding on demand: a paginated query without {@code ORDER BY} raises
 * {@code PaginationWithoutOrderByEvent}, which BootUI shows as a {@code HYPERSISTENCE_OPTIMIZER} Live Activity row.
 */
@Path("/api/sample/optimizer")
@Produces(MediaType.APPLICATION_JSON)
public class OptimizerRuntimeResource {

    private final EntityManager entityManager;

    public OptimizerRuntimeResource(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    @GET
    @Path("/unordered-page")
    @Transactional
    public Map<String, Integer> unorderedPage() {
        int size = entityManager
                .createQuery("select p from Product p where p.name <> 'unlisted'", Product.class)
                .setMaxResults(2)
                .getResultList()
                .size();
        return Map.of("products", size);
    }
}
