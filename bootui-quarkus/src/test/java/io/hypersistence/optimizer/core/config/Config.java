package io.hypersistence.optimizer.core.config;

import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.core.event.EventHandler;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class Config {
    private final List<EventHandler> handlers = new CopyOnWriteArrayList<>();

    public Config addEventHandler(EventHandler handler) {
        handlers.add(handler);
        return this;
    }

    public List<EventHandler> getEventHandlers() {
        return handlers;
    }

    public void publish(Event event) {
        handlers.forEach(handler -> handler.handle(event));
    }
}
