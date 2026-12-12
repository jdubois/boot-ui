package io.github.jdubois.bootui.quarkus;

import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture.Occurrence;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerEventAdapter;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerSource;
import io.github.jdubois.bootui.engine.panel.BootUiPanels;
import io.github.jdubois.bootui.engine.support.MessageExposure;
import io.github.jdubois.bootui.spi.ExposurePolicy;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import org.eclipse.microprofile.config.Config;

/**
 * Passively attaches to already-created application-managed Optimizer instances in Quarkus dev/test mode.
 * The vendor API is resolved reflectively so BootUI has no Hypersistence Optimizer dependency.
 *
 * <p>ArC offers no hook for a bean's creation, so created instances are discovered at startup and again by reads,
 * at most once per {@link #DISCOVERY_INTERVAL_MS}, which picks up a lazily created Optimizer without rescanning every
 * contextual instance on each request.</p>
 */
@ApplicationScoped
public class QuarkusHypersistenceOptimizerIntegration implements OptimizerSource {

    static final String ENABLED_PROPERTY = "bootui.hypersistence-optimizer.enabled";
    static final long DISCOVERY_INTERVAL_MS = 2_000;
    private static final Logger LOGGER = Logger.getLogger(QuarkusHypersistenceOptimizerIntegration.class.getName());

    private final QuarkusPanelAvailability panelAvailability;
    private final ExposurePolicy exposure;
    private final BooleanSupplier enabled;
    // The capture starts its snapshot worker only when the first instance attaches.
    private final OptimizerCapture capture = new OptimizerCapture();
    private volatile Class<?> optimizerType;
    private volatile boolean optimizerTypeResolved;
    private volatile long lastDiscovery;
    private volatile boolean discovered;

    @Inject
    public QuarkusHypersistenceOptimizerIntegration(
            QuarkusPanelAvailability panelAvailability, QuarkusExposurePolicy exposure, Config config) {
        this(
                panelAvailability,
                exposure,
                () -> config.getOptionalValue(ENABLED_PROPERTY, Boolean.class).orElse(false));
    }

    QuarkusHypersistenceOptimizerIntegration(
            QuarkusPanelAvailability panelAvailability, ExposurePolicy exposure, BooleanSupplier enabled) {
        this.panelAvailability = panelAvailability;
        this.exposure = exposure;
        this.enabled = enabled;
    }

    void onStart(@Observes StartupEvent event) {
        discover(true);
    }

    void onStop(@Observes ShutdownEvent event) {
        close();
    }

    /**
     * The retained findings of an existing Optimizer for the panel that shows {@code scope}: database server, JDBC
     * Driver, and connection pool findings for the Database panel, the rest for the Hibernate panel.
     */
    @Override
    public OptimizerReportDto report(OptimizerScope scope) {
        discover(false);
        return visible(scope) ? capture.report(MessageExposure.current(exposure), scope) : null;
    }

    /** Runtime callbacks are offered only to the enabled, in-memory Live Activity feed. */
    @Override
    public List<Occurrence> occurrences() {
        discover(false);
        return activityVisible() ? capture.occurrences(MessageExposure.current(exposure)) : List.of();
    }

    /** Whether an attached Optimizer feeds Live Activity, so a hidden feed can say why it has no Optimizer rows. */
    @Override
    public boolean active() {
        return activityVisible() && capture.attached();
    }

    @Override
    public void clearOccurrences() {
        capture.clearOccurrences();
    }

    /** A change signal for SSE refreshes; it carries no event data and never touches the host's handlers. */
    @Override
    public AutoCloseable subscribe(Runnable listener) {
        return capture.subscribe(listener);
    }

    public void close() {
        capture.close();
    }

    /**
     * Attaches to an initialized, host-owned instance without taking ownership of its lifecycle. Discovery calls it for
     * each created Optimizer bean; anything else is ignored.
     */
    public void attach(Object instance) {
        Class<?> type = optimizerType();
        if (type == null || instance == null || !type.isInstance(instance) || !attachable()) {
            return;
        }
        try {
            capture.attach(instance);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            LOGGER.warning("Could not attach to Hypersistence Optimizer ("
                    + ex.getClass().getSimpleName() + ")");
        }
    }

    private void discover(boolean force) {
        if (!attachable()) {
            return;
        }
        long now = TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        if (!force && discovered && now - lastDiscovery < DISCOVERY_INTERVAL_MS) {
            return;
        }
        discovered = true;
        lastDiscovery = now;
        Class<?> type = optimizerType();
        if (type == null) {
            return;
        }
        for (Object instance : QuarkusCreatedBeans.matching(type::isInstance)) {
            attach(instance);
        }
    }

    private Class<?> optimizerType() {
        if (!optimizerTypeResolved) {
            ClassLoader loader = Thread.currentThread().getContextClassLoader();
            optimizerType = OptimizerEventAdapter.optimizerType(
                    loader != null ? loader : getClass().getClassLoader());
            optimizerTypeResolved = true;
        }
        return optimizerType;
    }

    /** The integration switch and at least one panel that shows Optimizer findings must be on. */
    private boolean attachable() {
        return visible(OptimizerScope.HIBERNATE) || visible(OptimizerScope.DATABASE);
    }

    private boolean visible(OptimizerScope scope) {
        String panel = scope == OptimizerScope.DATABASE ? BootUiPanels.DATABASE_ADVISOR : BootUiPanels.HIBERNATE;
        return enabled.getAsBoolean()
                && panelAvailability.isPanelAvailable(panel)
                && panelAvailability.isPanelEnabled(panel);
    }

    /** Runtime findings are Hibernate session and query findings, so they follow the Hibernate panel too. */
    private boolean activityVisible() {
        return visible(OptimizerScope.HIBERNATE)
                && panelAvailability.isPanelAvailable(BootUiPanels.ACTIVITY)
                && panelAvailability.isPanelEnabled(BootUiPanels.ACTIVITY);
    }
}
