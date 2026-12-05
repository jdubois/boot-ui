package io.github.jdubois.bootui.engine.vulnerabilities;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.vulnerabilities.OsvAdvisoryInterpreter.Affected;
import io.github.jdubois.bootui.engine.vulnerabilities.OsvAdvisoryInterpreter.Event;
import io.github.jdubois.bootui.engine.vulnerabilities.OsvAdvisoryInterpreter.Range;
import io.github.jdubois.bootui.engine.vulnerabilities.OsvAdvisoryInterpreter.Result;
import io.github.jdubois.bootui.engine.vulnerabilities.OsvAdvisoryInterpreter.Severity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class OsvAdvisoryInterpreterTests {

    private static final String PACKAGE = "org.example:library";
    private static final Severity LOW = new Severity("CVSS_V3", "CVSS:3.1/AV:N/AC:L/PR:H/UI:N/S:U/C:L/I:L/A:N");
    private static final Severity CRITICAL = new Severity("CVSS_V3", "CVSS:3.1/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H");
    private static final Severity ZERO = new Severity("CVSS_V3", "CVSS:3.0/AV:N/AC:L/PR:N/UI:N/S:U/C:N/I:N/A:N");
    /** GHSA-fpj8-gq4v-p354's CVSS v4 vector, scored 6.3 (MEDIUM). */
    private static final Severity V4_MEDIUM =
            new Severity("CVSS_V4", "CVSS:4.0/AV:N/AC:L/AT:P/PR:N/UI:N/VC:L/VI:L/VA:N/SC:N/SI:N/SA:N");

    @Test
    void selectsOnlyTheInstalledBranchNotTheFirstOrMostSeverePackageEntry() {
        Result result = interpret("1.5", entry("2", "2.4", CRITICAL), entry("1", "1.9", LOW));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.cvssScore()).isEqualTo(3.8d);
        assertThat(result.fixedVersions()).containsExactly("1.9");
        assertThat(result.unresolved()).isFalse();
    }

    @Test
    void carriesTheSymbolsOfThisPackagesEntriesOnly() {
        Affected own = new Affected(
                "Maven", PACKAGE, List.of("1.5"), List.of(), List.of(LOW), List.of("org.example.Parser#parse"));
        Affected other = new Affected(
                "Maven", "org.example:other", List.of("1.5"), List.of(), List.of(LOW), List.of("org.other.Gadget"));

        assertThat(interpret("1.5", own, other).symbols()).containsExactly("org.example.Parser#parse");
        assertThat(interpret("1.5", entry("1", "2", LOW)).symbols()).isEmpty();
    }

    @Test
    void takesTheMaximumSupportedScoreAcrossEveryApplicableEntryAndAssessment() {
        Affected assessments = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), List.of(ZERO, CRITICAL, LOW));

        Result result = interpret("1.5", entry("1", "2", LOW), assessments);

        assertThat(result.severity()).isEqualTo("CRITICAL");
        assertThat(result.cvssScore()).isEqualTo(9.8d);
        assertThat(result.fixedVersions()).containsExactly("2");
    }

    @Test
    void requiresExactEcosystemAndPackageButSupportsTheLiteralWildcard() {
        List<Affected> unrelated = List.of(
                named("npm", PACKAGE, CRITICAL),
                named("Maven:https://repo.example", PACKAGE, CRITICAL),
                named("Maven", "org.example:other", CRITICAL),
                named("Maven", "org.example:*", CRITICAL),
                named("maven", PACKAGE, CRITICAL),
                named("Maven", "ORG.EXAMPLE:library", CRITICAL));
        List<Affected> affected = new ArrayList<>(unrelated);
        affected.add(named("Maven", "*", LOW));

        Result result = interpret("1.5", affected.toArray(Affected[]::new));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.unresolved()).isFalse();
        assertThat(interpret("1.5", unrelated.toArray(Affected[]::new)).unresolved())
                .isTrue();
    }

    @Test
    void explicitVersionMembershipWorksWithoutRangesButNeverManufacturesAFix() {
        Affected explicit = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), List.of(LOW));

        assertThat(interpret("1.5", explicit).severity()).isEqualTo("LOW");
        assertThat(interpret("1.5", explicit).fixedVersions()).isEmpty();
        assertThat(interpret("1.6", explicit).severity()).isEqualTo("UNKNOWN");
        assertThat(interpret("1.6", explicit).unresolved()).isTrue();
    }

    @Test
    void versionsAndRangesAreAUnionIncludingExplicitVersionsOutsideTheRange() {
        Affected union = new Affected(
                "Maven",
                PACKAGE,
                List.of("3"),
                List.of(range(event("introduced", "1"), event("fixed", "2"))),
                List.of(LOW));

        assertThat(interpret("1.5", union).severity()).isEqualTo("LOW");
        assertThat(interpret("1.5", union).fixedVersions()).containsExactly("2");
        assertThat(interpret("3", union).severity()).isEqualTo("LOW");
        assertThat(interpret("3", union).fixedVersions()).isEmpty();
    }

    @Test
    void sortsUnsortedEventsAndAssociatesFixesWithReintroducedIntervals() {
        Affected reintroduced = ranges(
                range(event("fixed", "4"), event("introduced", "3"), event("fixed", "2"), event("introduced", "1")));

        assertThat(interpret("1.5", reintroduced).fixedVersions()).containsExactly("2");
        assertThat(interpret("3.5", reintroduced).fixedVersions()).containsExactly("4");
        assertThat(interpret("2.5", reintroduced).severity()).isEqualTo("UNKNOWN");
        assertThat(interpret("2.5", reintroduced).unresolved()).isTrue();
    }

    @Test
    void introducedZeroPrecedesEvenTheEarliestMavenPrerelease() {
        Result result = interpret("0-alpha", ranges(range(event("fixed", "1"), event("introduced", "0"))));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).containsExactly("1");
    }

    @Test
    void introducedIsInclusiveAndFixedIsExclusiveUsingMavenQualifierAliases() {
        Affected affected = entry("1.0-rc1", "1.0-final", LOW);

        assertThat(interpret("1.0-cr1", affected).severity()).isEqualTo("LOW");
        assertThat(interpret("1.0-SNAPSHOT", affected).fixedVersions()).containsExactly("1.0-final");
        assertThat(interpret("1.0-ga", affected).severity()).isEqualTo("UNKNOWN");
        assertThat(interpret("1.0-ga", affected).fixedVersions()).isEmpty();
        assertThat(interpret("1.0-ga", affected).unresolved()).isTrue();
    }

    @Test
    void lastAffectedIsInclusiveAndNeverAFix() {
        Affected affected = ranges(range(event("last_affected", "2"), event("introduced", "1")));

        assertThat(interpret("2", affected).severity()).isEqualTo("LOW");
        assertThat(interpret("2", affected).fixedVersions()).isEmpty();
        assertThat(interpret("2.0.1", affected).severity()).isEqualTo("UNKNOWN");
    }

    @Test
    void inclusiveSingletonsWorkInBothEventOrdersWithMavenEquivalentEndpoints() {
        for (String endpoint : List.of("1.0", "1.0-final", "1.0-ga")) {
            Event introduced = event("introduced", "1.0");
            Event lastAffected = event("last_affected", endpoint);
            for (Range range : List.of(range(introduced, lastAffected), range(lastAffected, introduced))) {
                Affected affected = ranges(range);
                Result singleton = interpret("1.0", affected);
                assertThat(singleton.severity()).as("%s", range).isEqualTo("LOW");
                assertThat(singleton.unresolved()).as("%s", range).isFalse();
                assertThat(singleton.fixedVersions()).isEmpty();
                assertThat(interpret("0.9", affected).cvssScore()).isNull();
                assertThat(interpret("1.0.1", affected).cvssScore()).isNull();
            }
        }
    }

    @Test
    void limitsAreExclusiveScopeBoundsNotFixesOrTimelineClosures() {
        Affected affected = ranges(range(event("limit", "2"), event("introduced", "0")));

        assertThat(interpret("1.5", affected).severity()).isEqualTo("LOW");
        assertThat(interpret("1.5", affected).fixedVersions()).isEmpty();
        assertThat(interpret("2", affected).severity()).isEqualTo("UNKNOWN");
    }

    @Test
    void multipleLimitsExpandScopeAndInfinityRestoresUnboundedScope() {
        Affected limited = ranges(range(event("limit", "2"), event("introduced", "0"), event("limit", "4")));
        Affected infinite = ranges(range(event("limit", "2"), event("limit", "*"), event("introduced", "0")));

        assertThat(interpret("3", limited).severity()).isEqualTo("LOW");
        assertThat(interpret("4", limited).severity()).isEqualTo("UNKNOWN");
        assertThat(interpret("9999", infinite).severity()).isEqualTo("LOW");
        assertThat(interpret("9999", infinite).fixedVersions()).isEmpty();
    }

    @Test
    void limitsAreIndependentOfFixedAndReintroducedStatusEvents() {
        Affected affected = ranges(range(
                event("limit", "4"),
                event("fixed", "2"),
                event("introduced", "0"),
                event("introduced", "3"),
                event("limit", "5")));

        assertThat(interpret("1.5", affected).fixedVersions()).containsExactly("2");
        assertThat(interpret("2.5", affected).severity()).isEqualTo("UNKNOWN");
        assertThat(interpret("4.5", affected).severity()).isEqualTo("LOW");
        assertThat(interpret("4.5", affected).fixedVersions()).isEmpty();
    }

    @Test
    void unsupportedDomainsRemainUnresolvedInsteadOfBorrowingPackageSeverityOrFixes() {
        for (String type : List.of("SEMVER", "GIT", "future-domain")) {
            Affected affected = ranges(new Range(type, List.of(event("introduced", "0"), event("fixed", "2"))));
            Result result = interpret("1.5", affected);

            assertThat(result.severity()).as(type).isEqualTo("UNKNOWN");
            assertThat(result.cvssScore()).as(type).isNull();
            assertThat(result.fixedVersions()).as(type).isEmpty();
            assertThat(result.unresolved()).as(type).isTrue();
        }
    }

    @Test
    void explicitMembershipCanProvePackageSeverityDespiteAnUnresolvedRange() {
        Affected affected = new Affected(
                "Maven",
                PACKAGE,
                List.of("1.5"),
                List.of(new Range("GIT", List.of(event("introduced", "0"), event("fixed", "abcdef")))),
                List.of(LOW));

        Result result = interpret("1.5", affected);

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isTrue();
    }

    @Test
    void malformedEventsMissingIntroductionsAndMixedClosuresRemainUnknown() {
        List<Range> malformed = Arrays.asList(
                null,
                new Range(null, List.of(event("introduced", "0"))),
                range(),
                range(event("fixed", "2")),
                range(event("introduced", "0"), event("limit", "")),
                range(event("introduced", "0"), event(null, null)),
                range(event("introduced", "0"), event("unexpected", "2")),
                range(event("introduced", "0"), event("fixed", "2"), event("last_affected", "1.9")),
                new Range("ECOSYSTEM", Arrays.asList(event("introduced", "0"), null)));

        for (Range range : malformed) {
            Result result =
                    interpret("1.5", new Affected("Maven", PACKAGE, List.of(), Arrays.asList(range), List.of(LOW)));

            assertThat(result.severity()).as("%s", range).isEqualTo("UNKNOWN");
            assertThat(result.fixedVersions()).as("%s", range).isEmpty();
            assertThat(result.unresolved()).as("%s", range).isTrue();
        }
    }

    @Test
    void contradictoryMavenEquivalentStatusBoundariesDoNotDependOnInputOrder() {
        Affected first = ranges(range(event("introduced", "1"), event("fixed", "1.0")));
        Affected reversed = ranges(range(event("fixed", "1.0"), event("introduced", "1")));

        assertThat(interpret("1", first)).isEqualTo(interpret("1", reversed));
        assertThat(interpret("1", first).unresolved()).isTrue();
        assertThat(interpret("1", first).fixedVersions()).isEmpty();
    }

    @Test
    void emptyMissingAndMalformedEvidenceNeverBecomesAnUnaffectedVerdict() {
        for (List<Affected> affected : List.of(
                List.<Affected>of(),
                Arrays.<Affected>asList((Affected) null),
                List.of(new Affected("Maven", PACKAGE, null, null, null)))) {
            Result result = OsvAdvisoryInterpreter.interpret(PACKAGE, "1.5", affected, List.of(CRITICAL), null);

            assertThat(result.severity()).isEqualTo("CRITICAL");
            assertThat(result.fixedVersions()).isEmpty();
            assertThat(result.unresolved()).isTrue();
        }
        assertThat(OsvAdvisoryInterpreter.interpret(PACKAGE, null, null, null, null)
                        .unresolved())
                .isTrue();
        assertThat(OsvAdvisoryInterpreter.interpret(null, "1.5", List.of(named("Maven", "*", LOW)), null, null)
                        .unresolved())
                .isTrue();
    }

    @Test
    void usesMaximumGlobalAssessmentOnlyWhenNoApplicablePackageSeverityWasSupplied() {
        Affected affected = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), List.of());
        Result result = OsvAdvisoryInterpreter.interpret(
                PACKAGE, "1.5", List.of(affected), List.of(LOW, CRITICAL, ZERO), "LOW");

        assertThat(result.cvssScore()).isEqualTo(9.8d);
        assertThat(result.unresolved()).isFalse();
        assertThat(OsvAdvisoryInterpreter.interpret(
                                PACKAGE, "1.5", List.of(entry("1", "2", LOW)), List.of(CRITICAL), null)
                        .cvssScore())
                .isEqualTo(3.8d);
    }

    @Test
    void suppliedInvalidOrUnsupportedPackageSeverityDoesNotBorrowConflictingGlobalVectors() {
        List<Severity> invalid = Arrays.asList(
                null,
                new Severity(null, null),
                new Severity("CVSS_V3", "9.8"),
                new Severity("CVSS_V2", "AV:N/AC:L/Au:N/C:C/I:C/A:C"),
                new Severity("CVSS_V4", "CVSS:4.0/AV:N"));
        for (Severity assessment : invalid) {
            Affected affected = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), Arrays.asList(assessment));
            Result result =
                    OsvAdvisoryInterpreter.interpret(PACKAGE, "1.5", List.of(affected), List.of(CRITICAL), "MODERATE");

            assertThat(result.severity()).isEqualTo("MEDIUM");
            assertThat(result.cvssScore()).isNull();
            assertThat(OsvAdvisoryInterpreter.interpret(PACKAGE, "1.5", List.of(affected), List.of(CRITICAL), null)
                            .severity())
                    .isEqualTo("UNKNOWN");
        }
    }

    @Test
    void knownZeroRemainsNoneAndDoesNotFallBackToADatabaseLabel() {
        Result result =
                OsvAdvisoryInterpreter.interpret(PACKAGE, "1.5", List.of(entry("1", "2", ZERO)), List.of(), "CRITICAL");

        assertThat(result.cvssScore()).isZero();
        assertThat(result.severity()).isEqualTo("NONE");
    }

    @Test
    void doesNotBorrowAFixFromAnUnrelatedBranchWhenTheInstalledBranchIsOpenEnded() {
        Result result = interpret("1.5", ranges(range(event("introduced", "1"))), entry("2", "2.4", CRITICAL));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isFalse();
    }

    @Test
    void rejectsTargetsExplicitlyAffectedByTheSameOrAnotherEntry() {
        Affected explicit = new Affected("Maven", PACKAGE, List.of("2"), List.of(), List.of());
        Affected union = new Affected(
                "Maven", PACKAGE, List.of("2"), entry("1", "2", LOW).ranges(), List.of(LOW));

        assertThat(interpret("1.5", entry("1", "2", LOW), explicit).fixedVersions())
                .isEmpty();
        assertThat(interpret("1.5", union).fixedVersions()).isEmpty();
    }

    @Test
    void rejectsOverlappingTargetsButRetainsTheFixThatClosesEveryAffectedInterval() {
        Result result = interpret("1.5", entry("1", "2", LOW), entry("1.4", "3", LOW));

        assertThat(result.fixedVersions()).containsExactly("3");
    }

    @Test
    void rejectsAFixReintroducedByAnotherEntryEvenIfThatEntryDoesNotMatchInstalledVersion() {
        Result result = interpret("1.5", entry("1", "2", LOW), entry("2", "3", CRITICAL));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).isEmpty();
    }

    @Test
    void unresolvedTargetEvidenceCannotVerifyAnUpgrade() {
        Result result = interpret(
                "1.5",
                entry("1", "2", LOW),
                ranges(new Range("SEMVER", List.of(event("introduced", "3"), event("fixed", "4")))));

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isTrue();
    }

    @Test
    void unrelatedOldFixesCannotConsumeTheCandidateDisplayLimit() {
        List<Affected> affected = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            affected.add(entry(i + ".0", i + ".1", CRITICAL));
        }
        affected.add(entry("20", "21", LOW));

        Result result = interpret("20.5", affected.toArray(Affected[]::new));

        assertThat(result.fixedVersions()).containsExactly("21");
        assertThat(result.severity()).isEqualTo("LOW");
    }

    @Test
    void blankInstalledVersionPreservesUnknownAndCannotOfferAFix() {
        Result result = interpret(" ", entry("0", "2", LOW));

        assertThat(result.cvssScore()).isNull();
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isTrue();
    }

    @Test
    void malformedExplicitVersionsDoNotHideAProvenMatchButBlockUnverifiedTargets() {
        Affected affected = new Affected(
                "Maven",
                PACKAGE,
                Arrays.asList("1.5", null),
                entry("1", "2", LOW).ranges(),
                List.of(LOW));

        Result result = interpret("1.5", affected);

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isTrue();
    }

    @Test
    void neutralRecordsSnapshotMutableAdapterCollections() {
        List<Event> events = new ArrayList<>(List.of(event("introduced", "0"), event("fixed", "2")));
        Range range = new Range("ECOSYSTEM", events);
        List<Range> ranges = new ArrayList<>(List.of(range));
        Affected affected = new Affected("Maven", PACKAGE, List.of(), ranges, List.of(LOW));
        events.clear();
        ranges.clear();

        assertThat(interpret("1.5", affected).fixedVersions()).containsExactly("2");
    }

    @Test
    void prefersAValidCvssV4AssessmentOverAHigherCvssV3OneAtTheTopLevel() {
        Result result = OsvAdvisoryInterpreter.interpret(
                PACKAGE, "1.5", List.of(entry("1", "2", null)), List.of(CRITICAL, V4_MEDIUM), "MODERATE");

        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.cvssScore()).isEqualTo(6.3d);
        assertThat(result.cvssVersion()).isEqualTo("4.0");
    }

    @Test
    void scoresCvssV4OnlyAdvisoriesInsteadOfFallingBackToTheDatabaseLabel() {
        Result result = OsvAdvisoryInterpreter.interpret(
                PACKAGE, "1.5", List.of(entry("1", "2", null)), List.of(V4_MEDIUM), "CRITICAL");

        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.cvssScore()).isEqualTo(6.3d);
        assertThat(result.cvssVersion()).isEqualTo("4.0");
    }

    @Test
    void anInvalidCvssV4AssessmentFallsBackToTheValidCvssV3One() {
        Result result = OsvAdvisoryInterpreter.interpret(
                PACKAGE,
                "1.5",
                List.of(entry("1", "2", null)),
                List.of(new Severity("CVSS_V4", "CVSS:4.0/AV:N"), LOW),
                null);

        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.cvssScore()).isEqualTo(3.8d);
        assertThat(result.cvssVersion()).isEqualTo("3.1");
    }

    @Test
    void recordsExactCvssSpecificationVersionAndNullWhenUnscoredOrMalware() {
        Severity v30Critical = new Severity("CVSS_V3", "CVSS:3.0/AV:N/AC:L/PR:N/UI:N/S:U/C:H/I:H/A:H");
        Result v30Only = interpret("1.5", entry("1", "2", v30Critical));
        assertThat(v30Only.cvssScore()).isEqualTo(9.8d);
        assertThat(v30Only.cvssVersion()).isEqualTo("3.0");

        Result tiePrefers31 = OsvAdvisoryInterpreter.interpret(
                PACKAGE, "1.5", List.of(entry("1", "2", null)), List.of(v30Critical, CRITICAL), null);
        assertThat(tiePrefers31.cvssScore()).isEqualTo(9.8d);
        assertThat(tiePrefers31.cvssVersion()).isEqualTo("3.1");

        Result zeroScore = interpret("1.5", entry("1", "2", ZERO));
        assertThat(zeroScore.cvssScore()).isZero();
        assertThat(zeroScore.cvssVersion()).isEqualTo("3.0");

        Result labelOnly =
                OsvAdvisoryInterpreter.interpret(PACKAGE, "1.5", List.of(entry("1", "2", null)), List.of(), "HIGH");
        assertThat(labelOnly.cvssScore()).isNull();
        assertThat(labelOnly.cvssVersion()).isNull();

        Result malware = OsvAdvisoryInterpreter.interpret(
                "MAL-2026-100", PACKAGE, "1.5", List.of(entry("1", "2", V4_MEDIUM)), List.of(CRITICAL), "CRITICAL");
        assertThat(malware.cvssScore()).isNull();
        assertThat(malware.cvssVersion()).isNull();
    }

    @Test
    void handlesMavenRepositoryEcosystemSuffixesWithProvenanceSafeguards() {
        Affected googleRepo = new Affected(
                "Maven:https://maven.google.com",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("fixed", "2.0"))),
                List.of(V4_MEDIUM),
                List.of("org.example.google.Client"));
        Affected centralBranch = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("fixed", "1.6"))),
                List.of(LOW),
                List.of("org.example.central.Client"));

        // 1. Installed dependency has matching repository_url: full provenance, resolved=true, fix offered.
        Result matchedRepo = OsvAdvisoryInterpreter.interpret(
                "GHSA-repo", PACKAGE, "1.5", "https://MAVEN.GOOGLE.COM:443/", List.of(googleRepo), List.of(), null);
        assertThat(matchedRepo.unresolved()).isFalse();
        assertThat(matchedRepo.severity()).isEqualTo("MEDIUM");
        assertThat(matchedRepo.cvssScore()).isEqualTo(6.3d);
        assertThat(matchedRepo.cvssVersion()).isEqualTo("4.0");
        assertThat(matchedRepo.fixedVersions()).containsExactly("2.0");
        assertThat(matchedRepo.symbols()).containsExactly("org.example.google.Client");

        // 2. Installed dependency is unqualified (Central/unknown) and ONLY Maven:<url> matched:
        // retain finding & severity, mark unresolved=true, and NEVER propose fixes from the non-Central repo.
        Result unqualifiedFallback = OsvAdvisoryInterpreter.interpret(
                "GHSA-repo", PACKAGE, "1.5", null, List.of(googleRepo), List.of(), null);
        assertThat(unqualifiedFallback.unresolved()).isTrue();
        assertThat(unqualifiedFallback.severity()).isEqualTo("MEDIUM");
        assertThat(unqualifiedFallback.cvssScore()).isEqualTo(6.3d);
        assertThat(unqualifiedFallback.cvssVersion()).isEqualTo("4.0");
        assertThat(unqualifiedFallback.fixedVersions()).isEmpty();

        // 3. Explicit Maven Central repository_url behaves identically to bare "Maven".
        Result explicitCentralFallback = OsvAdvisoryInterpreter.interpret(
                "GHSA-repo",
                PACKAGE,
                "1.5",
                "https://repo.maven.apache.org/maven2",
                List.of(googleRepo),
                List.of(),
                null);
        assertThat(explicitCentralFallback.unresolved()).isTrue();
        assertThat(explicitCentralFallback.fixedVersions()).isEmpty();

        // 4. When BOTH bare "Maven" and "Maven:<url>" are present for a Central/unqualified dependency,
        // Central wins: Maven:<url> neither inflates severity nor blocks Central's verified 1.6 fix!
        Result centralAuthoritative = OsvAdvisoryInterpreter.interpret(
                "GHSA-mixed",
                PACKAGE,
                "1.5",
                "https://repo1.maven.org/maven2/",
                List.of(googleRepo, centralBranch),
                List.of(),
                null);
        assertThat(centralAuthoritative.unresolved()).isFalse();
        assertThat(centralAuthoritative.severity()).isEqualTo("LOW");
        assertThat(centralAuthoritative.cvssVersion()).isEqualTo("3.1");
        assertThat(centralAuthoritative.fixedVersions()).containsExactly("1.6");
        assertThat(centralAuthoritative.symbols()).containsExactly("org.example.central.Client");

        // 5. Malformed Maven: ecosystem suffix sets unknownIdentity and blocks fix verification.
        Affected malformedMaven = new Affected("Maven:   ", PACKAGE, List.of("1.5"), List.of(), List.of(LOW));
        Result withMalformed = OsvAdvisoryInterpreter.interpret(
                "GHSA-malformed-eco", PACKAGE, "1.5", null, List.of(centralBranch, malformedMaven), List.of(), null);
        assertThat(withMalformed.unresolved()).isTrue();
        assertThat(withMalformed.fixedVersions()).isEmpty();
    }

    @Test
    void neverOffersCrossFlavorAndroidOrJreUpgradeCandidates() {
        Affected dualFlavorTimeline = new Affected(
                "Maven",
                "com.google.guava:guava",
                List.of(),
                List.of(range(
                        event("introduced", "1.0"),
                        event("fixed", "32.0.1-android"),
                        event("introduced", "32.0.1-alpha"),
                        event("fixed", "32.0.1-jre"))),
                List.of(LOW));
        Affected androidOnlyFix = new Affected(
                "Maven",
                "com.google.guava:guava",
                List.of(),
                List.of(range(event("introduced", "1.0"), event("fixed", "32.0.1-android"))),
                List.of(LOW));
        Affected jreOnlyFix = new Affected(
                "Maven",
                "com.google.guava:guava",
                List.of(),
                List.of(range(event("introduced", "1.0"), event("fixed", "32.0.1-jre"))),
                List.of(LOW));

        assertThat(OsvAdvisoryInterpreter.interpret(
                                "com.google.guava:guava", "31.1-jre", List.of(dualFlavorTimeline), List.of(), null)
                        .fixedVersions())
                .containsExactly("32.0.1-jre");
        assertThat(OsvAdvisoryInterpreter.interpret(
                                "com.google.guava:guava", "31.1-JRE", List.of(androidOnlyFix), List.of(), null)
                        .fixedVersions())
                .isEmpty();
        assertThat(OsvAdvisoryInterpreter.interpret(
                                "com.google.guava:guava", "31.1-android", List.of(jreOnlyFix), List.of(), null)
                        .fixedVersions())
                .isEmpty();
        assertThat(OsvAdvisoryInterpreter.interpret(
                                "com.google.guava:guava", "31.1-ANDROID", List.of(androidOnlyFix), List.of(), null)
                        .fixedVersions())
                .containsExactly("32.0.1-android");
    }

    @Test
    void theCvssV4PreferenceSpansEveryApplicablePackageEntryNotEachEntry() {
        // One applicable entry carries only a higher v3 score, another only a v4 score: the union prefers v4
        // instead of comparing 9.8 (v3) with 6.3 (v4) on one numeric scale.
        Affected v3Only = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), List.of(CRITICAL));
        Affected v4Only = new Affected("Maven", PACKAGE, List.of("1.5"), List.of(), List.of(V4_MEDIUM));

        Result result = interpret("1.5", v3Only, v4Only);

        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.cvssScore()).isEqualTo(6.3d);
        assertThat(interpret("1.5", v3Only, entry("2", "3", V4_MEDIUM)).cvssScore())
                .as("an unrelated branch's v4 assessment does not displace the applicable v3 one")
                .isEqualTo(9.8d);
    }

    @Test
    void malwareAdvisoriesAreCriticalWithoutASynthesizedScoreAndKeepTheirEvidenceFlags() {
        Affected allVersions =
                new Affected("Maven", PACKAGE, List.of(), List.of(range(event("introduced", "0"))), List.of(LOW));

        Result result = OsvAdvisoryInterpreter.interpret(
                "MAL-2025-191470", PACKAGE, "1.5", List.of(allVersions), List.of(), null);

        assertThat(result.malicious()).isTrue();
        assertThat(result.severity()).isEqualTo("CRITICAL");
        assertThat(result.cvssScore()).isNull();
        assertThat(result.fixedVersions()).isEmpty();
        assertThat(result.unresolved()).isFalse();

        Result unresolved = OsvAdvisoryInterpreter.interpret("MAL-2025-1", PACKAGE, "1.5", List.of(), List.of(), null);
        assertThat(unresolved.severity()).isEqualTo("CRITICAL");
        assertThat(unresolved.unresolved()).isTrue();
    }

    @Test
    void onlyTheAdvisorysOwnMalIdMarksMalware() {
        assertThat(OsvAdvisoryInterpreter.maliciousPackage("MAL-2025-2552")).isTrue();
        assertThat(OsvAdvisoryInterpreter.maliciousPackage("GHSA-xxxx-yyyy-zzzz"))
                .isFalse();
        assertThat(OsvAdvisoryInterpreter.maliciousPackage("mal-2025-1")).isFalse();
        assertThat(OsvAdvisoryInterpreter.maliciousPackage("XMAL-2025-1")).isFalse();
        assertThat(OsvAdvisoryInterpreter.maliciousPackage(null)).isFalse();

        Result advisory = OsvAdvisoryInterpreter.interpret(
                "GHSA-xxxx-yyyy-zzzz", PACKAGE, "1.5", List.of(entry("1", "2", LOW)), List.of(), null);
        assertThat(advisory.malicious()).isFalse();
        assertThat(advisory.severity()).isEqualTo("LOW");
    }

    @Test
    void malwareDetailsLeadWithRemovalGuidanceAndOtherDetailsAreUnchanged() {
        Result malware = OsvAdvisoryInterpreter.interpret("MAL-2025-1", PACKAGE, "1.5", List.of(), List.of(), null);
        Result advisory = interpret("1.5", entry("1", "2", LOW));

        assertThat(OsvAdvisoryInterpreter.summary(malware, "Malicious code in org.example:library (Maven)"))
                .startsWith("Known malicious package: remove this dependency rather than upgrading it")
                .endsWith("Malicious code in org.example:library (Maven)");
        assertThat(OsvAdvisoryInterpreter.summary(malware, null)).startsWith("Known malicious package");
        assertThat(OsvAdvisoryInterpreter.summary(advisory, "Upstream summary."))
                .isEqualTo("Upstream summary.");
        assertThat(OsvAdvisoryInterpreter.summary(advisory, null)).isNull();
        assertThat(OsvAdvisoryInterpreter.details(malware, "Upstream text."))
                .startsWith("Known malicious package: remove this dependency rather than upgrading it")
                .endsWith("\n\nUpstream text.");
        assertThat(OsvAdvisoryInterpreter.details(malware, null)).startsWith("Known malicious package");
        assertThat(OsvAdvisoryInterpreter.details(advisory, "Upstream text.")).isEqualTo("Upstream text.");
        assertThat(OsvAdvisoryInterpreter.details(advisory, null)).isNull();
    }

    @Test
    void collectsStructuredSymbolsOnlyFromMatchedOrFallbackUnresolvedEntries() {
        Affected matchedBranch = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1"), event("fixed", "1.9"))),
                List.of(LOW),
                List.of("org.example.v1.Parser"));
        Affected unmatchedBranch = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "2"), event("fixed", "2.4"))),
                List.of(CRITICAL),
                List.of("org.example.v2.NewParser"));
        Affected unresolvedBranch = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(new Range("SEMVER", List.of(event("introduced", "0"), event("fixed", "3")))),
                List.of(CRITICAL),
                List.of("org.example.unresolved.FallbackParser"));

        Result matched = interpret("1.5", matchedBranch, unmatchedBranch, unresolvedBranch);
        assertThat(matched.symbols()).containsExactly("org.example.v1.Parser");

        Result fallback = interpret("1.5", unmatchedBranch, unresolvedBranch);
        assertThat(fallback.symbols()).containsExactly("org.example.unresolved.FallbackParser");
    }

    @Test
    void evaluatesSubsequentFixedEventsInATimelineWhenTheFirstFixRemainsAffected() {
        Affected botchedFirstFix = new Affected(
                "Maven",
                PACKAGE,
                List.of("1.2.0"),
                List.of(range(
                        event("introduced", "1.0.0"),
                        event("fixed", "1.2.0"),
                        event("introduced", "1.2.1"),
                        event("fixed", "1.2.2"))),
                List.of(CRITICAL));

        Result result = interpret("1.1.0", botchedFirstFix);

        assertThat(result.fixedVersions()).containsExactly("1.2.2");
    }

    @Test
    void verifiesCrossBranchFixesWhenInstalledBranchEndsWithLastAffectedOrFiniteLimit() {
        Affected eolLastAffected = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("last_affected", "1.9"))),
                List.of(LOW));
        Affected eolLimit = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("limit", "2.0"))),
                List.of(LOW));
        Affected maintainedTwo = entry("2.0", "2.4", CRITICAL);
        Affected maintainedThree = entry("3.0", "3.2", CRITICAL);

        Result fromLastAffected = interpret("1.5", eolLastAffected, maintainedTwo, maintainedThree);
        assertThat(fromLastAffected.severity()).isEqualTo("LOW");
        assertThat(fromLastAffected.cvssScore()).isEqualTo(3.8d);
        assertThat(fromLastAffected.fixedVersions()).containsExactly("2.4", "3.2");
        assertThat(fromLastAffected.unresolved()).isFalse();

        Result fromLimit = interpret("1.5", eolLimit, maintainedTwo);
        assertThat(fromLimit.severity()).isEqualTo("LOW");
        assertThat(fromLimit.fixedVersions()).containsExactly("2.4");
        assertThat(fromLimit.unresolved()).isFalse();

        Affected limitWithRejectedSameBranchFix = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("fixed", "1.9"), event("limit", "2.0"))),
                List.of(LOW));
        Affected explicitAffectedFix = new Affected("Maven", PACKAGE, List.of("1.9"), List.of(), List.of(LOW));
        assertThat(interpret("1.5", limitWithRejectedSameBranchFix, explicitAffectedFix, maintainedTwo)
                        .fixedVersions())
                .containsExactly("2.4");
    }

    @Test
    void rejectsCrossBranchFixesAffectedByAnotherEntryOrFromWildcardOrUnrelatedPackages() {
        Affected eolBranch = new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", "1.0"), event("last_affected", "1.9"))),
                List.of(LOW));
        Affected reintroducingBranch = entry("2.0", "2.4", CRITICAL);
        Affected overlappingBranch = entry("2.2", "3.0", CRITICAL);
        Affected wildcardBranch = new Affected(
                "Maven",
                "*",
                List.of(),
                List.of(range(event("introduced", "2.0"), event("fixed", "2.4"))),
                List.of(CRITICAL));
        Affected otherPackageBranch = new Affected(
                "Maven",
                "org.example:other",
                List.of(),
                List.of(range(event("introduced", "2.0"), event("fixed", "2.4"))),
                List.of(CRITICAL));

        assertThat(interpret("1.5", eolBranch, reintroducingBranch, overlappingBranch)
                        .fixedVersions())
                .as("2.4 is still affected by [2.2, 3.0); only 3.0 is unaffected across all entries")
                .containsExactly("3.0");
        assertThat(interpret("1.5", eolBranch, wildcardBranch).fixedVersions())
                .as("wildcard entries are not sibling groupId:artifactId branches")
                .isEmpty();
        assertThat(interpret("1.5", eolBranch, otherPackageBranch).fixedVersions())
                .as("other packages never supply cross-branch fixes")
                .isEmpty();
    }

    private static Result interpret(String version, Affected... affected) {
        return OsvAdvisoryInterpreter.interpret(PACKAGE, version, Arrays.asList(affected), List.of(), null);
    }

    private static Affected named(String ecosystem, String name, Severity severity) {
        return new Affected(ecosystem, name, List.of("1.5"), List.of(), List.of(severity));
    }

    private static Affected entry(String introduced, String fixed, Severity severity) {
        return new Affected(
                "Maven",
                PACKAGE,
                List.of(),
                List.of(range(event("introduced", introduced), event("fixed", fixed))),
                severity == null ? List.of() : List.of(severity));
    }

    private static Affected ranges(Range... ranges) {
        return new Affected("Maven", PACKAGE, List.of(), Arrays.asList(ranges), List.of(LOW));
    }

    private static Range range(Event... events) {
        return new Range("ECOSYSTEM", Arrays.asList(events));
    }

    private static Event event(String type, String version) {
        return new Event(type, version);
    }
}
