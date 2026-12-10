package io.github.jdubois.bootui.autoconfigure.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.insights.AuthorizationCapture;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.support.GenericApplicationContext;

class SpringAuthorizationCaptureTests {

    @Configuration(proxyBeanMethods = false)
    static class LazyRegistryConfig {

        static final AtomicInteger CREATED = new AtomicInteger();

        @Bean(SpringAuthorizationCapture.CUSTOMIZER_BEAN)
        Object customizer() {
            return new Object();
        }

        @Bean
        @Lazy
        ObservationRegistry observationRegistry() {
            CREATED.incrementAndGet();
            return ObservationRegistry.create();
        }
    }

    @Test
    void detectsLazyFactoryMethodRegistryAndExcludesNoopRegistry() {
        LazyRegistryConfig.CREATED.set(0);
        try (AnnotationConfigApplicationContext context =
                new AnnotationConfigApplicationContext(LazyRegistryConfig.class)) {
            assertThat(new SpringAuthorizationCapture(context).get()).isEqualTo(AuthorizationCapture.capturing());
            assertThat(LazyRegistryConfig.CREATED).hasValue(0);
        }

        try (GenericApplicationContext noopContext = new GenericApplicationContext()) {
            noopContext.registerBean(SpringAuthorizationCapture.CUSTOMIZER_BEAN, Object.class, Object::new);
            noopContext.registerBean(ObservationRegistry.class, () -> ObservationRegistry.NOOP);
            noopContext.refresh();

            assertThat(new SpringAuthorizationCapture(noopContext).get())
                    .isEqualTo(AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY));
        }
    }

    @Test
    void reportsNotActiveWhenAuthorizationCustomizerBeanIsAbsent() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean(ObservationRegistry.class, ObservationRegistry::create);
            context.refresh();

            assertThat(new SpringAuthorizationCapture(context).get())
                    .isEqualTo(AuthorizationCapture.notRecorded(AuthorizationCapture.NOT_ACTIVE));
        }
    }

    @Test
    void reportsCapturingWithoutInitializingLazyObservationRegistry() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            AtomicInteger callbacks = new AtomicInteger();
            context.registerBean(SpringAuthorizationCapture.CUSTOMIZER_BEAN, Object.class, Object::new);
            context.registerBean(
                    ObservationRegistry.class,
                    () -> {
                        callbacks.incrementAndGet();
                        return ObservationRegistry.create();
                    },
                    definition -> definition.setLazyInit(true));
            context.refresh();

            assertThat(new SpringAuthorizationCapture(context).get()).isEqualTo(AuthorizationCapture.capturing());
            assertThat(callbacks).hasValue(0);
        }
    }

    @Test
    void reportsMissingObservationRegistryWhenCustomizerExistsWithoutRegistryBean() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean(SpringAuthorizationCapture.CUSTOMIZER_BEAN, Object.class, Object::new);
            context.refresh();

            assertThat(new SpringAuthorizationCapture(context).get())
                    .isEqualTo(AuthorizationCapture.notRecorded(AuthorizationCapture.NO_OBSERVATION_REGISTRY));
        }
    }
}
