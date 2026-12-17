package io.hypersistence.optimizer.core.event.persistence;

import io.hypersistence.optimizer.core.event.Event;
import io.hypersistence.optimizer.jdbc.event.JdbcDriverEvent;
import io.hypersistence.optimizer.jdbc.event.pool.ConnectionPoolEvent;
import io.hypersistence.optimizer.jdbc.event.server.DatabaseServerEvent;

public enum EventCategory {
    CONFIGURATION,
    MAPPING,
    RUNTIME;

    public static EventCategory of(Event event) {
        if (event instanceof DatabaseServerEvent
                || event instanceof JdbcDriverEvent
                || event instanceof ConnectionPoolEvent) {
            return CONFIGURATION;
        }
        return event.getClass().getSimpleName().contains("Mapping") ? MAPPING : RUNTIME;
    }
}
