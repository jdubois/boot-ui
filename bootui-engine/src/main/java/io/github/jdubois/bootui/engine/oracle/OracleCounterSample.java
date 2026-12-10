package io.github.jdubois.bootui.engine.oracle;

import io.github.jdubois.bootui.core.dto.OracleMetricDto;
import io.github.jdubois.bootui.core.dto.OracleWaitEventDto;
import java.util.List;

record OracleCounterSample(
        long startedAt,
        long observedAt,
        String instanceNumber,
        String startupTimeIso,
        String containerId,
        String containerName,
        String pdbOpenTimeIso,
        List<OracleMetricDto> vitalSigns,
        List<OracleMetricDto> timeModel,
        List<OracleWaitEventDto> waitEvents) {

    OracleCounterSample {
        vitalSigns = List.copyOf(vitalSigns);
        timeModel = List.copyOf(timeModel);
        waitEvents = List.copyOf(waitEvents);
    }

    boolean hasBaselineIdentity() {
        if (instanceNumber == null
                || instanceNumber.isBlank()
                || startupTimeIso == null
                || startupTimeIso.isBlank()
                || containerId == null
                || containerId.isBlank()) {
            return false;
        }
        // Multitenant PDB counters reset on PDB close/reopen without changing instance startup_time.
        return "0".equals(containerId)
                || "1".equals(containerId)
                || (pdbOpenTimeIso != null && !pdbOpenTimeIso.isBlank());
    }

    String serverIdentity() {
        return instanceNumber
                + "\u0000"
                + startupTimeIso
                + "\u0000"
                + containerId
                + "\u0000"
                + (containerName == null ? "" : containerName)
                + "\u0000"
                + (pdbOpenTimeIso == null ? "" : pdbOpenTimeIso);
    }
}
