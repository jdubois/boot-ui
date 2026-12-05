package io.github.jdubois.bootui.spi;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.List;
import java.util.Map;

/** Passive authentication evidence for the routes retained in an explicit exposure scan. */
public interface RestApiAuthenticationProvider {
    Map<Operation, Authentication> observe(List<MappingDto> routes);
}
