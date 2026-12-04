package io.github.jdubois.bootui.quarkus4.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.engine.security.WebSocketOriginObservation;
import jakarta.enterprise.inject.Instance;
import java.util.AbstractList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class QuarkusWebSocketOriginTests {
    @Test
    @SuppressWarnings("unchecked")
    void capturedEndpointsDoNotTreatEmptyOriginListsOrHttpCorsAsPolicyEvidence() {
        Instance<QuarkusWebSockets> captured = mock(Instance.class);
        when(captured.isResolvable()).thenReturn(true);
        when(captured.get())
                .thenReturn(new QuarkusWebSockets(
                        List.of(new RawWebSocketEndpoint("endpoint:/ws", "/ws", "example.Socket", null, List.of()))));
        var provider = new QuarkusWebSocketMetadataProvider(captured);
        var observation = provider.originObservation();
        assertThat(observation.complete()).isFalse();
        assertThat(observation.endpoints()).singleElement().satisfies(endpoint -> {
            assertThat(endpoint.path()).isEqualTo("/ws");
            assertThat(endpoint.policyKnown()).isFalse();
            assertThat(endpoint.wildcard()).isFalse();
        });
    }

    @Test
    void absentExtensionAndEmptyInventoryAreConfirmedAbsence() {
        assertThat(new QuarkusWebSocketMetadataProvider(null)
                        .originObservation()
                        .complete())
                .isTrue();
        assertThat(new QuarkusWebSocketMetadataProvider(null)
                        .originObservation()
                        .endpoints())
                .isEmpty();
    }

    @Test
    void emptyResolvedInventoryIsConfirmedAbsence() {
        var observation = new QuarkusWebSocketMetadataProvider(resolved(List.of())).originObservation();
        assertThat(observation.complete()).isTrue();
        assertThat(observation.failed()).isFalse();
        assertThat(observation.endpoints()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ambiguousInventoryIsUnavailableRatherThanAbsent() {
        Instance<QuarkusWebSockets> ambiguous = mock(Instance.class);
        when(ambiguous.isUnsatisfied()).thenReturn(false);
        when(ambiguous.isResolvable()).thenReturn(false);
        var observation = new QuarkusWebSocketMetadataProvider(ambiguous).originObservation();
        assertThat(observation.complete()).isFalse();
        assertThat(observation.endpoints()).isEmpty();
        verify(ambiguous, never()).get();
    }

    @Test
    @SuppressWarnings("unchecked")
    void inventoryBeyondTheEndpointCapStopsReadingAndIsIncomplete() {
        int cap = WebSocketOriginObservation.MAX_ENDPOINTS;
        var highestRead = new AtomicInteger(-1);
        List<RawWebSocketEndpoint> inventory = new AbstractList<>() {
            @Override
            public RawWebSocketEndpoint get(int index) {
                highestRead.accumulateAndGet(index, Math::max);
                return new RawWebSocketEndpoint(
                        "endpoint:/ws/" + index, "/ws/" + index, "example.Socket" + index, null, List.of());
            }

            @Override
            public int size() {
                return cap * 3;
            }
        };
        Instance<QuarkusWebSockets> captured = mock(Instance.class);
        when(captured.isResolvable()).thenReturn(true);
        when(captured.get()).thenReturn(new QuarkusWebSockets(List.of()) {
            @Override
            public List<RawWebSocketEndpoint> endpoints() {
                return inventory;
            }
        });
        var observation = new QuarkusWebSocketMetadataProvider(captured).originObservation();
        assertThat(highestRead).hasValue(cap);
        assertThat(observation.complete()).isFalse();
        assertThat(observation.endpoints()).hasSize(cap);
        assertThat(observation.endpoints().get(cap - 1).path()).isEqualTo("/ws/" + (cap - 1));
    }

    @SuppressWarnings("unchecked")
    private static Instance<QuarkusWebSockets> resolved(List<RawWebSocketEndpoint> endpoints) {
        Instance<QuarkusWebSockets> captured = mock(Instance.class);
        when(captured.isResolvable()).thenReturn(true);
        when(captured.get()).thenReturn(new QuarkusWebSockets(endpoints));
        return captured;
    }
}
