package io.github.jdubois.bootui.core.dto;

import java.util.List;

/**
 * Top-level report for the local Hibernate Advisor panel. The results list contains violating
 * checks only, ordered by severity and impact. {@link #diagnostics()} lists rule evaluations that failed or lacked
 * required evidence and discovery gaps, so a {@code PARTIAL} scan is explainable member by member. It holds at most
 * 200 entries; when capped, every affected rule keeps an entry and a final {@code diagnostics} entry counts the rest.
 *
 * @param suppression what findings dismissed one by one do to this report; empty until the developer dismisses one
 * @param optimizer findings from an existing Hypersistence Optimizer instance, or {@code null} when not attached; the
 *     JSON member remains present with a {@code null} value across adapters
 */
public record HibernateReport(
        boolean localOnly,
        String disclaimer,
        List<String> entityPackages,
        int entitiesAnalyzed,
        int rulesEvaluated,
        int violationsFound,
        List<HibernateSeverityCountDto> severityCounts,
        HibernateScanStatusDto scan,
        List<HibernateRuleResultDto> results,
        List<HibernateDiagnosticDto> diagnostics,
        AdvisorEvidenceDto evidence,
        AdvisorViolationDetailsDto violationDetails,
        AdvisorSuppressionDto suppression,
        OptimizerReportDto optimizer) {

    public HibernateReport {
        evidence = evidence == null ? AdvisorEvidenceDto.unknown() : evidence;
        violationDetails = violationDetails == null ? AdvisorViolationDetailsDto.unknown() : violationDetails;
        suppression = suppression == null ? AdvisorSuppressionDto.none() : suppression;
        entityPackages = DtoCollections.immutableCopy(entityPackages);
        severityCounts = DtoCollections.immutableCopy(severityCounts);
        results = DtoCollections.immutableCopy(results);
        diagnostics = DtoCollections.immutableCopy(diagnostics);
    }

    public HibernateReport(
            boolean localOnly,
            String disclaimer,
            List<String> entityPackages,
            int entitiesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            List<HibernateSeverityCountDto> severityCounts,
            HibernateScanStatusDto scan,
            List<HibernateRuleResultDto> results,
            List<HibernateDiagnosticDto> diagnostics,
            AdvisorEvidenceDto evidence,
            AdvisorViolationDetailsDto violationDetails,
            AdvisorSuppressionDto suppression) {
        this(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                null);
    }

    public HibernateReport(
            boolean localOnly,
            String disclaimer,
            List<String> entityPackages,
            int entitiesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            List<HibernateSeverityCountDto> severityCounts,
            HibernateScanStatusDto scan,
            List<HibernateRuleResultDto> results,
            List<HibernateDiagnosticDto> diagnostics,
            AdvisorEvidenceDto evidence,
            AdvisorViolationDetailsDto violationDetails) {
        this(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                null,
                null);
    }

    public HibernateReport(
            boolean localOnly,
            String disclaimer,
            List<String> entityPackages,
            int entitiesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            List<HibernateSeverityCountDto> severityCounts,
            HibernateScanStatusDto scan,
            List<HibernateRuleResultDto> results,
            AdvisorEvidenceDto evidence,
            AdvisorViolationDetailsDto violationDetails) {
        this(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                List.of(),
                evidence,
                violationDetails);
    }

    public HibernateReport(
            boolean localOnly,
            String disclaimer,
            List<String> entityPackages,
            int entitiesAnalyzed,
            int rulesEvaluated,
            int violationsFound,
            List<HibernateSeverityCountDto> severityCounts,
            HibernateScanStatusDto scan,
            List<HibernateRuleResultDto> results,
            AdvisorEvidenceDto evidence) {
        this(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                List.of(),
                evidence,
                null);
    }

    public HibernateReport withViolationDetails(AdvisorViolationDetailsDto violationDetails) {
        return new HibernateReport(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                optimizer);
    }

    public HibernateReport withSuppression(
            int violationsFound,
            List<HibernateSeverityCountDto> severityCounts,
            HibernateScanStatusDto scan,
            List<HibernateRuleResultDto> results,
            AdvisorSuppressionDto suppression) {
        return new HibernateReport(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
                severityCounts,
                scan,
                results,
                diagnostics,
                evidence,
                violationDetails,
                suppression,
                optimizer);
    }

    public HibernateReport withOptimizer(OptimizerReportDto optimizer) {
        return new HibernateReport(
                localOnly,
                disclaimer,
                entityPackages,
                entitiesAnalyzed,
                rulesEvaluated,
                violationsFound,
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
