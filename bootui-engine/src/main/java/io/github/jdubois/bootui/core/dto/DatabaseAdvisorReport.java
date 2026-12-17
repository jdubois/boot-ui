package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Top-level report for the local Database Advisor panel. The results list contains violating
 * checks only, ordered by severity and impact.
 *
 * <p>Everything the scan could <em>not</em> establish is reported separately from the findings:
 * {@link #dataSources()} carries each datasource's read status, {@link #diagnostics()} carries per-datasource,
 * per-table, per-augmentation and per-rule problems, and {@link #truncated()} says whether a scan bound cut
 * the analysis short. None of them count as violations, so an incomplete scan is visible without being
 * mistaken for a clean one — or for a failing one.</p>
 *
 * @param rulesSkipped rules that could not run (no datasource of that dialect, unreadable catalog data)
 * @param rulesErrored rules that failed while evaluating
 * @param truncated whether any scan bound (tables, columns, indexes, catalog rows, time) was reached
 * @param suppression what findings dismissed one by one do to this report; empty until the developer dismisses one
 * @param optimizer database server, JDBC Driver, and connection pool findings from an existing Hypersistence Optimizer
 *     instance, or {@code null} when not attached; the JSON member remains present with a {@code null} value
 */
public record DatabaseAdvisorReport(
        boolean localOnly,
        String disclaimer,
        List<String> dataSourceNames,
        List<DatabaseAdvisorDataSourceDto> dataSources,
        int tablesAnalyzed,
        int rulesEvaluated,
        int violationsFound,
        int rulesSkipped,
        int rulesErrored,
        boolean truncated,
        List<DatabaseAdvisorSeverityCountDto> severityCounts,
        DatabaseAdvisorScanStatusDto scan,
        List<DatabaseAdvisorRuleResultDto> results,
        List<DatabaseAdvisorDiagnosticDto> diagnostics,
        AdvisorEvidenceDto evidence,
        AdvisorViolationDetailsDto violationDetails,
        AdvisorSuppressionDto suppression,
        OptimizerReportDto optimizer) {

    public DatabaseAdvisorReport {
        evidence = evidence == null ? AdvisorEvidenceDto.unknown() : evidence;
        violationDetails = violationDetails == null ? AdvisorViolationDetailsDto.unknown() : violationDetails;
        suppression = suppression == null ? AdvisorSuppressionDto.none() : suppression;
        dataSourceNames = DtoCollections.immutableCopy(dataSourceNames);
        dataSources = DtoCollections.immutableCopy(dataSources);
        severityCounts = DtoCollections.immutableCopy(severityCounts);
        results = DtoCollections.immutableCopy(results);
        diagnostics = DtoCollections.immutableCopy(diagnostics);
    }

    public DatabaseAdvisorReport(
            boolean localOnly,
            String disclaimer,
            List<String> dataSourceNames,
            List<DatabaseAdvisorDataSourceDto> dataSources,
            int tablesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            int rulesSkipped,
            int rulesErrored,
            boolean truncated,
            List<DatabaseAdvisorSeverityCountDto> severityCounts,
            DatabaseAdvisorScanStatusDto scan,
            List<DatabaseAdvisorRuleResultDto> results,
            List<DatabaseAdvisorDiagnosticDto> diagnostics,
            AdvisorEvidenceDto evidence,
            AdvisorViolationDetailsDto violationDetails,
            AdvisorSuppressionDto suppression) {
        this(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                null);
    }

    public DatabaseAdvisorReport(
            boolean localOnly,
            String disclaimer,
            List<String> dataSourceNames,
            List<DatabaseAdvisorDataSourceDto> dataSources,
            int tablesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            int rulesSkipped,
            int rulesErrored,
            boolean truncated,
            List<DatabaseAdvisorSeverityCountDto> severityCounts,
            DatabaseAdvisorScanStatusDto scan,
            List<DatabaseAdvisorRuleResultDto> results,
            List<DatabaseAdvisorDiagnosticDto> diagnostics,
            AdvisorEvidenceDto evidence,
            AdvisorViolationDetailsDto violationDetails) {
        this(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                null);
    }

    public DatabaseAdvisorReport(
            boolean localOnly,
            String disclaimer,
            List<String> dataSourceNames,
            List<DatabaseAdvisorDataSourceDto> dataSources,
            int tablesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            int rulesSkipped,
            int rulesErrored,
            boolean truncated,
            List<DatabaseAdvisorSeverityCountDto> severityCounts,
            DatabaseAdvisorScanStatusDto scan,
            List<DatabaseAdvisorRuleResultDto> results,
            List<DatabaseAdvisorDiagnosticDto> diagnostics,
            AdvisorEvidenceDto evidence) {
        this(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                null,
                null,
                null);
    }

    public DatabaseAdvisorReport withViolationDetails(AdvisorViolationDetailsDto violationDetails) {
        return new DatabaseAdvisorReport(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                optimizer);
    }

    public DatabaseAdvisorReport withSuppression(
            int violationsFound,
            List<DatabaseAdvisorSeverityCountDto> severityCounts,
            DatabaseAdvisorScanStatusDto scan,
            List<DatabaseAdvisorRuleResultDto> results,
            AdvisorSuppressionDto suppression) {
        return new DatabaseAdvisorReport(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                optimizer);
    }

    public DatabaseAdvisorReport withOptimizer(OptimizerReportDto optimizer) {
        return new DatabaseAdvisorReport(
                localOnly,
                disclaimer,
                dataSourceNames,
                dataSources,
                tablesAnalyzed,
                rulesEvaluated,
                violationsFound,
                rulesSkipped,
                rulesErrored,
                truncated,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                optimizer);
    }
}
