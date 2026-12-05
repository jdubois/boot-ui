package io.github.jdubois.bootui.engine.quarkussecurity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.MappingDto;
import io.github.jdubois.bootui.spi.QuarkusSecurityEndpoint;
import io.github.jdubois.bootui.spi.QuarkusSecurityEvidence;
import io.github.jdubois.bootui.spi.QuarkusSecurityPermission;
import io.github.jdubois.bootui.spi.QuarkusSecuritySnapshot;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Authentication;
import io.github.jdubois.bootui.spi.RestApiExposureProvider.Operation;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class QuarkusApiExposureTests {
    @Test
    void combinesEndpointAnnotationsAndPathPoliciesWithoutGuessing() {
        var snapshot = snapshot(
                Set.of(),
                List.of(
                        endpoint("/public", QuarkusSecurityEndpoint.Access.PERMIT),
                        endpoint("/protected", QuarkusSecurityEndpoint.Access.RESTRICTED),
                        endpoint("/unknown", QuarkusSecurityEndpoint.Access.UNKNOWN),
                        endpoint("/policy", QuarkusSecurityEndpoint.Access.UNANNOTATED)));
        when(snapshot.permissions())
                .thenReturn(List.of(new QuarkusSecurityPermission("protect", "/policy", "authenticated", "POST")));

        assertThat(QuarkusApiExposure.authentication(snapshot, routes("/public", "/protected", "/unknown", "/policy")))
                .containsEntry(new Operation("POST", "/public"), Authentication.PUBLIC)
                .containsEntry(new Operation("POST", "/protected"), Authentication.RESTRICTED)
                .containsEntry(new Operation("POST", "/unknown"), Authentication.UNKNOWN)
                .containsEntry(new Operation("POST", "/policy"), Authentication.RESTRICTED);
    }

    @Test
    void incompleteSecurityAndAmbiguousDeclarationsCannotClaimPublicAccess() {
        var incomplete =
                snapshot(Set.of("QS-AUTHZ-004"), List.of(endpoint("/public", QuarkusSecurityEndpoint.Access.PERMIT)));
        assertThat(QuarkusApiExposure.authentication(incomplete, routes("/public")))
                .isEmpty();

        var duplicate = snapshot(
                Set.of(),
                List.of(
                        endpoint("/public", QuarkusSecurityEndpoint.Access.PERMIT),
                        endpoint("/public", QuarkusSecurityEndpoint.Access.RESTRICTED)));
        assertThat(QuarkusApiExposure.authentication(duplicate, routes("/public")))
                .isEmpty();
    }

    @Test
    void defaultProtectionAppliesToUnannotatedEndpointsButNotExplicitPermit() {
        var snapshot = snapshot(
                Set.of(),
                List.of(
                        endpoint("/default", QuarkusSecurityEndpoint.Access.UNANNOTATED),
                        endpoint("/public", QuarkusSecurityEndpoint.Access.PERMIT)));
        when(snapshot.denyUnannotatedEndpoints()).thenReturn(true);
        assertThat(QuarkusApiExposure.authentication(snapshot, routes("/default", "/public")))
                .containsEntry(new Operation("POST", "/default"), Authentication.RESTRICTED)
                .containsEntry(new Operation("POST", "/public"), Authentication.PUBLIC);
    }

    private static QuarkusSecuritySnapshot snapshot(Set<String> unknown, List<QuarkusSecurityEndpoint> endpoints) {
        var snapshot = mock(QuarkusSecuritySnapshot.class);
        when(snapshot.evidence())
                .thenReturn(new QuarkusSecurityEvidence(unknown, List.of(), List.of(), endpoints, true));
        when(snapshot.permissions()).thenReturn(List.of());
        return snapshot;
    }

    private static QuarkusSecurityEndpoint endpoint(String path, QuarkusSecurityEndpoint.Access access) {
        return new QuarkusSecurityEndpoint(path, "POST", access, false);
    }

    private static List<MappingDto> routes(String... paths) {
        return java.util.Arrays.stream(paths)
                .map(path -> new MappingDto("POST", path, "example.Resource#method", null, null))
                .toList();
    }
}
