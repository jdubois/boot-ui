package io.github.jdubois.bootui.autoconfigure.insights;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.insights.AuthorizationCapture;
import io.micrometer.observation.ObservationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

class SpringAuthorizationCaptureTests {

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
