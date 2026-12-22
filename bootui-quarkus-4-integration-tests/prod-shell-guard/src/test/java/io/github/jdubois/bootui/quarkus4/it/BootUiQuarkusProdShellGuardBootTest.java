package io.github.jdubois.bootui.quarkus4.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.BootUiHttpProbe.Response;
import io.github.jdubois.bootui.engine.safety.BootUiSecurityHeaders;
import io.quarkus.test.QuarkusProdModeTest;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.Map;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

/**
 * Runs in a genuine {@link io.quarkus.runtime.LaunchMode#NORMAL} (production) process rather than
 * {@code LaunchMode.TEST} — every {@code @QuarkusTest} elsewhere in the {@code bootui-quarkus-integration-tests}
 * reactor can only exercise {@code LaunchMode.TEST}. {@link QuarkusProdModeTest} is the standard Quarkus
 * extension-author mechanism for exactly this: it builds a real production artifact (using this module's own
 * resolved dependencies, so {@code bootui-quarkus}/{@code bootui-ui} are included automatically, exactly as
 * they would be for a real host application) and, with {@code setRun(true)}, launches it as a real
 * {@code java -jar} subprocess, waiting for the "Installed features" startup line before handing control back
 * to the test.
 *
 * <p>This proves the fix end-to-end: without {@code BootUiProdShellGuardFilter}, the private
 * {@code GET /host/bootui/} mount in this exact setup would return {@code 200} with the shared Vue shell's
 * {@code index.html} (that <em>is</em> what
 * {@code BootUiQuarkusTracerBulletSmokeTest} asserts happens under {@code LaunchMode.TEST}, and the static
 * handler serving it is wired identically in production — that is the whole bug). Here, in a real
 * {@code LaunchMode.NORMAL} process, it must be a plain {@code 404} instead.
 *
 * <p><b>Why this class lives in its own module.</b> Quarkus's test framework tracks which test mechanism is in
 * use per JUnit Platform launcher session (i.e. per Surefire fork) and refuses to mix them:
 * {@code io.quarkus.test.ExclusivityChecker} throws {@code IllegalStateException} if a
 * {@code QuarkusTestExtension}-based test ({@code @QuarkusTest}, used throughout {@code base} and every other
 * sibling module) and a {@link QuarkusProdModeTest}-based test run in the same JVM. So this class cannot live
 * alongside {@code base}'s {@code @QuarkusTest} classes — {@code bootui-quarkus-prod-shell-guard-integration-tests}
 * exists solely to give it an isolated Surefire fork.
 *
 * <p>The production process also uses a non-default Quarkus root, UI path, and independently configured API path,
 * proving that all public and private surfaces stay dark after composition. It runs on a dedicated free port
 * rather than the default {@code 8081} to avoid any ambiguity with
 * the port other modules' {@code @QuarkusTest}s bind to. A minimal {@code application.properties} is supplied
 * explicitly via {@link StringAsset} (naming the app) so the build is self-contained and not dependent on any
 * incidental classpath resource.
 */
class BootUiQuarkusProdShellGuardBootTest {

    private static final int PORT = selectPort();

    private static int selectPort() {
        try (ServerSocket preferred = new ServerSocket(8083)) {
            return preferred.getLocalPort();
        } catch (IOException busy) {
            try (ServerSocket ephemeral = new ServerSocket(0)) {
                return ephemeral.getLocalPort();
            } catch (IOException ex) {
                throw new IllegalStateException("Unable to reserve a local port for QuarkusProdModeTest", ex);
            }
        }
    }

    @RegisterExtension
    static final QuarkusProdModeTest config = new QuarkusProdModeTest()
            .withApplicationRoot(jar -> jar.add(new StringAsset("""
                            quarkus.application.name=bootui-quarkus-prod-shell-guard-it
                            quarkus.http.root-path=/host
                            bootui.path=/dev-console
                            bootui.api-path=/internal/bootui-api
                            """), "application.properties"))
            .setApplicationName("bootui-quarkus-prod-shell-guard-it")
            .setRuntimeProperties(Map.of("quarkus.http.port", String.valueOf(PORT)))
            .setRun(true);

    private BootUiHttpProbe probe() {
        return new BootUiHttpProbe("http://localhost:" + PORT);
    }

    @Test
    void productionShellDirectoryIndexIs404() {
        Response response = probe().get("/host/dev-console/");
        assertThat(response.status())
                .as("the configured UI path must be a plain 404 in production")
                .isEqualTo(404);
        assertThat(response.header(BootUiSecurityHeaders.CONTENT_SECURITY_POLICY))
                .isEqualTo(BootUiSecurityHeaders.CSP_VALUE);
        assertThat(response.header(BootUiSecurityHeaders.CACHE_CONTROL)).isEqualTo(BootUiSecurityHeaders.NO_CACHE);
    }

    @Test
    void productionShellNoTrailingSlashIs404() {
        // Also proves QuarkusIndexResource (the dev/test shell JAX-RS resource) is
        // correctly absent here: it is only ever discovered by the launch-mode-gated registerConsole build
        // step, so there is nothing for the guard filter to be "backing up" on this path in production.
        Response response = probe().get("/host/dev-console");
        assertThat(response.status())
                .as("the configured UI path without a trailing slash must be a plain 404 in production")
                .isEqualTo(404);
    }

    @Test
    void productionStaticAssetIs404() {
        Response response = probe().get("/host/bootui/index.html");
        assertThat(response.status())
                .as("the private classpath mount must be a plain 404 in production, not the shell asset")
                .isEqualTo(404);
    }

    @Test
    void productionHashedLookingAsset404IsNotImmutable() {
        Response response = probe().get("/host/bootui/assets/missing-C2x2BcDS.js");
        assertThat(response.status()).isEqualTo(404);
        assertThat(response.header(BootUiSecurityHeaders.CACHE_CONTROL)).isEqualTo(BootUiSecurityHeaders.NO_CACHE);
        assertThat(response.header(BootUiSecurityHeaders.PRAGMA)).isEqualTo(BootUiSecurityHeaders.PRAGMA_NO_CACHE);
    }

    @Test
    void productionApiSurfaceIs404() {
        // Already unreachable in production because nothing registers it (registerConsole is skipped
        // entirely), but asserted here too so this test pins the guard's full-surface coverage, not just
        // the static-shell gap it was written to close.
        Response response = probe().get("/host/internal/bootui-api/overview");
        assertThat(response.status())
                .as("the independently configured API path must be a plain 404 in production")
                .isEqualTo(404);
    }

    @Test
    void mavenHistoryAndAdvisorStayDarkAtConfiguredAndDefaultMounts() {
        for (String api : java.util.List.of("/host/internal/bootui-api", "/host/bootui/api", "/bootui/api")) {
            assertThat(probe().get(api + "/build").status()).as(api).isEqualTo(404);
            assertThat(probe().get(api + "/build-advisor").status()).as(api).isEqualTo(404);
            assertThat(probe().post(api + "/build-advisor/scan", Map.of()).status())
                    .as(api)
                    .isEqualTo(404);
        }
    }

    @Test
    void mysqlCachedAndActionEndpointsStayDarkAtBothConfiguredAndDefaultMounts() {
        for (String api : java.util.List.of("/host/internal/bootui-api", "/host/bootui/api", "/bootui/api")) {
            assertThat(probe().get(api + "/mysql").status()).as(api).isEqualTo(404);
            assertThat(probe().post(api + "/mysql/read", Map.of("Content-Type", "application/json"))
                            .status())
                    .as(api)
                    .isEqualTo(404);
        }
    }

    @Test
    void oracleCachedAndActionEndpointsStayDarkAtBothConfiguredAndDefaultMounts() {
        for (String api : java.util.List.of("/host/internal/bootui-api", "/host/bootui/api", "/bootui/api")) {
            assertThat(probe().get(api + "/oracle").status()).as(api).isEqualTo(404);
            assertThat(probe().post(api + "/oracle/read", Map.of("Content-Type", "application/json"))
                            .status())
                    .as(api)
                    .isEqualTo(404);
        }
    }
}
