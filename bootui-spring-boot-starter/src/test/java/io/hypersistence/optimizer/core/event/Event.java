package io.hypersistence.optimizer.core.event;

public interface Event {
    enum Priority {
        BLOCKER,
        CRITICAL,
        MAJOR,
        MINOR
    }

    Priority getPriority();

    String getDescription();

    default String getInfoUrl() {
        return null;
    }
}
