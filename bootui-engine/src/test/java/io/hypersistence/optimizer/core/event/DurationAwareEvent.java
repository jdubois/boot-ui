package io.hypersistence.optimizer.core.event;

public interface DurationAwareEvent extends Event {
    long getDurationMillis();
}
