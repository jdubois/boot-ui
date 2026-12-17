package io.hypersistence.optimizer;

import io.hypersistence.optimizer.core.config.Config;
import io.hypersistence.optimizer.core.event.Event;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

@ApplicationScoped
public class HypersistenceOptimizer {

    private final Config config = new Config();
    private final List<Event> events = new CopyOnWriteArrayList<>();

    public HypersistenceOptimizer() {
        config.addEventHandler(events::add);
        events.add(new RetainedMappingEvent());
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

    public static final class RetainedMappingEvent implements Event {
        @Override
        public Priority getPriority() {
            return Priority.MAJOR;
        }

        @Override
        public String getDescription() {
            return "The [SELECT p FROM Post p WHERE p.title = 'secret title'] query was slow.";
        }
    }
}
