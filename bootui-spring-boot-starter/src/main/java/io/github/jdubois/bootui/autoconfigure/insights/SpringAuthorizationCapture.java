package io.github.jdubois.bootui.autoconfigure.insights;

import io.github.jdubois.bootui.engine.insights.AuthorizationCapture;
import java.util.function.Supplier;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.type.MethodMetadata;
import org.springframework.util.ClassUtils;

/**
 * Passively checks whether Spring Security authorization observation capture is active in {@code context}, without
 * initializing lazy beans or invoking {@code FactoryBean} callbacks.
 */
final class SpringAuthorizationCapture implements Supplier<AuthorizationCapture> {

    static final String CUSTOMIZER_BEAN = "bootUiAuthorizationDecisionCustomizer";
    static final String OBSERVATION_REGISTRY = "io.micrometer.observation.ObservationRegistry";
    static final String BOUNDED_INSPECTION =
            "Whether authorization decisions are recorded could not be verified passively across more than 4,096 beans.";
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
            Object noopInstance = noopInstance(registryType);
            int inspected = 0;
            BeanFactory cursor = beans;
            while (cursor instanceof ConfigurableListableBeanFactory factory) {
                String[] singletons = factory.getSingletonNames();
                for (String name : singletons) {
                    if (++inspected > MAX_INSPECTED_BEANS) {
                        return AuthorizationCapture.notRecorded(BOUNDED_INSPECTION);
                    }
                    Object existing = factory.containsSingleton(name) ? factory.getSingleton(name) : null;
                    if (registryType.isInstance(existing)
                            && existing != noopInstance
                            && !isNoopRegistry(existing.getClass())) {
                        return AuthorizationCapture.capturing();
                    }
                }
                String[] definitions = factory.getBeanDefinitionNames();
                for (String name : definitions) {
                    if (++inspected > MAX_INSPECTED_BEANS) {
                        return AuthorizationCapture.notRecorded(BOUNDED_INSPECTION);
                    }
                    if (factory.containsSingleton(name)) {
                        continue;
                    }
                    BeanDefinition definition = factory.getBeanDefinition(name);
                    if (definition.isAbstract()) {
                        continue;
                    }
                    Class<?> declared = passiveDeclaredType(definition, loader);
                    if (declared != null && registryType.isAssignableFrom(declared) && !isNoopRegistry(declared)) {
                        return AuthorizationCapture.capturing();
                    }
                }
                cursor = factory.getParentBeanFactory();
            }
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY);
        } catch (ClassNotFoundException | LinkageError ex) {
            return AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY);
        }
    }

    private static Object noopInstance(Class<?> registryType) {
        try {
            return registryType.getField("NOOP").get(null);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private static boolean isNoopRegistry(Class<?> type) {
        return type.getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("noop");
    }

    private static Class<?> passiveDeclaredType(BeanDefinition definition, ClassLoader loader) {
        Class<?> resolved = definition.getResolvableType().resolve();
        if (resolved != null) {
            return resolved;
        }
        String typeName = null;
        if (definition instanceof AnnotatedBeanDefinition annotated) {
            MethodMetadata factoryMethod = annotated.getFactoryMethodMetadata();
            if (factoryMethod != null) {
                typeName = factoryMethod.getReturnTypeName();
            }
        }
        if (typeName == null) {
            typeName = definition.getBeanClassName();
        }
        if (typeName == null || typeName.isBlank()) {
            return null;
        }
        try {
            return ClassUtils.forName(typeName, loader);
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
    }
}
