package io.github.jdubois.bootui.engine.hypersistence;

import io.github.jdubois.bootui.engine.support.MessageExposure;

/**
 * Bounded metadata from a Hypersistence Optimizer event. The original event is never retained.
 *
 * @param description the vendor description, with bracketed statements normalized and quoted values replaced, capped at
 *     {@link OptimizerDescriptions#MAX_LENGTH}; secret masking and the exposure policy are applied by
 *     {@link #exposed(MessageExposure)} when it is read, or {@code null} when unavailable
 * @param infoUrl a validated HTTPS link to the vendor documentation for this event type, or {@code null}
 * @param scope the advisor panel that shows the finding
 */
public record OptimizerEvent(
        String type,
        String category,
        String priority,
        Long durationMs,
        String description,
        String infoUrl,
        OptimizerScope scope) {

    public OptimizerEvent {
        scope = scope == null ? OptimizerScope.HIBERNATE : scope;
    }

    /** A Hibernate-panel event. */
    public OptimizerEvent(
            String type, String category, String priority, Long durationMs, String description, String infoUrl) {
        this(type, category, priority, durationMs, description, infoUrl, OptimizerScope.HIBERNATE);
    }

    public OptimizerEvent(String type, String category, String priority, Long durationMs) {
        this(type, category, priority, durationMs, null, null);
    }

    /** This event as the given exposure rule allows it to be displayed. */
    public OptimizerEvent exposed(MessageExposure exposure) {
        String visible = exposure.apply(description);
        return visible == description
                ? this
                : new OptimizerEvent(type, category, priority, durationMs, visible, infoUrl, scope);
    }
}
