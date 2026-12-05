package io.github.jdubois.bootui.autoconfigure.safety;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;

class ServletPeerAddressTests {

    @Test
    void unwrapsFrameworkHeadersButPrefersConnectorPeerOverNativeRewriting() {
        MockHttpServletRequest nativeRequest = new MockHttpServletRequest();
        nativeRequest.setRemoteAddr("127.0.0.1");
        nativeRequest.setAttribute(ServletPeerAddress.ATTRIBUTE, "192.0.2.10");
        var wrapped = new HttpServletRequestWrapper(nativeRequest) {
            @Override
            public String getRemoteAddr() {
                return "::1";
            }
        };
        assertThat(new ServletPeerAddress(true).remoteAddress(wrapped)).isEqualTo("192.0.2.10");
    }

    @Test
    void unknownNativeTransportFailsClosedWhileOrdinaryServletTransportStillWorks() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");
        assertThat(new ServletPeerAddress(true).remoteAddress(request)).isNull();
        assertThat(new ServletPeerAddress(false).remoteAddress(request)).isEqualTo("127.0.0.1");
    }

    @Test
    void cloudDefaultIsNativeUnlessExplicitlyOverridden() {
        MockEnvironment environment = new MockEnvironment().withProperty("spring.main.cloud-platform", "HEROKU");
        assertThat(NativeForwarding.enabled(environment)).isTrue();
        environment.setProperty("server.forward-headers-strategy", "FRAMEWORK");
        assertThat(NativeForwarding.enabled(environment)).isFalse();

        MockEnvironment boot42Cloud = new MockEnvironment().withProperty("spring.main.cloud-platform", "HEROKU");
        boot42Cloud.setProperty("server.request.header.forwarded.strategy", "framework");
        assertThat(NativeForwarding.enabled(boot42Cloud)).isFalse();
        boot42Cloud.setProperty("server.request.header.forwarded.strategy", "none");
        assertThat(NativeForwarding.enabled(boot42Cloud)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"web-server", "WEB-SERVER", "WEB_SERVER", " web-server "})
    void boot42WebServerStrategyRequiresAVerifiedPeerAndOverridesLegacySetting(String strategy) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.request.header.forwarded.strategy", strategy)
                .withProperty("server.forward-headers-strategy", "FRAMEWORK");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertThat(NativeForwarding.enabled(environment)).isTrue();
        assertThat(new ServletPeerAddress(NativeForwarding.enabled(environment)).remoteAddress(request))
                .isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"framework", "FRAMEWORK", "none", "NONE"})
    void boot42ExplicitNonNativeStrategyOverridesLegacyNativeSetting(String strategy) {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("server.request.header.forwarded.strategy", strategy)
                .withProperty("server.forward-headers-strategy", "native");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertThat(NativeForwarding.enabled(environment)).isFalse();
        assertThat(new ServletPeerAddress(NativeForwarding.enabled(environment)).remoteAddress(request))
                .isEqualTo("127.0.0.1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"NATIVE", " native "})
    void nativeStrategyRequiresAVerifiedPeerDespiteSurroundingWhitespace(String strategy) {
        MockEnvironment environment = new MockEnvironment().withProperty("server.forward-headers-strategy", strategy);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("127.0.0.1");

        assertThat(new ServletPeerAddress(NativeForwarding.enabled(environment)).remoteAddress(request))
                .isNull();
    }

    @Test
    void warningMessageRecommendsConsumerBootVersionForwardedStrategyProperty() {
        assertThat(ServletPeerAddress.warningMessage("4.2.0"))
                .contains("server.request.header.forwarded.strategy=framework")
                .doesNotContain("server.forward-headers-strategy");
        assertThat(ServletPeerAddress.warningMessage("4.2.1-SNAPSHOT"))
                .contains("server.request.header.forwarded.strategy=framework");
        for (String olderOrUnknown : new String[] {"4.1.2", "4.0.8", null, "", "unknown"}) {
            assertThat(ServletPeerAddress.warningMessage(olderOrUnknown))
                    .as("bootVersion=" + olderOrUnknown)
                    .contains("server.forward-headers-strategy=FRAMEWORK")
                    .doesNotContain("server.request.header.forwarded.strategy");
        }
    }
}
