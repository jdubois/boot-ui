package io.github.jdubois.bootui.autoconfigure.restapi;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiAuthenticationProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;

class SpringApiExposureProviderTests {

    @Test
    void missingSpringdocAndLazyGroupsRemainUnavailableWithoutCreatingBeans() {
        var factory = new DefaultListableBeanFactory();
        var callbacks = new AtomicInteger();
        var lazyGroup = new RootBeanDefinition(Object.class);
        lazyGroup.setLazyInit(true);
        lazyGroup.setInstanceSupplier(() -> {
            callbacks.incrementAndGet();
            return new Object();
        });
        factory.registerBeanDefinition("multipleOpenApiWebMvcResource", lazyGroup);
        factory.registerSingleton("applicationFactory", new ArmedFactory(callbacks));
        RestApiAuthenticationProvider security =
                routes -> Map.of(new Operation("POST", "/test"), Authentication.PUBLIC);
        factory.registerSingleton("securityObservation", security);

        var provider = new SpringApiExposureProvider(factory);
        var route = new MappingDto("POST", "/test", "example.Controller#post", null, null);
        var observation = provider.observe(List.of(route));

        assertThat(observation.documentationAvailable()).isFalse();
        assertThat(observation.documentationComplete()).isFalse();
        assertThat(observation.documented()).isEmpty();
        assertThat(observation.authentication()).containsEntry(new Operation("POST", "/test"), Authentication.PUBLIC);
        assertThat(callbacks).hasValue(0);
        assertThat(factory.containsSingleton("multipleOpenApiWebMvcResource")).isFalse();
    }

    @Test
    void ambiguousAuthenticationProvidersStayUnknown() {
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("first", (RestApiAuthenticationProvider)
                routes -> Map.of(new Operation("POST", "/test"), Authentication.PUBLIC));
        factory.registerSingleton("second", (RestApiAuthenticationProvider)
                routes -> Map.of(new Operation("POST", "/test"), Authentication.RESTRICTED));

        var observation = new SpringApiExposureProvider(factory).observe(List.of());

        assertThat(observation.authentication()).isEmpty();
    }

    private record ArmedFactory(AtomicInteger callbacks) implements SmartFactoryBean<Object> {
        @Override
        public Object getObject() {
            callbacks.incrementAndGet();
            return new Object();
        }

        @Override
        public Class<?> getObjectType() {
            callbacks.incrementAndGet();
            return Object.class;
        }

        @Override
        public boolean supportsType(Class<?> requestedType) {
            callbacks.incrementAndGet();
            return false;
        }
    }
}
