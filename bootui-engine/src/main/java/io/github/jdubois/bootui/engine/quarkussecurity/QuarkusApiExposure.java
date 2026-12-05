package io.github.jdubois.bootui.engine.quarkussecurity;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reuses the Security Advisor's supported JAX-RS permission evidence without executing policies. */
public final class QuarkusApiExposure {
    private QuarkusApiExposure() {}

    public static Map<Operation, Authentication> authentication(
            QuarkusSecuritySnapshot snapshot, List<MappingDto> routes) {
        if (snapshot == null
                || !snapshot.evidence().endpointMetadata()
                || snapshot.evidence().unknownRules().contains("QS-AUTHZ-004")
                || snapshot.evidence().violationOnlyRules().contains("QS-AUTHZ-004")
                || !snapshot.evidence().failures().isEmpty()) return Map.of();

        Map<Operation, Authentication> result = new LinkedHashMap<>();
        for (MappingDto route : routes) {
            Operation key = new Operation(route.method(), route.pattern());
            List<QuarkusSecurityEndpoint> matches = snapshot.evidence().endpoints().stream()
                    .filter(endpoint ->
                            key.method().equals(endpoint.method()) && key.path().equals(endpoint.path()))
                    .toList();
            if (matches.size() != 1) continue;
            QuarkusSecurityEndpoint endpoint = matches.get(0);
            QuarkusPermissionEvidence.Decision permission =
                    QuarkusPermissionEvidence.decision(snapshot.permissions(), endpoint);
            Authentication outcome;
            if (permission == QuarkusPermissionEvidence.Decision.RESTRICTED
                    || endpoint.access() == QuarkusSecurityEndpoint.Access.RESTRICTED
                    || endpoint.access() == QuarkusSecurityEndpoint.Access.UNANNOTATED
                            && (snapshot.defaultRolesAllowed() || snapshot.denyUnannotatedEndpoints())) {
                outcome = Authentication.RESTRICTED;
            } else if (permission == QuarkusPermissionEvidence.Decision.PUBLIC
                    && (endpoint.access() == QuarkusSecurityEndpoint.Access.PERMIT
                            || endpoint.access() == QuarkusSecurityEndpoint.Access.UNANNOTATED)) {
                outcome = Authentication.PUBLIC;
            } else {
                outcome = Authentication.UNKNOWN;
            }
            result.put(key, outcome);
        }
        return Map.copyOf(result);
    }
}
