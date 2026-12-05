package io.github.jdubois.bootui.autoconfigure.security;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiAuthenticationProvider;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.core.env.Environment;

/** Reuses the servlet security model without requiring the Security Advisor controller to be initialized. */
public final class SpringServletApiExposureObserver implements RestApiAuthenticationProvider {
    private final SecurityScanner scanner;

    public SpringServletApiExposureObserver(ListableBeanFactory beanFactory, Environment environment) {
        scanner = new SecurityScanner(beanFactory, environment, Clock.systemUTC());
    }

    @Override
    public Map<Operation, Authentication> observe(List<MappingDto> routes) {
        return scanner.exposureAuthentication(routes);
    }
}
