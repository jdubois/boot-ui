package io.github.jdubois.bootui.autoconfigure.hibernate;

import io.github.jdubois.bootui.autoconfigure.config.BootUiExposure;
import io.github.jdubois.bootui.core.dto.OptimizerReportDto;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerCapture.Occurrence;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerEventAdapter;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerSource;
import io.github.jdubois.bootui.engine.support.MessageExposure;
import java.util.List;
import java.util.logging.Logger;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.BeanFactoryAware;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.EnvironmentAware;
import org.springframework.core.env.Environment;

/**
 * Attaches to existing application-managed Hypersistence Optimizer beans without resolving vendor types in signatures
 * or causing lazy beans to be created. It is intentionally limited to the Spring Hibernate adapter.
 *
 * <p>It is registered only when the Optimizer is on the classpath and {@code bootui.hypersistence-optimizer.enabled} is
 * {@code true}. As a bean post-processor it is created before {@code BootUiProperties} is bound, so it reads the
 * Hibernate and Database panel switches from the environment. It attaches while either panel is on; database server,
 * JDBC Driver, and connection pool findings go to the Database panel, the rest to the Hibernate panel.</p>
 */
public final class SpringHypersistenceOptimizerIntegration
        implements BeanPostProcessor,
                BeanFactoryAware,
                EnvironmentAware,
                SmartInitializingSingleton,
                DisposableBean,
                OptimizerSource {
    private static final String HIBERNATE_PANEL_PROPERTY = "bootui.panels.hibernate.enabled";
    private static final String DATABASE_PANEL_PROPERTY = "bootui.panels.database-advisor.enabled";
    private static final Logger LOGGER = Logger.getLogger(SpringHypersistenceOptimizerIntegration.class.getName());

    // The capture starts its snapshot worker only when the first instance attaches.
    private final OptimizerCapture capture = new OptimizerCapture();
    private volatile ConfigurableListableBeanFactory beanFactory;
    private volatile Environment environment;
    private volatile Class<?> optimizerType;
    private volatile BootUiExposure exposurePolicy;

    @Override
    public void setBeanFactory(BeanFactory beanFactory) throws BeansException {
        if (!(beanFactory instanceof ConfigurableListableBeanFactory configurable)) {
            throw new IllegalStateException("BootUI requires a configurable Spring bean factory");
        }
        this.beanFactory = configurable;
        this.optimizerType = OptimizerEventAdapter.optimizerType(configurable.getBeanClassLoader());
    }

    @Override
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        attachIfOptimizer(bean, beanName);
        return bean;
    }

    @Override
    public void afterSingletonsInstantiated() {
        ConfigurableListableBeanFactory current = beanFactory;
        Class<?> type = optimizerType;
        if (current == null || type == null || !attachable()) {
            return;
        }
        for (String name : current.getSingletonNames()) {
            Object singleton = current.getSingleton(name);
            if (singleton != null && type.isInstance(singleton)) {
                attachIfOptimizer(singleton, name);
            }
        }
    }

    @Override
    public void destroy() {
        capture.close();
    }

    /**
     * The retained findings for the panel that shows {@code scope}, or {@code null} while that panel or the
     * integration is disabled or nothing is attached.
     */
    @Override
    public OptimizerReportDto report(OptimizerScope scope) {
        return visible(scope) ? capture.report(exposure(), scope) : null;
    }

    /** Buffered runtime occurrences under the live display rule; empty while disabled or nothing is attached. */
    @Override
    public List<Occurrence> occurrences() {
        // Runtime findings are Hibernate session and query findings, so they follow the Hibernate panel.
        return visible(OptimizerScope.HIBERNATE) ? capture.occurrences(exposure()) : List.of();
    }

    /** Whether an Optimizer is attached and visible, so a hidden feed can say why it has no Optimizer rows. */
    @Override
    public boolean active() {
        return visible(OptimizerScope.HIBERNATE) && capture.attached();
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

    /** The live display rule for Optimizer descriptions, resolved per read so a policy change applies at once. */
    private MessageExposure exposure() {
        BootUiExposure policy = exposurePolicy;
        ConfigurableListableBeanFactory current = beanFactory;
        if (policy == null && current != null) {
            policy = current.getBeanProvider(BootUiExposure.class).getIfAvailable();
            exposurePolicy = policy;
        }
        return policy == null ? MessageExposure.masked() : MessageExposure.current(policy);
    }

    private void attachIfOptimizer(Object bean, String beanName) {
        Class<?> type = optimizerType;
        if (type == null || !type.isInstance(bean) || !attachable()) {
            return;
        }
        try {
            capture.attach(bean, OptimizerCapture.isValidUnitLabel(beanName) ? beanName : null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            LOGGER.warning("Could not attach to Hypersistence Optimizer ("
                    + ex.getClass().getSimpleName() + ")");
        }
    }

    /** The integration switch and at least one panel that shows Optimizer findings must be on. */
    private boolean attachable() {
        return visible(OptimizerScope.HIBERNATE) || visible(OptimizerScope.DATABASE);
    }

    /** Whether the panel that shows {@code scope} findings is on. */
    private boolean visible(OptimizerScope scope) {
        Environment current = environment;
        if (current == null) {
            return true;
        }
        String panel = scope == OptimizerScope.DATABASE ? DATABASE_PANEL_PROPERTY : HIBERNATE_PANEL_PROPERTY;
        return current.getProperty(panel, Boolean.class, true);
    }
}
