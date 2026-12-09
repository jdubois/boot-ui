package io.github.jdubois.bootui.autoconfigure.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.type.MethodMetadata;
import org.springframework.util.ClassUtils;

/**
 * Checks whether optional BootUI controller or service beans are registered without instantiating {@code @Lazy}
 * beans or invoking {@link FactoryBean} type callbacks, and defers resolution until a tool is actually called.
 */
public final class SpringMcpBeanLookup {

    private static final int MAX_SINGLETON_NAMES = 4096;

    private final List<Class<?>> registeredTypes;

    private SpringMcpBeanLookup(List<Class<?>> registeredTypes) {
        this.registeredTypes = registeredTypes;
    }

    public static SpringMcpBeanLookup forBeanFactory(ConfigurableListableBeanFactory beanFactory) {
        if (beanFactory == null) {
            return new SpringMcpBeanLookup(null);
        }
        List<Class<?>> types = new ArrayList<>();
        for (ConfigurableListableBeanFactory current = beanFactory;
                current != null;
                current = current.getParentBeanFactory() instanceof ConfigurableListableBeanFactory parent
                        ? parent
                        : null) {
            ClassLoader classLoader = current.getBeanClassLoader();
            for (String name : current.getBeanDefinitionNames()) {
                BeanDefinition definition = current.getBeanDefinition(name);
                if (definition.isAbstract() || !definition.isAutowireCandidate()) {
                    continue;
                }
                Class<?> resolved = resolveBeanType(definition, classLoader);
                if (resolved != null && !FactoryBean.class.isAssignableFrom(resolved)) {
                    types.add(resolved);
                }
            }
            if (current.getSingletonCount() <= MAX_SINGLETON_NAMES) {
                String[] singletons = current.getSingletonNames();
                if (singletons.length <= MAX_SINGLETON_NAMES) {
                    for (String name : singletons) {
                        Object singleton = current.containsSingleton(name) ? current.getSingleton(name) : null;
                        if (singleton != null && !(singleton instanceof FactoryBean<?>)) {
                            types.add(singleton.getClass());
                        }
                    }
                }
            }
        }
        return new SpringMcpBeanLookup(types);
    }

    public <T> Supplier<T> lazy(ObjectProvider<T> provider, Class<T> type) {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(type, "type");
        if (registeredTypes == null) {
            T immediate = provider.getIfAvailable();
            return immediate == null ? null : () -> immediate;
        }
        if (!hasType(type)) {
            return null;
        }
        return new Supplier<>() {
            private volatile T instance;

            @Override
            public T get() {
                T resolved = instance;
                if (resolved == null) {
                    synchronized (this) {
                        resolved = instance;
                        if (resolved == null) {
                            resolved = Objects.requireNonNull(
                                    provider.getIfAvailable(),
                                    () -> "Expected available bean of type " + type.getName());
                            instance = resolved;
                        }
                    }
                }
                return resolved;
            }
        };
    }

    private boolean hasType(Class<?> requiredType) {
        for (Class<?> candidate : registeredTypes) {
            if (requiredType.isAssignableFrom(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static Class<?> resolveBeanType(BeanDefinition definition, ClassLoader classLoader) {
        try {
            Class<?> resolved = definition.getResolvableType().resolve();
            if (resolved != null && resolved != Object.class) {
                return resolved;
            }
            if (definition instanceof AnnotatedBeanDefinition annotated) {
                MethodMetadata factoryMethod = annotated.getFactoryMethodMetadata();
                if (factoryMethod != null && !factoryMethod.getReturnTypeName().isBlank()) {
                    return ClassUtils.forName(factoryMethod.getReturnTypeName(), classLoader);
                }
            }
            String className = definition.getBeanClassName();
            if (className != null && !className.isBlank()) {
                return ClassUtils.forName(className, classLoader);
            }
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
            return null;
        }
        return null;
    }
}
