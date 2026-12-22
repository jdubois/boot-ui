package io.github.jdubois.bootui.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

import io.quarkus.test.QuarkusUnitTest;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

@SuppressWarnings("removal")
class BootUiMcpAllowlistStartupTest {
    @RegisterExtension
    static final QuarkusUnitTest application = new QuarkusUnitTest()
            .withApplicationRoot(archive -> archive.addAsResource(
                    new StringAsset("quarkus.http.test-port=0\nbootui.mcp.allowlist=\n"), "application.properties"))
            .assertException(error -> assertThat(error).hasStackTraceContaining("bootui.mcp.allowlist: empty tool"));

    @Test
    void rejectsEmptyAllowlistEvenWithMcpOff() {
        fail("An explicit empty allowlist must fail startup");
    }
}
