package io.github.jdubois.bootui.engine.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class McpUntrustedFramingTests {

    @Test
    void markersShareOneFreshNonce() {
        String nonce = McpUntrustedFraming.newNonce();
        assertThat(nonce).matches("[0-9a-f]{32}");
        assertThat(McpUntrustedFraming.newNonce()).isNotEqualTo(nonce);
        String end = McpUntrustedFraming.end(nonce);
        assertThat(end).isEqualTo("BOOTUI-UNTRUSTED-DATA-END " + nonce);
        assertThat(McpUntrustedFraming.begin(nonce))
                .startsWith("BOOTUI-UNTRUSTED-DATA-BEGIN " + nonce + ". ")
                .endsWith(end + ".");
    }
}
