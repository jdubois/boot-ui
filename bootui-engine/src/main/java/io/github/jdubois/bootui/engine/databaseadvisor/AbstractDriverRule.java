package io.github.jdubois.bootui.engine.databaseadvisor;

import io.github.jdubois.bootui.core.dto.DatabaseAdvisorRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorFindingIdentity;
import io.github.jdubois.bootui.spi.DatabaseAdvisorEvidenceProvider.JdbcBatching;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Shared skeleton of the JDBC driver rules. A subclass judges one datasource at a time and answers with an
 * {@link Outcome}; this class turns the outcomes into the single rule result, so a datasource whose evidence is
 * missing is always reported as skipped with its reason and never as a pass.
 *
 * <p>An outcome is one of: {@link Outcome#notApplicable() not applicable} (the datasource is simply not this rule's
 * subject, silently), {@link Outcome#skip(String) skip} (it is, but a documented condition excludes it, such as
 * batching being off), {@link Outcome#gap(String) gap} (evidence the rule needs could not be established), a
 * {@link Outcome#assessed() assessed} datasource, with or without a finding the rule recorded. Gaps matter in a mixed inventory: when
 * another datasource was assessed, they are journaled as coverage gaps so a clean result cannot hide them.</p>
 */
abstract class AbstractDriverRule extends AbstractDatabaseAdvisorRule {

    /** What to say when no datasource at all is this rule's subject. */
    private final String noDatasourceReason;

    AbstractDriverRule(DatabaseAdvisorRuleDefinition definition, String noDatasourceReason) {
        super(definition);
        this.noDatasourceReason = noDatasourceReason;
    }

    /**
     * Judges one datasource. A rule that finds something records it with {@code findings.add(text, identity)} itself
     * (so the catalogue guard sees it) and answers {@link Outcome#assessed()}.
     */
    abstract Outcome assess(DatabaseAdvisorContext context, SchemaSnapshot schema, DatabaseFindings findings);

    /** A batching setting whose identity can be reconstructed even when the datasource name was shortened. */
    ScopedSetting scopedSetting() {
        return null;
    }

    @Override
    public final Comparison comparison() {
        return Comparison.PER_DATASOURCE;
    }

    @Override
    final DatabaseAdvisorRuleResultDto evaluateRule(DatabaseAdvisorContext context) {
        DatabaseFindings findings = new DatabaseFindings();
        ScopedSetting scoped = scopedSetting();
        Set<String> ambiguousNames = ambiguousNames(context.schemas());
        Set<String> reportedAmbiguities = new HashSet<>();
        List<String> gaps = new ArrayList<>();
        List<String> reasons = new ArrayList<>();
        List<String> conclusiveDatasources = new ArrayList<>();
        int assessed = 0;
        for (SchemaSnapshot schema : context.availableSchemas()) {
            String name = schema.dataSourceName();
            Outcome outcome;
            if (scoped != null && ambiguousNames.contains(name)) {
                outcome = scoped.driverApplicability().apply(schema);
                if (outcome == null || outcome.kind() == Outcome.Kind.GAP) {
                    if (!reportedAmbiguities.add(name)) {
                        continue;
                    }
                    outcome =
                            Outcome.gap("multiple datasources share this name, so JDBC batching cannot be attributed.");
                }
            } else {
                outcome = assess(context, schema, findings);
            }
            String text = name + ": " + outcome.text();
            switch (outcome.kind()) {
                case NOT_APPLICABLE -> {}
                case SKIP -> reasons.add(text);
                case GAP -> {
                    reasons.add(text);
                    gaps.add(text);
                }
                case ASSESSED -> {
                    assessed++;
                    if (outcome.gaps().isEmpty() && !ambiguousNames.contains(name)) {
                        conclusiveDatasources.add(name);
                    }
                    outcome.gaps().forEach(gap -> gaps.add(name + ": " + gap));
                }
            }
        }
        if (assessed == 0) {
            return skipped(reasons.isEmpty() ? "Not applicable: " + noDatasourceReason : String.join("; ", reasons));
        }
        // Only a mixed inventory journals gaps: with something assessed, a clean result must not hide them.
        gaps.forEach(gap -> unknown(context, gap));
        DatabaseAdvisorRuleResultDto result = VendorRuleSupport.assessed(this, context, assessed, findings);
        var collector = context.violationCollector();
        if (collector != null) {
            // A skipped peer may have no diagnostic, but its settings were still not assessed.
            for (String name : conclusiveDatasources) {
                String originalScope = AdvisorFindingIdentity.encode("ds=" + name);
                String findingScope =
                        scoped == null ? originalScope : AdvisorFindingIdentity.scope(scoped.identity(name));
                collector.markConcludedFromObservedScope(definition().id(), findingScope, originalScope);
            }
        }
        return result;
    }

    private static Set<String> ambiguousNames(List<SchemaSnapshot> schemas) {
        Set<String> seen = new HashSet<>();
        Set<String> ambiguous = new HashSet<>();
        for (SchemaSnapshot schema : schemas) {
            if (!seen.add(schema.dataSourceName())) {
                ambiguous.add(schema.dataSourceName());
            }
        }
        return ambiguous;
    }

    record ScopedSetting(String name, Function<SchemaSnapshot, Outcome> driverApplicability) {
        String identity(String dataSourceName) {
            return settingIdentity(dataSourceName, name);
        }
    }

    /** The datasource's driver evidence, or a gap when the driver could not be identified at all. */
    static Outcome driverUnidentified(DriverEvidence driver) {
        return driver == null
                        || driver.driverName() == null
                        || driver.driverName().isBlank()
                ? Outcome.gap("the JDBC driver could not be identified, so its settings were not evaluated.")
                : null;
    }

    /** {@code null} when JDBC batching is demonstrably enabled; otherwise why this rule does not apply or is unsure. */
    static Outcome batchingGate(DatabaseAdvisorContext context, SchemaSnapshot schema) {
        JdbcBatching batching = context.jdbcBatchingOf(schema.dataSourceName());
        if (batching == null) {
            // A skip, not a gap: a datasource Hibernate does not use is not a hole in the coverage of the others.
            return Outcome.skip("JDBC batching status unknown: no Hibernate persistence unit could be attributed to"
                    + " this datasource's connection pool.");
        }
        if (batching.status() == JdbcBatching.Status.UNKNOWN) {
            return Outcome.gap("JDBC batching status unknown: effective Hibernate batching could not be determined"
                    + " for this datasource's connection pool.");
        }
        if (batching.status() == JdbcBatching.Status.DISABLED) {
            return Outcome.skip("JDBC batching is not enabled for this datasource (see HIB-CONFIG-004).");
        }
        return null;
    }

    /**
     * How one driver setting stands on one datasource before its value is interpreted: the configured setting, which is
     * {@code null} when it is configured nowhere the advisor can see (so the driver default applies), or why that
     * cannot be said.
     */
    record SettingReading(DriverSetting configured, Outcome unresolved) {

        static SettingReading of(DriverEvidence driver, String name) {
            if (driver.overrideConfigured()) {
                return new SettingReading(
                        driver.settings().get(name),
                        Outcome.gap("a properties transform is configured and can replace any explicit value of `"
                                + name + "`, so it is not evaluated."));
            }
            DriverSetting setting = driver.settings().get(name);
            if (setting == null) {
                return new SettingReading(null, absentIsNotEvidence(driver, name));
            }
            if (setting.conflicting()) {
                return new SettingReading(
                        setting,
                        Outcome.gap("the configuration of `" + name + "` cannot be settled: the URL and the pool"
                                + " disagree and the driver defines no winner, or the name is spelled or scoped in a"
                                + " way whose effect on this driver is not modeled."));
            }
            boolean urlWins = setting.source() == DriverSetting.Source.URL
                    && DriverSettingCatalog.precedence(driver.driver()) == DriverSettingCatalog.Precedence.URL_WINS;
            if (!urlWins && !(driver.urlSettingsKnown() && driver.poolSettingsKnown())) {
                return new SettingReading(
                        setting,
                        Outcome.gap("`" + name + "` is configured in the " + setting.label() + ", but the "
                                + (driver.urlSettingsKnown() ? "pool's driver properties" : "JDBC URL")
                                + " could not be read and may override it."));
            }
            return new SettingReading(setting, null);
        }

        /** The unresolved gap for a configured value the driver cannot read as the type {@code expected}. */
        SettingReading unreadable(String name, String expected) {
            return new SettingReading(
                    configured,
                    Outcome.gap(
                            "`" + name + "` is configured with a value the driver does not read as " + expected + "."));
        }

        /** {@code null} when not finding {@code name} in the URL and the pool really means it is not configured there. */
        private static Outcome absentIsNotEvidence(DriverEvidence driver, String name) {
            if (!driver.urlSettingsKnown()) {
                return Outcome.gap("the JDBC URL could not be read, so whether `" + name + "` is set is unknown.");
            }
            if (!driver.poolSettingsKnown()) {
                return Outcome.gap("the pool's driver properties could not be read (only HikariCP and Agroal pools are"
                        + " read), so whether `" + name + "` is set is unknown.");
            }
            if (driver.expansionConfigured()) {
                return Outcome.gap("the driver reads further settings from a file the advisor does not see (a"
                        + " service or configuration-file setting is configured), so whether `" + name
                        + "` is set is unknown.");
            }
            return null;
        }
    }

    /** How one boolean driver setting stands on one datasource, or why that cannot be said. */
    record BooleanSetting(Boolean value, DriverSetting configured, Outcome unresolved) {

        static BooleanSetting of(DriverEvidence driver, String name) {
            SettingReading reading = SettingReading.of(driver, name);
            if (reading.unresolved() != null || reading.configured() == null) {
                return new BooleanSetting(null, reading.configured(), reading.unresolved());
            }
            Boolean value = DriverSettingCatalog.asBoolean(
                    driver.driver(), reading.configured().value());
            return value == null
                    ? new BooleanSetting(
                            null,
                            reading.configured(),
                            reading.unreadable(name, "a boolean").unresolved())
                    : new BooleanSetting(value, reading.configured(), null);
        }

        boolean configuredTrue() {
            return Boolean.TRUE.equals(value);
        }
    }

    /**
     * How one integer driver setting stands on one datasource, or why that cannot be said. {@code value} is
     * {@code null} when the setting is configured nowhere the advisor can see, so the driver default applies.
     */
    record IntegerSetting(Integer value, DriverSetting configured, Outcome unresolved) {

        /**
         * @param connectorJMinimum the lowest value Connector/J accepts for the property: it refuses the connection
         *     below it, so such a configuration is not evidence. pgjdbc has no such bound.
         */
        static IntegerSetting of(DriverEvidence driver, String name, int connectorJMinimum) {
            SettingReading reading = SettingReading.of(driver, name);
            if (reading.unresolved() != null || reading.configured() == null) {
                return new IntegerSetting(null, reading.configured(), reading.unresolved());
            }
            Integer value = DriverSettingCatalog.asInteger(
                    driver.driver(), reading.configured().value());
            boolean refused =
                    value != null && driver.driver() != DriverSettingCatalog.Driver.PGJDBC && value < connectorJMinimum;
            return value == null || refused
                    ? new IntegerSetting(
                            null,
                            reading.configured(),
                            reading.unreadable(name, "an integer").unresolved())
                    : new IntegerSetting(value, reading.configured(), null);
        }

        /** The value in force: the configured one, or {@code driverDefault} when none is configured. */
        int effective(int driverDefault) {
            return value == null ? driverDefault : value;
        }
    }

    /**
     * What a datasource's outcome is once its settings were judged one by one. Nothing unsettled: assessed. A finding
     * was recorded: assessed, and every unsettled setting is still reported as a coverage gap, so a finding on one
     * setting cannot hide another that could not be judged. Otherwise a gap naming every unsettled setting, so it never
     * reads as a clean pass.
     */
    static Outcome conclude(boolean found, List<Outcome> unresolved) {
        if (unresolved.isEmpty()) {
            return Outcome.assessed();
        }
        List<String> reasons = unresolved.stream().map(Outcome::text).toList();
        return found ? Outcome.assessedWithGaps(reasons) : Outcome.gap(String.join(" ", reasons));
    }

    /** The canonical identity of a driver-setting finding: the datasource and the setting, never the value. */
    static String settingIdentity(String dataSourceName, String setting) {
        return DatabaseIdentities.of(dataSourceName, "setting=" + setting);
    }

    record Outcome(Kind kind, String text, List<String> gaps) {

        Outcome(Kind kind, String text) {
            this(kind, text, List.of());
        }

        enum Kind {
            NOT_APPLICABLE,
            SKIP,
            GAP,
            ASSESSED
        }

        static Outcome notApplicable() {
            return new Outcome(Kind.NOT_APPLICABLE, "");
        }

        static Outcome skip(String reason) {
            return new Outcome(Kind.SKIP, reason);
        }

        static Outcome gap(String reason) {
            return new Outcome(Kind.GAP, reason);
        }

        static Outcome assessed() {
            return new Outcome(Kind.ASSESSED, "");
        }

        /** Assessed, but {@code gaps} name settings of the datasource that could not be judged. */
        static Outcome assessedWithGaps(List<String> gaps) {
            return new Outcome(Kind.ASSESSED, "", List.copyOf(gaps));
        }
    }
}
