package io.github.jdubois.bootui.standalone;

import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.ArchitectureReport;
import io.github.jdubois.bootui.core.dto.DismissedRulesDto;
import io.github.jdubois.bootui.core.dto.MemoryReport;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolationException;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.architecture.ArchitecturePlatform;
import io.github.jdubois.bootui.engine.architecture.ArchitectureScanner;
import io.github.jdubois.bootui.engine.memory.MemoryScanner;
import io.github.jdubois.bootui.engine.threads.ThreadDumpService;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;

final class StandaloneAdvisors {
    private static final Pattern DETAILS = Pattern.compile("/(memory|architecture)/rules/([^/]+)/violations");
    private final DismissedRulesStore dismissed;
    private final MemoryScanner memory;
    private final ArchitectureScanner architecture;

    StandaloneAdvisors(StandaloneSettings settings, ThreadDumpService threads, boolean architectureAvailable) {
        var source = settings.source();
        var file = Path.of(source.get("bootui.overrides-file", ".bootui/application-bootui.properties"));
        dismissed = new DismissedRulesStore(
                file.getParent() == null ? Path.of(".bootui", "boot-ui.yml") : file.resolveSibling("boot-ui.yml"));
        int retention = source.positive("bootui.advisors.max-retained-violations", 10_000);
        memory = MemoryScanner.create(threads, Clock.systemUTC(), source.flag("bootui.memory.include-histogram", true));
        memory.setViolationRetentionLimit(() -> retention);
        if (architectureAvailable) {
            architecture = ArchitectureScanner.usingClasspath(
                    () -> List.of(settings.basePackage()), ArchitecturePlatform.STANDALONE, Clock.systemUTC());
            architecture.setViolationRetentionLimit(() -> retention);
        } else {
            architecture = null;
        }
    }

    MemoryReport memory(boolean scan, Boolean histogram) {
        return memory.applyDismissals(scan ? memory.scan(histogram) : memory.lastReport(), dismissed.load());
    }

    ArchitectureReport architecture(boolean scan) {
        return architecture.applyDismissals(scan ? architecture.scan() : architecture.lastReport(), dismissed.load());
    }

    AdvisorRuleViolationsDto violations(String advisor, String id, String scanId, Integer offset, Integer limit) {
        return switch (advisor) {
            case "memory" -> memory.ruleViolations(id, scanId, offset, limit);
            case "architecture" -> architecture.ruleViolations(id, scanId, offset, limit);
            default -> throw new IllegalArgumentException("Unknown advisor");
        };
    }

    Object handle(StandaloneRequest request) {
        boolean get = request.method().equals("GET");
        boolean scan = request.method().equals("POST");
        String path = request.path();
        if ((get && path.equals("/memory")) || (scan && path.equals("/memory/scan"))) {
            return memory(scan, get ? null : MemoryScanner.parseIncludeHistogram(request.parameters()));
        }
        if (architecture != null
                && ((get && path.equals("/architecture")) || (scan && path.equals("/architecture/scan")))) {
            return architecture(scan);
        }
        var details = DETAILS.matcher(path);
        if (get && details.matches()) {
            String id = details.group(2);
            String scanId = request.param("scanId");
            Integer offset = AdvisorViolationException.parseInteger(request.param("offset"), "offset");
            Integer limit = AdvisorViolationException.parseInteger(request.param("limit"), "limit");
            return violations(details.group(1), id, scanId, offset, limit);
        }
        if (path.startsWith("/dismissed-rules/") && (scan || request.method().equals("DELETE"))) {
            String id = path.substring("/dismissed-rules/".length());
            boolean known = id.startsWith("MEM-")
                    ? memory.lastReport().results().stream().anyMatch(r -> r.id().equals(id))
                    : architecture != null
                            && architecture.lastReport().results().stream().anyMatch(r -> r.id().equals(id));
            if (!known) throw new AdvisorViolationException(404, "No such rule in the current scan.");
            return new DismissedRulesDto(List.copyOf(scan ? dismissed.dismiss(id) : dismissed.restore(id)));
        }
        return null;
    }
}
