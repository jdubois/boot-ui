package io.github.jdubois.bootui.autoconfigure.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

import io.github.jdubois.bootui.core.dto.DevToolsActionResult;
import io.github.jdubois.bootui.core.dto.DevToolsPropertyDefaultDto;
import io.github.jdubois.bootui.core.dto.DevToolsStatus;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

class DevToolsControllerTests {

    private static DevToolsStatus sampleStatus(boolean restartAvailable, String unavailableReason) {
        return new DevToolsStatus(
                true,
                restartAvailable,
                unavailableReason,
                false,
                restartAvailable,
                unavailableReason,
                restartAvailable ? 2 : 0,
                1000L,
                400L,
                null,
                false,
                true,
                true,
                null,
                false,
                List.of(new DevToolsPropertyDefaultDto("spring.web.resources.chain.cache", "false", false, true)));
    }

    @Test
    void reportsDevToolsStatus() throws Exception {
        MockMvc mvc = standaloneSetup(new DevToolsController(new StubDevToolsBridge(
                        sampleStatus(true, null), new DevToolsActionResult("restart", "scheduled", "ok"))))
                .build();

        mvc.perform(get("/bootui/api/devtools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.devToolsPresent").value(true))
                .andExpect(jsonPath("$.restartAvailable").value(true))
                .andExpect(jsonPath("$.restartPending").value(false))
                .andExpect(jsonPath("$.automaticRestartEnabled").value(true))
                .andExpect(jsonPath("$.watchedClasspathEntries").value(2))
                .andExpect(jsonPath("$.pollIntervalMillis").value(1000))
                .andExpect(jsonPath("$.quietPeriodMillis").value(400))
                .andExpect(jsonPath("$.propertyDefaultsActive").value(true))
                .andExpect(jsonPath("$.propertyDefaults[0].name").value("spring.web.resources.chain.cache"))
                .andExpect(jsonPath("$.propertyDefaults[0].effective").value(true));
    }

    @Test
    void restartRequiresConfirmation() throws Exception {
        MockMvc mvc = standaloneSetup(new DevToolsController(new StubDevToolsBridge(
                        sampleStatus(true, null), new DevToolsActionResult("restart", "scheduled", "ok"))))
                .build();

        mvc.perform(post("/bootui/api/devtools/restart")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirm\":false}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value("confirmation_required"));
    }

    @Test
    void schedulesRestartWhenConfirmed() throws Exception {
        MockMvc mvc = standaloneSetup(new DevToolsController(new StubDevToolsBridge(
                        sampleStatus(true, null),
                        new DevToolsActionResult("restart", "scheduled", "Restart scheduled."))))
                .build();

        mvc.perform(post("/bootui/api/devtools/restart")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirm\":true}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.action").value("restart"))
                .andExpect(jsonPath("$.status").value("scheduled"));
    }

    @Test
    void returnsConflictWhenRestartUnavailable() throws Exception {
        MockMvc mvc = standaloneSetup(new DevToolsController(new StubDevToolsBridge(
                        sampleStatus(false, "no restart"),
                        new DevToolsActionResult("restart", "unavailable", "no restart"))))
                .build();

        mvc.perform(post("/bootui/api/devtools/restart")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirm\":true}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value("unavailable"))
                .andExpect(jsonPath("$.message").value("no restart"));
    }

    private record StubDevToolsBridge(DevToolsStatus status, DevToolsActionResult restartResult)
            implements DevToolsBridge {

        @Override
        public DevToolsActionResult scheduleRestart() {
            return restartResult;
        }
    }
}
