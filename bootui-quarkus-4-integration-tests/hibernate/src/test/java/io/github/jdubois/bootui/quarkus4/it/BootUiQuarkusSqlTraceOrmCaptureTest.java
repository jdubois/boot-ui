package io.github.jdubois.bootui.quarkus4.it;

import io.github.jdubois.bootui.conformance.BootUiHttpProbe;
import io.github.jdubois.bootui.conformance.QuarkusOrmSqlContract;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import java.net.URL;
import java.util.Map;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(BootUiQuarkusSqlTraceOrmCaptureTest.Probe.class)
class BootUiQuarkusSqlTraceOrmCaptureTest {
    public static class Probe implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "bootui.mcp.enabled",
                    "ON",
                    "bootui.read-only",
                    "true",
                    "quarkus.hibernate-orm.fetch.batch-size",
                    "0");
        }
    }

    @TestHTTPResource
    URL baseUrl;

    @Test
    void capturesOneExecutionPerOrmQuery() throws Exception {
        QuarkusOrmSqlContract.verify(new BootUiHttpProbe(baseUrl.toExternalForm()));
    }
}
