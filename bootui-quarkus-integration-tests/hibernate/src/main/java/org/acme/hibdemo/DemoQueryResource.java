package org.acme.hibdemo;

import io.quarkus.hibernate.orm.panache.PanacheRepository;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/demo")
public class DemoQueryResource implements PanacheRepository<Product> {

    @Inject
    EntityManager em;

    @POST
    @Path("/seed")
    @Transactional
    public void seed() {
        em.unwrap(org.hibernate.Session.class).doWork(connection -> {
            try (var insert = connection.prepareStatement("insert into Product(id) values (?)")) {
                for (int i = 1; i <= 600; i++) {
                    insert.setInt(1, i);
                    insert.addBatch();
                }
                insert.executeBatch();
            }
        });
    }

    @GET
    @Path("/lazy")
    @Transactional
    public int lazy() {
        var products = list("id <= ?1", 6L);
        products.forEach(product -> product.getTags().size());
        return products.size();
    }

    @GET
    @Path("/joined")
    @Transactional
    public int joined() {
        var products = list("select p from Product p left join fetch p.tags where p.id <= ?1", 6L);
        products.forEach(product -> product.getTags().size());
        return products.size();
    }

    @GET
    @Path("/loop")
    @Transactional
    public int loop() {
        int total = 0;
        for (long i = 1; i <= 6; i++) total += list("id", i).size();
        return total;
    }

    @GET
    @Path("/all")
    @Transactional
    public int all() {
        return listAll().size();
    }

    @GET
    @Path("/page")
    @Transactional
    public int page() {
        return find("order by id").page(0, 25).list().size();
    }

    @GET
    @Path("/products")
    @Produces(MediaType.TEXT_PLAIN)
    @Transactional
    public String productCount() {
        Long count =
                em.createQuery("select count(p) from Product p", Long.class).getSingleResult();
        return Long.toString(count);
    }

    /**
     * Saves three tags, querying the tags after each one, so Hibernate auto-flushes the pending insert before every
     * query: the {@code orm} journal source's seed (M4-9).
     */
    @POST
    @Path("/tags/auto-flush")
    @Produces(MediaType.TEXT_PLAIN)
    @Transactional
    public String tagsWithAutoFlush() {
        long count = 0;
        for (int i = 0; i < 3; i++) {
            Tag tag = new Tag();
            tag.setLabel("tag-" + i);
            em.persist(tag);
            count = em.createQuery("select count(t) from Tag t", Long.class).getSingleResult();
        }
        return Long.toString(count);
    }
}
