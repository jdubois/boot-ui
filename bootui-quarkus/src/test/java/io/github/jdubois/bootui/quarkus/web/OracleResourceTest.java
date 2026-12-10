package io.github.jdubois.bootui.quarkus.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.jdubois.bootui.core.dto.OracleInsightReport;
import io.github.jdubois.bootui.engine.oracle.OracleInsightService;
import io.smallrye.common.annotation.Blocking;
import org.junit.jupiter.api.Test;

class OracleResourceTest {

    @Test
    void cachedGetAndExplicitReadDelegateToTheSameEngineCache() {
        OracleInsightService service = mock(OracleInsightService.class);
        OracleInsightReport cached = mock(OracleInsightReport.class);
        OracleInsightReport collected = mock(OracleInsightReport.class);
        when(service.report()).thenReturn(cached);
        when(service.read()).thenReturn(collected);
        OracleResource resource = new OracleResource(service);

        assertThat(resource.oracle()).isSameAs(cached);
        verify(service).report();
        assertThat(resource.read()).isSameAs(collected);
        verify(service).read();
        verifyNoMoreInteractions(service);
    }

    @Test
    void onlyTheExternalReadRunsOnTheBlockingWorker() throws Exception {
        assertThat(OracleResource.class.getMethod("read").isAnnotationPresent(Blocking.class))
                .isTrue();
        assertThat(OracleResource.class.getMethod("oracle").isAnnotationPresent(Blocking.class))
                .isFalse();
    }
}
