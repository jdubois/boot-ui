package io.github.jdubois.bootui.sample.optimizer;

import io.hypersistence.optimizer.HypersistenceOptimizer;
import io.hypersistence.optimizer.core.config.JpaConfig;
import io.quarkus.runtime.Startup;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import jakarta.persistence.EntityManagerFactory;

/**
 * The application-managed Hypersistence Optimizer that BootUI attaches to, created the way an application does: from
 * its own {@link EntityManagerFactory}, eagerly at startup. BootUI never creates or closes it.
 *
 * <p>Compiled only by the {@code hypersistence-optimizer} profile, which needs a licensed Jakarta distribution.</p>
 */
@ApplicationScoped
public class SampleHypersistenceOptimizer {

    @Produces
    @Singleton
    @Startup
    HypersistenceOptimizer hypersistenceOptimizer(EntityManagerFactory entityManagerFactory) {
        return new HypersistenceOptimizer(new JpaConfig(entityManagerFactory).setBannerPrintingEnabled(false));
    }
}
