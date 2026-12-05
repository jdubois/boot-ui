package io.github.jdubois.bootui.autoconfigure.reactive;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.autoconfigure.safety.NativeForwarding;
import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

class ReactivePeerAddressTests {

    @Test
    void unwrapsFrameworkDecoratorToRawTransportAddressWhenNativeForwardingIsDisabled() {
        MockServerHttpRequest raw = MockServerHttpRequest.get("/bootui/api/panels")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 51234))
                .header("Host", "localhost:8081")
                .build();
        var decorated = new ServerHttpRequestDecorator(raw) {
            @Override
            public InetSocketAddress getRemoteAddress() {
                return new InetSocketAddress("192.0.2.25", 8081);
            }
        };

        assertThat(ReactivePeerAddress.remoteAddress(decorated, false)).isEqualTo("127.0.0.1");
        assertThat(ReactivePeerAddress.hostAuthority(decorated)).isEqualTo("localhost:8081");
    }

    @ParameterizedTest
    @ValueSource(strings = {"web-server", "WEB-SERVER", "WEB_SERVER", " web-server "})
    void boot42WebServerForwardedStrategyFailsClosedWithoutVerifiedNettyChannelPeer(String strategy) {
        MockEnvironment environment =
                new MockEnvironment().withProperty("server.request.header.forwarded.strategy", strategy);
        MockServerHttpRequest request = MockServerHttpRequest.get("/bootui/api/panels")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 51234))
                .build();

        assertThat(NativeForwarding.enabled(environment)).isTrue();
        assertThat(ReactivePeerAddress.remoteAddress(request, NativeForwarding.enabled(environment)))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"framework", "none"})
    void boot42FrameworkAndNoneStrategiesAllowNonNativeTransportAndOverrideLegacyNative(String strategy) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.request.header.forwarded.strategy", strategy)
                .withProperty("server.forward-headers-strategy", "native");
        MockServerHttpRequest request = MockServerHttpRequest.get("/bootui/api/panels")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 51234))
                .build();

        assertThat(NativeForwarding.enabled(environment)).isFalse();
        assertThat(ReactivePeerAddress.remoteAddress(request, NativeForwarding.enabled(environment)))
                .isEqualTo("127.0.0.1");
    }

    @Test
    void legacyNativeStrategyStillFailsClosedWhenBoot42PropertyIsUnset() {
        MockEnvironment environment = new MockEnvironment().withProperty("server.forward-headers-strategy", "native");
        MockServerHttpRequest request = MockServerHttpRequest.get("/bootui/api/panels")
                .remoteAddress(new InetSocketAddress("127.0.0.1", 51234))
                .build();

        assertThat(NativeForwarding.enabled(environment)).isTrue();
        assertThat(ReactivePeerAddress.remoteAddress(request, NativeForwarding.enabled(environment)))
                .isNull();
    }

    @Test
    void warningMessageRecommendsBootVersionAppropriateForwardedStrategyProperty() {
        assertThat(ReactivePeerAddress.warningMessage("4.2.0"))
                .contains("server.request.header.forwarded.strategy=framework")
                .doesNotContain("server.forward-headers-strategy");
        for (String olderOrUnknown : new String[] {"4.1.2", "4.0.8", null}) {
            assertThat(ReactivePeerAddress.warningMessage(olderOrUnknown))
                    .as("bootVersion=" + olderOrUnknown)
                    .contains("server.forward-headers-strategy=FRAMEWORK")
                    .doesNotContain("server.request.header.forwarded.strategy");
        }
    }
}
