package io.github.jdubois.bootui.autoconfigure.hibernate;

import io.github.jdubois.bootui.autoconfigure.web.AdvisorViolationsEndpoint;
import io.github.jdubois.bootui.core.dto.AdvisorRuleViolationsDto;
import io.github.jdubois.bootui.core.dto.HibernateReport;
import io.github.jdubois.bootui.engine.advisor.DismissedRulesStore;
import io.github.jdubois.bootui.engine.hibernate.HibernateScanner;
import io.github.jdubois.bootui.engine.hypersistence.OptimizerScope;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Serves the Hibernate Advisor panel.
 *
 * <p>{@code GET} returns the last advisor report (initially "not scanned"); {@code POST /scan} reads the
 * Hibernate/JPA metamodel and evaluates a bounded, static ruleset against mapped application
 * entities. The scan logic and retained snapshot live in the engine {@link HibernateScanner};
 * this controller applies the adapter's dismissed-rule ids on read.</p>
 *
 * <p>The Hibernate Statistics panel (live {@code SessionFactory} statistics) is a separate
 * Database-group panel served by {@link HibernateStatisticsController}, not this advisor.</p>
 */
@RestController
@ConditionalOnClass(name = {"jakarta.persistence.EntityManagerFactory", "org.hibernate.SessionFactory"})
@RequestMapping("${bootui.api-path:${bootui.path:/bootui}/api}/hibernate")
public class HibernateController implements AdvisorViolationsEndpoint {

    private final HibernateScanner scanner;

    private final DismissedRulesStore dismissedRules;

    private final SpringHypersistenceOptimizerIntegration optimizerIntegration;

    @Autowired
    public HibernateController(
            HibernateScanner scanner,
            DismissedRulesStore dismissedRules,
            SpringHypersistenceOptimizerIntegration optimizerIntegration) {
        this.scanner = scanner;
        this.dismissedRules = dismissedRules;
        this.optimizerIntegration = optimizerIntegration;
    }

    HibernateController(HibernateScanner scanner, DismissedRulesStore dismissedRules) {
        this(scanner, dismissedRules, null);
    }

    @GetMapping
    public HibernateReport hibernate() {
        return dismissedReport();
    }

    @PostMapping("/scan")
    public HibernateReport scan() {
        scanner.scan();
        return dismissedReport();
    }

    @Override
    public AdvisorRuleViolationsDto ruleViolations(String ruleId, String scanId, Integer offset, Integer limit) {
        return scanner.ruleViolations(
                ruleId, scanId, offset, limit, dismissedRules.snapshot().findings());
    }

    private HibernateReport dismissedReport() {
        DismissedRulesStore.Snapshot dismissed = dismissedRules.snapshot();
        HibernateReport report = dismissed.noteRequired()
                ? scanner.dismissedReport(dismissed.rules(), dismissed.findings(), true)
                : scanner.dismissedReport(dismissed.rules(), dismissed.findings());
        return optimizerIntegration == null
                ? report
                : report.withOptimizer(optimizerIntegration.report(OptimizerScope.HIBERNATE));
    }
}
