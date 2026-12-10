package io.github.jdubois.bootui.autoconfigure.insights;

import io.github.jdubois.bootui.engine.insights.AuthorizationCapture;
import java.util.function.Supplier;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.ClassUtils;

/**
 * Passively checks whether Spring Security authorization observation capture is active in {@code context}, without
 * initializing lazy beans or invoking {@code FactoryBean} callbacks.
 */
final class SpringAuthorizationCapture implements Supplier<AuthorizationCapture> {

    static final String CUSTOMIZER_BEAN = "bootUiAuthorizationDecisionCustomizer";
    static final String OBSERVATION_REGISTRY = "io.micrometer.observation.ObservationRegistry";
    private static final int MAX_INSPECTED_BEANS = 4_096;

    private final ApplicationContext context;

    SpringAuthorizationCapture(ApplicationContext context) {
        this.context = context;
    }

    @Override
    public AuthorizationCapture get() {
        if (!(context instanceof ConfigurableApplicationContext configurable)) {
            return context.containsBean(CUSTOMIZER_BEAN)
                    ? AuthorizationCapture.capturing()
                    : AuthorizationCapture.notRecorded(AuthorizationCapture.NOT_ACTIVE);
        }
        ConfigurableListableBeanFactory beans = configurable.getBeanFactory();
        if (!beans.containsBean(CUSTOMIZER_BEAN)) {
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NOT_ACTIVE);
        }
        ClassLoader loader = context.getClassLoader();
        if (!ClassUtils.isPresent(OBSERVATION_REGISTRY, loader)) {
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY);
        }
        try {
            Class<?> registryType = ClassUtils.forName(OBSERVATION_REGISTRY, loader);
            String[] singletons = beans.getSingletonNames();
            for (int i = 0, limit = Math.min(singletons.length, MAX_INSPECTED_BEANS); i < limit; i++) {
                String name = singletons[i];
                Object existing = beans.containsSingleton(name) ? beans.getSingleton(name) : null;
                if (registryType.isInstance(existing)) {
                    return AuthorizationCapture.capturing();
                }
            }
            String[] definitions = beans.getBeanDefinitionNames();
            for (int i = 0, limit = Math.min(definitions.length, MAX_INSPECTED_BEANS); i < limit; i++) {
                var definition = beans.getBeanDefinition(definitions[i]);
                if (definition.isAbstract()) {
                    continue;
                }
                Class<?> declared = definition.getResolvableType().resolve();
                if (declared != null && registryType.isAssignableFrom(declared)) {
                    return AuthorizationCapture.capturing();
                }
            }
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY);
        } catch (ClassNotFoundException | LinkageError ex) {
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY);
        }
    }
}
