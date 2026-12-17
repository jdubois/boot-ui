package io.hypersistence.optimizer;

import io.hypersistence.optimizer.core.config.Config;
import io.hypersistence.optimizer.core.event.Event;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Test-only double of the public Hypersistence Optimizer event API that BootUI binds reflectively; no vendor code is
 * copied. The engine, Spring starter, and Quarkus runtime tests keep identical copies of this package, and the Quarkus
 * Hibernate integration tests reuse it with a CDI-managed facade. Keep the copies in sync.
 */
public final class HypersistenceOptimizer {
    private final Config config = new Config();
    private final List<Event> events;

    public HypersistenceOptimizer() {
        this(new CopyOnWriteArrayList<>());
    }

    public HypersistenceOptimizer(List<Event> events) {
        this.events = events;
        config.addEventHandler(events::add);
    }

    public Config config() {
        return config;
    }

    public List<Event> getEvents() {
        return events;
    }

    public void publish(Event event) {
        config.publish(event);
    }
}
