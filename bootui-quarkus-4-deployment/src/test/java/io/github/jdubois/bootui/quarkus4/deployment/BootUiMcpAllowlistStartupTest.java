package io.github.jdubois.bootui.quarkus4.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import io.quarkus.test.QuarkusExtensionTest;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

class BootUiMcpAllowlistStartupTest {
    @RegisterExtension
    static final QuarkusExtensionTest application = new QuarkusExtensionTest()
            .withApplicationRoot(archive -> archive.addAsResource(
                    new StringAsset("quarkus.http.test-port=0\nbootui.mcp.allowlist=\n"), "application.properties"))
            .assertException(error -> assertThat(error).hasStackTraceContaining("bootui.mcp.allowlist: empty tool"));

    @Test
    void rejectsEmptyAllowlistEvenWithMcpOff() {
        fail("An explicit empty allowlist must fail startup");
    }
}
