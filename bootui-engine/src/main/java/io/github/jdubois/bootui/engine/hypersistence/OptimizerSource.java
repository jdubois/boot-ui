package io.github.jdubois.bootui.engine.hypersistence;

import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture.Occurrence;
import java.util.List;

/**
 * What an adapter's Hypersistence Optimizer integration offers the advisor and Live Activity endpoints. Endpoints depend
 * on this type rather than on an adapter class, so a stack without the integration simply has no implementation.
 */
public interface OptimizerSource {

    /** The retained findings for the panel that shows {@code scope}, or {@code null} while nothing is visible. */
    OptimizerReportDto report(OptimizerScope scope);

    /** Buffered runtime occurrences under the live display rule; empty while none are visible. */
    List<Occurrence> occurrences();

    /** Whether an attached Optimizer feeds Live Activity, so a hidden feed can say why it has no Optimizer rows. */
    boolean active();

    /** Discards the buffered runtime occurrences. */
    void clearOccurrences();

    /** A change signal for SSE refreshes; it carries no event data and never touches the host's handlers. */
    AutoCloseable subscribe(Runnable listener);
}
