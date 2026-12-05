package io.github.jdubois.bootui.spi;

import io.github.jdubois.bootui.core.dto.MappingDto;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Passive, framework-specific documentation and authorization observations for an explicit scan.
 * Implementations must not execute application handlers or authorization callbacks.
 */
public interface RestApiExposureProvider {

    Observation observe(List<MappingDto> routes);

    record Operation(String method, String path) {}

    enum Authentication {
        PUBLIC,
        RESTRICTED,
        UNKNOWN
    }

    record Observation(
            boolean documentationAvailable,
            boolean documentationComplete,
            Set<Operation> documented,
            Map<Operation, Authentication> authentication,
            String limitation) {
        public Observation {
            documentationComplete = documentationAvailable && documentationComplete;
            documented = documented == null ? Set.of() : Set.copyOf(documented);
            authentication = authentication == null ? Map.of() : Map.copyOf(authentication);
        }

        public static Observation unavailable(String limitation) {
            return new Observation(false, false, Set.of(), Map.of(), limitation);
        }
    }
}
