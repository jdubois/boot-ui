package io.github.jdubois.bootui.engine.hibernate;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinJvmFieldEntity;
import io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinLateinitEntity;
import io.github.jdubois.bootui.engine.support.KotlinReflection;
import jakarta.persistence.Basic;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Lob;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderBy;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.io.Serializable;
import java.lang.reflect.Method;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.Cache;
import org.hibernate.annotations.CacheConcurrencyStrategy;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.NaturalId;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Persistable;

class HibernateRulesTests {

    private static HibernateContext context(TestEnvironment environment, Class<?>... entityTypes) {
        return new HibernateContext(
                List.of(entityTypes).stream()
                        .map(HibernateEntityModel::fromClass)
                        .toList(),
                List.of(),
                environment.lookup(),
                environment.activeProfiles(),
                "7.3.9.Final");
    }

    private static HibernateContext context(
            TestEnvironment environment, List<HibernateRepositoryModel> repositories, Class<?>... entityTypes) {
        return new HibernateContext(
                List.of(entityTypes).stream()
                        .map(HibernateEntityModel::fromClass)
                        .toList(),
                repositories,
                environment.lookup(),
                environment.activeProfiles(),
                "7.3.9.Final");
    }

    private static HibernateRepositoryMethodModel queryMethod(
            String name, String query, List<Class<?>> parameterTypes) {
        return new HibernateRepositoryMethodModel(
                "com.example.Repo",
                name,
                Object.class,
                List.class,
                query,
                false,
                null,
                false,
                false,
                false,
                false,
                parameterTypes);
    }

    private static HibernateRepositoryMethodModel repositoryMethod(
            String name,
            Class<?> returnType,
            String query,
            boolean nativeQuery,
            boolean hasPageableParameter,
            boolean modifying,
            boolean clearAutomatically,
            boolean flushAutomatically) {
        return new HibernateRepositoryMethodModel(
                "com.example.Repo",
                name,
                Object.class,
                returnType,
                query,
                nativeQuery,
                null,
                hasPageableParameter,
                modifying,
                clearAutomatically,
                flushAutomatically,
                List.of());
    }

    // --- HIB-FETCH-001 / HIB-FETCH-010 --------------------------------------

    @Test
    void eagerToOneDefaultsAndExplicitDeclarationsAreMediumReviewFindingsOnly() {
        HibernateRuleResultDto result =
                new EagerFetchRule().evaluate(context(new TestEnvironment(), EagerFetchMappings.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.violationCount()).isEqualTo(4);
        assertThat(result.sampleViolations())
                .containsExactlyInAnyOrder(
                        EagerFetchMappings.class.getName() + "#defaultManyToOne is mapped as FetchType.EAGER.",
                        EagerFetchMappings.class.getName() + "#explicitManyToOne is mapped as FetchType.EAGER.",
                        EagerFetchMappings.class.getName() + "#defaultOneToOne is mapped as FetchType.EAGER.",
                        EagerFetchMappings.class.getName() + "#explicitOneToOne is mapped as FetchType.EAGER.");
        assertThat(result.description()).contains("JPA's default", "does not establish query counts");
    }

    @Test
    void eagerCollectionsKeepHighSeverityWithoutDuplicatingToOneFindings() {
        HibernateRuleResultDto result =
                new EagerCollectionFetchRule().evaluate(context(new TestEnvironment(), EagerFetchMappings.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.violationCount()).isEqualTo(3);
        assertThat(result.sampleViolations())
                .containsExactlyInAnyOrder(
                        EagerFetchMappings.class.getName() + "#children is mapped as FetchType.EAGER.",
                        EagerFetchMappings.class.getName() + "#peers is mapped as FetchType.EAGER.",
                        EagerFetchMappings.class.getName()
                                + "#values is an @ElementCollection mapped as FetchType.EAGER.");
    }

    @Test
    void lazyAssociationsAndNonassociationValuesDoNotBecomeEagerFetchFindings() {
        for (HibernateRule rule : List.of(new EagerFetchRule(), new EagerCollectionFetchRule())) {
            HibernateContext context = context(new TestEnvironment(), LazyFetchMappings.class);

            assertThat(rule.evaluate(context).status()).isEqualTo(HibernateRuleSupport.PASS);
            assertThat(context.evidence().requiredUnknown()).isFalse();
        }
    }

    @Test
    void metamodelRelationshipsWithoutReadableFetchDeclarationsStayUnknown() {
        for (String type : List.of("MANY_TO_ONE", "ONE_TO_ONE", "ONE_TO_MANY", "MANY_TO_MANY", "ELEMENT_COLLECTION")) {
            HibernateAttributeModel xml = new HibernateAttributeModel(
                    "XmlOwner", "relationship", Object.class, Object.class, type, false, true, List.of());
            HibernateContext context = new HibernateContext(
                    List.of(new HibernateEntityModel("XmlOwner", null, List.of(xml))),
                    List.of(),
                    key -> null,
                    List.of());
            HibernateRule rule = xml.isToOneAssociation() ? new EagerFetchRule() : new EagerCollectionFetchRule();

            assertThat(rule.evaluate(context).status()).as(type).isEqualTo(HibernateRuleSupport.SKIPPED);
            assertThat(context.evidence().gaps()).as(type).containsOnlyKeys(HibernateEvidenceGap.FETCH_MAPPING);
        }
    }

    // --- HIB-ID-006 ---------------------------------------------------------

    @Test
    void identityBatchingRuleFlagsIdentityWhenBatchingConfigured() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.jpa.properties.hibernate.jdbc.batch_size", "25");

        HibernateRuleResultDto result =
                new IdentityDisablesBatchingRule().evaluate(context(environment, IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("GenerationType.IDENTITY"));
    }

    @Test
    void identityBatchingRuleSkipsWhenBatchingNotConfigured() {
        HibernateRuleResultDto result =
                new IdentityDisablesBatchingRule().evaluate(context(new TestEnvironment(), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    @Test
    void identityBatchingRulePassesForSequenceIdentifiers() {
        TestEnvironment environment = new TestEnvironment().withProperty("hibernate.jdbc.batch_size", "25");

        HibernateRuleResultDto result =
                new IdentityDisablesBatchingRule().evaluate(context(environment, SequenceEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-MAP-020 --------------------------------------------------------

    @Test
    void unidirectionalOneToManyJoinColumnRuleFlagsWritableJoinColumn() {
        HibernateRuleResultDto result = new UnidirectionalOneToManyJoinColumnRule()
                .evaluate(context(new TestEnvironment(), JoinColumnOneToManyEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("extra UPDATE"));
    }

    @Test
    void unidirectionalOneToManyJoinColumnRuleSkipsReadOnlyJoinColumn() {
        HibernateRuleResultDto result = new UnidirectionalOneToManyJoinColumnRule()
                .evaluate(context(new TestEnvironment(), ReadOnlyJoinColumnOneToManyEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void unidirectionalOneToManyJoinColumnRulePassesForMappedBy() {
        HibernateRuleResultDto result = new UnidirectionalOneToManyJoinColumnRule()
                .evaluate(context(new TestEnvironment(), MappedByOneToManyEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void queryShapeGapsNameTheSpecificObstacle() {
        java.util.Map<String, HibernateEvidenceGap> expected = new java.util.LinkedHashMap<>();
        expected.put(
                "select r from MultiCollectionRoot r join r.firstBag b join b.items",
                HibernateEvidenceGap.QUERY_JOIN_PATH);
        expected.put("select r from UnknownEntity r", HibernateEvidenceGap.QUERY_ENTITY);
        expected.put(
                "select r from MultiCollectionRoot r where r.id in (select 1 from MultiCollectionRoot x)",
                HibernateEvidenceGap.QUERY_SHAPE);
        expected.put("select r from MultiCollectionRoot r, UnknownEntity u", HibernateEvidenceGap.QUERY_SHAPE);
        expected.forEach((query, gap) -> {
            HibernateContext context = context(new TestEnvironment(), List.of(), MultiCollectionRoot.class);
            context.evidence().reset();

            assertThat(HibernateQueryShape.root(context, queryMethod("find", query, List.of()), false))
                    .as(query)
                    .isNull();
            assertThat(context.evidence().gaps()).as(query).containsOnlyKeys(gap);
        });
    }

    // --- HIB-QUERY-007 ------------------------------------------------------

    @Test
    void multipleCollectionJoinFetchRuleReviewsPossibleBagsWithoutClaimingAnException() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                MultiCollectionRoot.class,
                List.of(queryMethod(
                        "findAll",
                        "select r from MultiCollectionRoot r join fetch r.firstBag join fetch r.secondBag",
                        List.of())));

        HibernateRuleResultDto result = new MultipleCollectionJoinFetchRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), MultiCollectionRoot.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("classification is unobserved")
                        .doesNotContain("throws"));
    }

    @Test
    void multipleCollectionJoinFetchRuleFlagsMixedCollectionsAsMedium() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                MultiCollectionRoot.class,
                List.of(queryMethod(
                        "findAll",
                        "select r from MultiCollectionRoot r join fetch r.firstBag join fetch r.tagSet",
                        List.of())));

        HibernateRuleResultDto result = new MultipleCollectionJoinFetchRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), MultiCollectionRoot.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("may multiply result rows"));
    }

    @Test
    void multipleCollectionJoinFetchRulePassesForSingleCollectionFetch() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                MultiCollectionRoot.class,
                List.of(queryMethod(
                        "findAll", "select r from MultiCollectionRoot r join fetch r.firstBag", List.of())));

        HibernateRuleResultDto result = new MultipleCollectionJoinFetchRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), MultiCollectionRoot.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void multipleCollectionFetchKeepsJoinAliasesAndIgnoresQuotedOrCommentedFetchPaths() {
        Map<String, String> queries = Map.of(
                "select r from MultiCollectionRoot as r left join fetch r.firstBag a join fetch r.secondBag as b",
                "VIOLATION",
                "select r from MultiCollectionRoot r join fetch r.firstBag"
                        + " where 'join fetch r.secondBag' = 'not a fetch'",
                "PASS",
                "select r from MultiCollectionRoot r join fetch r.firstBag /* join fetch r.secondBag */",
                "PASS");
        queries.forEach((query, status) -> {
            HibernateContext context = context(
                    new TestEnvironment(),
                    List.of(new HibernateRepositoryModel(
                            "com.example.Repo",
                            MultiCollectionRoot.class,
                            List.of(queryMethod("find", query, List.of())))),
                    MultiCollectionRoot.class);
            assertThat(new MultipleCollectionJoinFetchRule().evaluate(context).status())
                    .as(query)
                    .isEqualTo(status);
            assertThat(context.evidence().requiredUnknown()).as(query).isFalse();
        });
    }

    @Test
    void multipleCollectionJoinFetchRuleReportsTheSameSeverityWhetherOrNotItFires() {
        HibernateRepositoryModel passing = new HibernateRepositoryModel(
                "com.example.Repo",
                MultiCollectionRoot.class,
                List.of(queryMethod(
                        "findAll", "select r from MultiCollectionRoot r join fetch r.firstBag", List.of())));
        HibernateRepositoryModel violating = new HibernateRepositoryModel(
                "com.example.Repo",
                MultiCollectionRoot.class,
                List.of(queryMethod(
                        "findAll",
                        "select r from MultiCollectionRoot r join fetch r.firstBag join fetch r.secondBag",
                        List.of())));

        HibernateRuleResultDto passResult = new MultipleCollectionJoinFetchRule()
                .evaluate(context(new TestEnvironment(), List.of(passing), MultiCollectionRoot.class));
        HibernateRuleResultDto violationResult = new MultipleCollectionJoinFetchRule()
                .evaluate(context(new TestEnvironment(), List.of(violating), MultiCollectionRoot.class));

        assertThat(passResult.status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(violationResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(passResult.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(violationResult.severity()).isEqualTo(passResult.severity());
    }

    // --- HIB-QUERY-008 ------------------------------------------------------

    @Test
    void bulkUpdateVersionRuleFlagsUpdateWithoutVersionAdvancement() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                PrimitiveVersionEntity.class,
                List.of(repositoryMethod(
                        "bumpStatus",
                        int.class,
                        "update PrimitiveVersionEntity e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto result = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), PrimitiveVersionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("bumpStatus", "PrimitiveVersionEntity", "without advancing its version"));
    }

    @Test
    void bulkUpdateVersionRulePassesForUnversionedEntity() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                IdentityEntity.class,
                List.of(repositoryMethod(
                        "bumpStatus",
                        int.class,
                        "update IdentityEntity e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto result = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void bulkUpdateVersionRulePassesForUpdateVersioned() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                PrimitiveVersionEntity.class,
                List.of(repositoryMethod(
                        "bumpStatus",
                        int.class,
                        "update versioned PrimitiveVersionEntity e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto result = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), PrimitiveVersionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void bulkUpdateVersionRulePassesForExplicitNumericIncrement() {
        for (String query : List.of(
                "update PrimitiveVersionEntity e set e.id = 1, e.version = e.version + 1",
                "update PrimitiveVersionEntity e set e.id = 1, e.version = (e.version + 1)",
                "update PrimitiveVersionEntity e set e.id = 1, e.version = 1 + e.version")) {
            HibernateRepositoryModel repository = new HibernateRepositoryModel(
                    "com.example.Repo",
                    PrimitiveVersionEntity.class,
                    List.of(repositoryMethod("bumpStatus", int.class, query, false, false, true, false, false)));

            HibernateRuleResultDto result = new BulkUpdateVersionRule()
                    .evaluate(context(new TestEnvironment(), List.of(repository), PrimitiveVersionEntity.class));

            assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
        }
    }

    @Test
    void bulkUpdateVersionRulePassesForTimestampFunctions() {
        for (String expression : List.of("CURRENT_TIMESTAMP", "current_timestamp()", "((current_timestamp ( )))")) {
            HibernateRuleResultDto result = evaluateObservedBulkUpdate(
                    TimestampVersionEntity.class,
                    "update TimestampVersionEntity e set e.id = :id, e.lastModified = " + expression);

            assertThat(result.status()).as(expression).isEqualTo(HibernateRuleSupport.PASS);
            assertThat(result.violationCount()).isZero();
        }
    }

    @Test
    void bulkUpdateVersionRulePassesForTemporalParametersIncludingInheritedAndPropertyAccessVersions() {
        for (Class<?> entityType : List.of(
                TimestampVersionEntity.class,
                InheritedInstantVersionEntity.class,
                PropertyDateTimeVersionEntity.class)) {
            for (String expression : List.of(":now", "?1", "((:now))")) {
                HibernateRuleResultDto result = evaluateObservedBulkUpdate(
                        entityType, "update " + entityType.getSimpleName() + " e set e.lastModified = " + expression);

                assertThat(result.status())
                        .as("%s: %s", entityType.getSimpleName(), expression)
                        .isEqualTo(HibernateRuleSupport.PASS);
                assertThat(result.violationCount()).isZero();
            }
        }
    }

    @Test
    void bulkUpdateVersionRulePassesForNumericParameters() {
        for (String expression : List.of(
                ":nextVersion", "?1", "e.version + :delta", ":delta + e.version", "e.version + ?1", "?1 + e.version")) {
            HibernateRuleResultDto result = evaluateObservedBulkUpdate(
                    PrimitiveVersionEntity.class, "update PrimitiveVersionEntity e set e.version = " + expression);

            assertThat(result.status()).as(expression).isEqualTo(HibernateRuleSupport.PASS);
            assertThat(result.violationCount()).isZero();
        }
    }

    @Test
    void bulkUpdateVersionRuleStillFlagsUnmaintainedTemporalVersions() {
        for (Class<?> entityType : List.of(
                TimestampVersionEntity.class,
                InheritedInstantVersionEntity.class,
                PropertyDateTimeVersionEntity.class)) {
            for (String clause : List.of(
                    "e.id = :id",
                    "e.lastModified = e.lastModified",
                    "e.lastModified = ((lastModified))",
                    "e.id = :id where e.lastModified = :now",
                    "e.id = :id /* e.lastModified = current_timestamp */")) {
                HibernateRuleResultDto result = evaluateObservedBulkUpdate(
                        entityType, "update " + entityType.getSimpleName() + " e set " + clause);

                assertThat(result.status())
                        .as("%s: %s", entityType.getSimpleName(), clause)
                        .isEqualTo(HibernateRuleSupport.VIOLATION);
                assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
                assertThat(result.violationCount()).isEqualTo(1);
            }
        }
    }

    private static HibernateRuleResultDto evaluateObservedBulkUpdate(Class<?> entityType, String query) {
        HibernateRepositoryMethodModel method = new HibernateRepositoryMethodModel(
                "com.example.Repo",
                "updateVersion",
                entityType,
                int.class,
                query,
                false,
                null,
                false,
                true,
                false,
                false,
                List.of(),
                new HibernateQueryEvidence(true, true, false, false, false, null, false, null, null, List.of()));
        HibernateContext observed = new HibernateContext(
                List.of(HibernateEntityModel.fromClass(entityType)),
                List.of(new HibernateRepositoryModel("com.example.Repo", entityType, List.of(method), true)),
                key -> null,
                List.of(),
                HibernateRuntimeVersion.parse("7.3.9.Final"),
                HibernateFactorySettings.unknown(),
                null,
                null,
                new HibernateEvaluationEvidence());
        return new BulkUpdateVersionRule().evaluate(observed);
    }

    @Test
    void bulkUpdateVersionRuleFlagsSelfAssignmentAndWhereClauseVersionPredicate() {
        // Self assignment: e.version = e.version or parenthesized e.version = (e.version) does not advance version
        for (String selfAssignQuery : List.of(
                "update PrimitiveVersionEntity e set e.id = 1, e.version = e.version",
                "update PrimitiveVersionEntity e set e.id = 1, e.version = (e.version)")) {
            HibernateRepositoryModel selfAssignRepo = new HibernateRepositoryModel(
                    "com.example.Repo",
                    PrimitiveVersionEntity.class,
                    List.of(repositoryMethod(
                            "selfAssign", int.class, selfAssignQuery, false, false, true, false, false)));

            HibernateRuleResultDto selfAssignResult = new BulkUpdateVersionRule()
                    .evaluate(context(new TestEnvironment(), List.of(selfAssignRepo), PrimitiveVersionEntity.class));

            assertThat(selfAssignResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        }

        // Predicate in WHERE clause only: where e.version = :v does not advance version
        HibernateRepositoryModel whereOnlyRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                PrimitiveVersionEntity.class,
                List.of(repositoryMethod(
                        "whereOnly",
                        int.class,
                        "update PrimitiveVersionEntity e set e.id = 1 where e.version = :expectedVersion",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto whereResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(whereOnlyRepo), PrimitiveVersionEntity.class));

        assertThat(whereResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void bulkUpdateVersionRuleDetectsInheritedAndPropertyAccessVersions() {
        // Inherited @Version from @MappedSuperclass
        HibernateRepositoryModel inheritedRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                InheritedVersionEntity.class,
                List.of(repositoryMethod(
                        "updateInherited",
                        int.class,
                        "update InheritedVersionEntity e set e.name = 'new'",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto inheritedResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(inheritedRepo), InheritedVersionEntity.class));

        assertThat(inheritedResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);

        // Property access @Version - flagged when not advancing version
        HibernateRepositoryModel propertyRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                PropertyVersionEntity.class,
                List.of(repositoryMethod(
                        "updateProperty",
                        int.class,
                        "update PropertyVersionEntity e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto propertyResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(propertyRepo), PropertyVersionEntity.class));

        assertThat(propertyResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);

        // Property access @Version - passes when advancing version
        HibernateRepositoryModel propertyWithIncRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                PropertyVersionEntity.class,
                List.of(repositoryMethod(
                        "updatePropertySafe",
                        int.class,
                        "update PropertyVersionEntity e set e.id = 1, e.version = e.version + 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto propertyWithIncResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(propertyWithIncRepo), PropertyVersionEntity.class));

        assertThat(propertyWithIncResult.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void bulkUpdateVersionRuleIgnoresNonModifyingOrNativeOrDeleteQueries() {
        HibernateRepositoryModel repo = new HibernateRepositoryModel(
                "com.example.Repo",
                PrimitiveVersionEntity.class,
                List.of(
                        // Not modifying
                        repositoryMethod(
                                "nonModifying",
                                int.class,
                                "update PrimitiveVersionEntity e set e.id = 1",
                                false,
                                false,
                                false,
                                false,
                                false),
                        // Native query
                        repositoryMethod(
                                "nativeQuery",
                                int.class,
                                "UPDATE primitive_version SET id = 1",
                                true,
                                false,
                                true,
                                false,
                                false),
                        // Delete query
                        repositoryMethod(
                                "deleteQuery",
                                int.class,
                                "delete from PrimitiveVersionEntity e where e.id = 1",
                                false,
                                false,
                                true,
                                false,
                                false)));

        HibernateRuleResultDto result = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(repo), PrimitiveVersionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void bulkUpdateVersionRuleHandlesQuotedStringsAndCommentsCorrectly() {
        // String literal contains 'set version = version + 1' but SET clause does not advance version
        HibernateRepositoryModel repoWithLiteral = new HibernateRepositoryModel(
                "com.example.Repo",
                PrimitiveVersionEntity.class,
                List.of(repositoryMethod(
                        "withLiteral",
                        int.class,
                        "update PrimitiveVersionEntity e set e.id = 1 /* update versioned */ -- set version = version + 1\n",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto result = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(repoWithLiteral), PrimitiveVersionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void bulkUpdateVersionRuleEntityNamedVersionedIsNotConfusedWithUpdateVersioned() {
        // Entity is named "Versioned" - without "update versioned", this is an unversioned update
        HibernateRepositoryModel unversionedRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                VersionedNamedEntity.class,
                List.of(repositoryMethod(
                        "updateUnversioned",
                        int.class,
                        "update Versioned e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto unversionedResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(unversionedRepo), VersionedNamedEntity.class));

        assertThat(unversionedResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);

        // With "update versioned", it is recognized as versioned
        HibernateRepositoryModel versionedRepo = new HibernateRepositoryModel(
                "com.example.Repo",
                VersionedNamedEntity.class,
                List.of(repositoryMethod(
                        "updateVersioned",
                        int.class,
                        "update versioned Versioned e set e.id = 1",
                        false,
                        false,
                        true,
                        false,
                        false)));

        HibernateRuleResultDto versionedResult = new BulkUpdateVersionRule()
                .evaluate(context(new TestEnvironment(), List.of(versionedRepo), VersionedNamedEntity.class));

        assertThat(versionedResult.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void bulkUpdateVersionRuleHandlesComplexExpressionsAndLongLiterals() {
        for (String query : List.of(
                "update PrimitiveVersionEntity e set e.id = coalesce(e.id, 0), e.version = e.version + 1L",
                "update PrimitiveVersionEntity e set e.id = coalesce(e.id, 0), e.version = 1L + e.version",
                "update PrimitiveVersionEntity e set e.id = coalesce(e.id, 0), e.version = (e.version) + (1)",
                "update PrimitiveVersionEntity e set e.id = coalesce(e.id, 0), e.version = (e.version) + (1L)")) {
            HibernateRepositoryModel repo = new HibernateRepositoryModel(
                    "com.example.Repo",
                    PrimitiveVersionEntity.class,
                    List.of(repositoryMethod(
                            "updateWithComplexExpr", int.class, query, false, false, true, false, false)));

            HibernateRuleResultDto result = new BulkUpdateVersionRule()
                    .evaluate(context(new TestEnvironment(), List.of(repo), PrimitiveVersionEntity.class));

            assertThat(result.status())
                    .as("Expected query to pass version maintenance check: %s", query)
                    .isEqualTo(HibernateRuleSupport.PASS);
        }
    }

    @Test
    void bulkUpdateVersionRuleSkipsWhenMissingEvidenceOrSubquery() {
        // Query with subquery in observed context causes missing evidence -> SKIPPED
        HibernateRepositoryMethodModel subqueryMethod = new HibernateRepositoryMethodModel(
                "com.example.Repo",
                "updateWithSubquery",
                Object.class,
                int.class,
                "update PrimitiveVersionEntity e set e.id = 1 where e.id in (select x.id from Other x)",
                false,
                null,
                false,
                true,
                false,
                false,
                List.of(),
                new HibernateQueryEvidence(true, true, true, false, false, null, false, null, null, List.of()));

        HibernateRepositoryModel subqueryRepo =
                new HibernateRepositoryModel("com.example.Repo", PrimitiveVersionEntity.class, List.of(subqueryMethod));

        HibernateContext observed = new HibernateContext(
                List.of(HibernateEntityModel.fromClass(PrimitiveVersionEntity.class)),
                List.of(subqueryRepo),
                key -> null,
                List.of(),
                HibernateRuntimeVersion.parse("7.3.9.Final"),
                HibernateFactorySettings.unknown(),
                null,
                null,
                new HibernateEvaluationEvidence());

        HibernateRuleResultDto subqueryResult = new BulkUpdateVersionRule().evaluate(observed);
        assertThat(subqueryResult.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    // --- HIB-CONFIG-002 -----------------------------------------------------

    @Test
    void riskyDdlAutoRuleUsesCriticalForCreateInProduction() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "create-drop");
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.CRITICAL);
        // A configuration finding names no code element, so it carries no location.
        assertThat(result.sampleViolations()).isNotEmpty();
        assertThat(result.sampleLocations()).isEmpty();
    }

    @Test
    void riskyDdlAutoRuleUsesHighForUpdateInProduction() {
        TestEnvironment environment = new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "update");
        environment.setActiveProfiles("production");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
    }

    @Test
    void riskyDdlAutoRuleUsesInfoForDevProfile() {
        TestEnvironment environment = new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "update");
        environment.setActiveProfiles("dev");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
    }

    @Test
    void riskyDdlAutoRuleUsesMediumWithoutProfile() {
        TestEnvironment environment = new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "update");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
    }

    @Test
    void riskyDdlAutoRuleLetsProductionWinOverTestProfile() {
        TestEnvironment environment = new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "create");
        environment.setActiveProfiles("prod", "test");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.CRITICAL);
    }

    @Test
    void riskyDdlAutoRulePassesForTestProfile() {
        TestEnvironment environment = new TestEnvironment().withProperty("spring.jpa.hibernate.ddl-auto", "create");
        environment.setActiveProfiles("test");

        HibernateRuleResultDto result = new RiskyDdlAutoRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-FETCH-005 / HIB-FETCH-007 -------------------------------------

    @Test
    void lobLazyFetchRuleNeverRecommendsLazyWithoutEnhancement() {
        HibernateRuleResultDto result =
                new LobLazyFetchRule().evaluate(context(new TestEnvironment(), EagerLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void lobLazyFetchRuleDoesNotTrustAnUnverifiedEnhancementSetting() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("hibernate.enhancer.enableLazyInitialization", "true");

        HibernateRuleResultDto result = new LobLazyFetchRule().evaluate(context(environment, EagerLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void lazyBasicRuleFlagsIneffectiveLazyAttributeWithoutEnhancement() {
        HibernateRuleResultDto result =
                new LazyBasicWithoutEnhancementRule().evaluate(context(new TestEnvironment(), LazyLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("not bytecode enhanced"));
    }

    @Test
    void lobLazyFetchRuleRecommendsLazyWhenAnAdapterVerifiesEnhancement() {
        TestEnvironment environment =
                new TestEnvironment().withProperty(HibernateScanner.BYTECODE_ENHANCEMENT_VERIFIED_PROPERTY, "true");

        HibernateRuleResultDto result = new LobLazyFetchRule().evaluate(context(environment, EagerLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void lazyBasicRuleDoesNotTrustAnUnverifiedEnhancementSetting() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("hibernate.enhancer.enableLazyInitialization", "true");

        HibernateRuleResultDto result =
                new LazyBasicWithoutEnhancementRule().evaluate(context(environment, LazyLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void lazyBasicRulePassesWhenAnAdapterVerifiesEnhancement() {
        TestEnvironment environment =
                new TestEnvironment().withProperty(HibernateScanner.BYTECODE_ENHANCEMENT_VERIFIED_PROPERTY, "true");

        HibernateRuleResultDto result =
                new LazyBasicWithoutEnhancementRule().evaluate(context(environment, LazyLobEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-MAP-003 --------------------------------------------------------

    @Test
    void ordinalEnumRuleFlagsExplicitOrdinalAsInfo() {
        HibernateRuleResultDto result =
                new ExplicitOrdinalEnumRule().evaluate(context(new TestEnvironment(), ExplicitOrdinalEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("explicitly uses"));
    }

    @Test
    void enumRulesExemptJdbcTypeCodeNamedEnumVarcharAndClassLevelConvert() {
        HibernateContext exempted = context(
                new TestEnvironment(),
                JdbcTypeCodeEnumEntity.class,
                ClassConvertedEnumEntity.class,
                RepeatableClassConvertedEnumEntity.class,
                NestedEmbeddedConvertedEnumEntity.class);
        assertThat(new OrdinalEnumRule().evaluate(exempted).status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(new ExplicitOrdinalEnumRule().evaluate(exempted).status()).isEqualTo(HibernateRuleSupport.PASS);

        HibernateContext nonMatching = context(
                new TestEnvironment(),
                UnrelatedClassConvertedEnumEntity.class,
                OrdinalJdbcTypeCodeEnumEntity.class,
                DisabledEmbeddedConvertedEnumEntity.class);
        HibernateRuleResultDto ordinalResult = new OrdinalEnumRule().evaluate(nonMatching);
        assertThat(ordinalResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(ordinalResult.violationCount()).isEqualTo(3);
    }

    // --- HIB-CONFIG-008 -----------------------------------------------------

    @Test
    void providerDisablesAutocommitRuleFlagsWhenHikariDisablesAutoCommit() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.datasource.hikari.auto-commit", "false");

        HibernateRuleResultDto result = new ProviderDisablesAutocommitRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void providerDisablesAutocommitRulePassesWhenPropertyEnabled() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("spring.datasource.hikari.auto-commit", "false")
                .withProperty("hibernate.connection.provider_disables_autocommit", "true");

        HibernateRuleResultDto result = new ProviderDisablesAutocommitRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void providerDisablesAutocommitRuleSkipsWhenSignalUnknown() {
        HibernateRuleResultDto result = new ProviderDisablesAutocommitRule().evaluate(context(new TestEnvironment()));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    // --- HIB-CONFIG-009 -----------------------------------------------------

    @Test
    void inClausePaddingRuleMatchesNamedParameterInPredicate() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                IdentityEntity.class,
                List.of(queryMethod(
                        "findByIds", "select o from IdentityEntity o where o.id in :ids", List.of(List.class))));

        HibernateRuleResultDto result = new InClausePaddingRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void inClausePaddingRuleDoesNotMatchJoinKeyword() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                IdentityEntity.class,
                List.of(queryMethod(
                        "findWithJoin",
                        "select o from IdentityEntity o join fetch o.lines where o.code = :code",
                        List.of(List.class))));

        HibernateRuleResultDto result = new InClausePaddingRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void inClausePaddingRuleIgnoresInsideQuotedLiteral() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                IdentityEntity.class,
                List.of(queryMethod(
                        "findByLabel",
                        "select o from IdentityEntity o where o.label = 'shipped in (transit)' and o.id = :id",
                        List.of(List.class))));

        HibernateRuleResultDto result = new InClausePaddingRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-QUERY-001 ------------------------------------------------------

    @Test
    void modifyingRuleFlagsFlushWithoutClearAutomatically() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                Object.class,
                List.of(repositoryMethod(
                        "updateAll", int.class, "update Entity e set e.value = 1", false, false, true, false, true)));

        HibernateRuleResultDto result =
                new ModifyingClearAutomaticallyRule().evaluate(context(new TestEnvironment(), List.of(repository)));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("flushAutomatically=true does not clear"));
    }

    @Test
    void modifyingRulePassesWhenClearAutomaticallyIsEnabled() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                Object.class,
                List.of(repositoryMethod(
                        "updateAll", int.class, "update Entity e set e.value = 1", false, false, true, true, false)));

        HibernateRuleResultDto result =
                new ModifyingClearAutomaticallyRule().evaluate(context(new TestEnvironment(), List.of(repository)));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-QUERY-003 ------------------------------------------------------

    @Test
    void nativePageQueryWithoutCountQueryIsAnInformationalReview() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                Object.class,
                List.of(repositoryMethod(
                        "findPage", Page.class, "select * from entity_table", true, true, false, false, false)));

        HibernateRuleResultDto result =
                new NativePagedQueryCountRule().evaluate(context(new TestEnvironment(), List.of(repository)));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
    }

    @Test
    void nativeListQueryWithPageableDoesNotRequireCountQuery() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.Repo",
                Object.class,
                List.of(repositoryMethod(
                        "findSlice", List.class, "select * from entity_table", true, true, false, false, false)));

        HibernateRuleResultDto result =
                new NativePagedQueryCountRule().evaluate(context(new TestEnvironment(), List.of(repository)));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-CONFIG-015 -----------------------------------------------------

    @Test
    void deferDatasourceInitializationRuleReportsOrderingWhenDdlAutoIsUnset() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.jpa.defer-datasource-initialization", "true");

        HibernateRuleResultDto result = new DeferDatasourceInitializationRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("after JPA initialization"));
    }

    @Test
    void deferDatasourceInitializationRuleDoesNotClaimValidateMakesItIneffective() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("spring.jpa.defer-datasource-initialization", "true")
                .withProperty("spring.jpa.hibernate.ddl-auto", "validate");

        HibernateRuleResultDto result = new DeferDatasourceInitializationRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations()).noneMatch(sample -> sample.contains("has no effect"));
    }

    @Test
    void deferDatasourceInitializationRuleReportsOrderingForCreate() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("spring.jpa.defer-datasource-initialization", "true")
                .withProperty("spring.jpa.hibernate.ddl-auto", "create");

        HibernateRuleResultDto result = new DeferDatasourceInitializationRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
    }

    // --- HIB-CONFIG-017 -----------------------------------------------------

    @Test
    void formatSqlInProductionRulePassesWhenSqlLoggingIsOff() {
        TestEnvironment environment = new TestEnvironment().withProperty("hibernate.format_sql", "true");
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new FormatSqlInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void formatSqlInProductionRuleFlagsFormattedSqlWhenLoggingIsEnabled() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("hibernate.format_sql", "true")
                .withProperty("hibernate.show_sql", "true");
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new FormatSqlInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    // --- HIB-MAP-006 --------------------------------------------------------

    @Test
    void oneToOneWithoutMapsIdRuleUsesMediumForDependentAssociation() {
        HibernateRuleResultDto result =
                new OneToOneWithoutMapsIdRule().evaluate(context(new TestEnvironment(), DependentOneToOneEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
    }

    @Test
    void oneToOneWithoutMapsIdRuleUsesLowForPlainAssociation() {
        HibernateRuleResultDto result =
                new OneToOneWithoutMapsIdRule().evaluate(context(new TestEnvironment(), PlainOneToOneEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.LOW);
    }

    // --- HIB-MAP-002 --------------------------------------------------------

    @Test
    void manyToManyListRuleAcceptsIntentionalOrderedLists() {
        HibernateRuleResultDto result =
                new ManyToManyListRule().evaluate(context(new TestEnvironment(), OrderedManyToManyEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(result.sampleViolations()).isEmpty();
    }

    // --- HIB-MAP-011 / HIB-MAP-018 -----------------------------------------

    @Test
    void finalEntityRulePassesWhenAnAdapterVerifiesEnhancement() {
        TestEnvironment environment =
                new TestEnvironment().withProperty(HibernateScanner.BYTECODE_ENHANCEMENT_VERIFIED_PROPERTY, "true");

        HibernateRuleResultDto result = new FinalEntityRule().evaluate(context(environment, FinalEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void nonOwningOneToOneRuleDoesNotTrustAnUnverifiedEnhancementSetting() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("hibernate.enhancer.enableLazyInitialization", "true");

        HibernateRuleResultDto result =
                new NonOwningOneToOneEnhancementRule().evaluate(context(environment, InverseOneToOneEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void nonOwningOneToOneRulePassesWhenAnAdapterVerifiesEnhancement() {
        TestEnvironment environment =
                new TestEnvironment().withProperty(HibernateScanner.BYTECODE_ENHANCEMENT_VERIFIED_PROPERTY, "true");

        HibernateRuleResultDto result =
                new NonOwningOneToOneEnhancementRule().evaluate(context(environment, InverseOneToOneEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-CACHE-003 ------------------------------------------------------

    @Test
    void immutableEntityCacheRuleFlagsMutableCacheStrategy() {
        HibernateRuleResultDto result = new ImmutableEntityCacheStrategyRule()
                .evaluate(context(new TestEnvironment(), ImmutableReadWriteCacheEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void immutableEntityCacheRulePassesForReadOnlyStrategy() {
        HibernateRuleResultDto result = new ImmutableEntityCacheStrategyRule()
                .evaluate(context(new TestEnvironment(), ImmutableReadOnlyCacheEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-MAP-010 --------------------------------------------------------

    @Test
    void elementCollectionListOrderRulePassesWithOrderColumn() {
        HibernateRuleResultDto result = new ElementCollectionListOrderRule()
                .evaluate(context(new TestEnvironment(), OrderColumnElementCollectionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void elementCollectionListOrderRuleFlagsPlainListWithNoOrderingAnnotation() {
        HibernateRuleResultDto result = new ElementCollectionListOrderRule()
                .evaluate(context(new TestEnvironment(), UnorderedElementCollectionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("without @OrderColumn"));
    }

    @Test
    void elementCollectionListOrderRuleFlagsOrderByAloneBecauseItIsNotPersisted() {
        // @OrderBy only adds a query-time SQL ORDER BY and is never persisted, so Hibernate still cannot
        // compute a minimal diff on mutation - it is not a valid alternative to @OrderColumn.
        HibernateRuleResultDto result = new ElementCollectionListOrderRule()
                .evaluate(context(new TestEnvironment(), OrderByOnlyElementCollectionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("without @OrderColumn")
                        .contains("@OrderBy only affects read-time ordering"));
    }

    // --- HIB-ENTITY-005 ------------------------------------------------------
    //
    // isPanacheFieldAccessRewriteActive() is a raw Class.forName classpath probe, so its "Panache present"
    // branch can only be exercised with a real io.quarkus.hibernate.*.panache.PanacheEntityBase class on the
    // JVM classpath. Adding one as a test fixture would make it "present" for every test in this module (the
    // JVM has no per-test classpath isolation), which would silently turn this rule's evaluateRule() into an
    // unconditional pass() everywhere else this module scans a public field - including the unrelated
    // HibernateScannerTests fixtures that intentionally assert a HIB-ENTITY-005 violation. So, matching the
    // untested classpath-presence precedent in AiFrameworkDetector, only the real-world default (Panache
    // absent) is exercised here; the "present" branch is reviewed by inspection, not by an automated fixture.

    @Test
    void publicPersistentFieldRuleFlagsPublicFieldWhenPanacheIsAbsent() {
        HibernateRuleResultDto result =
                new PublicPersistentFieldRule().evaluate(context(new TestEnvironment(), PublicFieldEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("is exposed as a public field"));
    }

    @Test
    void publicPersistentFieldRuleIgnoresTransientPublicFields() {
        HibernateRuleResultDto result = new PublicPersistentFieldRule()
                .evaluate(context(new TestEnvironment(), PublicTransientAndPersistentFieldEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("persistentName"));
        assertThat(result.sampleViolations())
                .noneSatisfy(sample -> assertThat(sample).contains("cachedFlag"));
    }

    @Test
    void publicPersistentFieldRuleIgnoresPropertyAccessGetters() throws NoSuchMethodException {
        // HibernateEntityModel.fromClass() (used by every other fixture via the context(...) helper) walks
        // fields and methods separately, so it cannot reproduce the real bug: the actual scan path,
        // JpaMetamodelReader.toAttributeModel(), resolves one Member per JPA attribute via
        // attribute.getJavaMember() and always passes the plain attribute name ("name", never "name()"), even
        // when that Member is a public getter Method for a property-access (getter-mapped) entity. Building
        // the attribute with HibernateAttributeModel.fromMember(...) directly - exactly as JpaMetamodelReader
        // does - reproduces that path here.
        Method getter = PropertyAccessEntity.class.getDeclaredMethod("getName");
        HibernateAttributeModel propertyAttribute = HibernateAttributeModel.fromMember("name", getter, "BASIC");
        HibernateEntityModel entity = new HibernateEntityModel(
                PropertyAccessEntity.class.getName(), PropertyAccessEntity.class, List.of(propertyAttribute));
        HibernateContext context = new HibernateContext(
                List.of(entity), List.of(), new TestEnvironment().lookup(), List.of(), "7.3.9.Final");

        HibernateRuleResultDto result = new PublicPersistentFieldRule().evaluate(context);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void publicPersistentFieldRuleIgnoresKotlinPropertyBackingFields() {
        HibernateRuleResultDto result =
                new PublicPersistentFieldRule().evaluate(context(new TestEnvironment(), KotlinLateinitEntity.class));

        // lateinit leaves the backing field public so the initialisation check can run from outside the
        // class, while every access still goes through the generated accessors. Kotlin offers no way to
        // make that field private, so the finding would ask for a change nobody can make.
        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void publicPersistentFieldRuleStillFlagsKotlinJvmFieldProperties() {
        HibernateRuleResultDto result =
                new PublicPersistentFieldRule().evaluate(context(new TestEnvironment(), KotlinJvmFieldEntity.class));

        // @JvmField is the author asking for a plain public field, and generates no accessors at all.
        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("code"));
    }

    @Test
    void kotlinAccessorPairsAreRecognisedForEveryPropertyNameShape() {
        assertThat(KotlinReflection.isAccessorBackedProperty(KotlinLateinitEntity.class, "name"))
                .isTrue();
        // "isoCode" only looks like the boolean spelling: its accessors are getIsoCode / setIsoCode.
        assertThat(KotlinReflection.isAccessorBackedProperty(KotlinLateinitEntity.class, "isoCode"))
                .isTrue();
        // "isActive" is the boolean spelling: isActive / setActive, with no "get" and no "setIsActive".
        assertThat(KotlinReflection.isAccessorBackedProperty(KotlinLateinitEntity.class, "isActive"))
                .isTrue();
        assertThat(KotlinReflection.isAccessorBackedProperty(KotlinJvmFieldEntity.class, "code"))
                .isFalse();
        assertThat(KotlinReflection.isAccessorBackedProperty(PublicFieldEntity.class, "name"))
                .isFalse();
    }

    @Test
    void isPanacheFieldAccessRewriteActiveIsFalseWithoutPanacheOnClasspath() {
        assertThat(HibernateRuleModelSupport.isPanacheFieldAccessRewriteActive())
                .isFalse();
    }

    // --- HIB-ID-004 -----------------------------------------------------------

    @Test
    void generatedValueWithoutStrategyRuleFlagsMissingStrategyOnPlainEntity() {
        HibernateRuleResultDto result = new GeneratedValueWithoutStrategyRule()
                .evaluate(context(new TestEnvironment(), AutoGeneratedValueEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("@GeneratedValue without an explicit strategy"));
    }

    @Test
    void generatedValueWithoutStrategyRuleSkipsFrameworkDeclaredPanacheIdentifierButFlagsAppOwnedOnes()
            throws NoSuchFieldException {
        // Built by hand (entityName overridden to the Panache FQN) instead of via a fixture class that
        // extends a real io.quarkus.hibernate.orm.panache.PanacheEntity, so this test does not depend on any
        // class being added to the shared module classpath (see the HIB-ENTITY-005 section above for why that
        // would be unsafe here). The rule reads attribute.entityName(), which HibernateAttributeModel.from(...)
        // always sets to the *declaring* class - exactly what distinguishes a framework-inherited id from one
        // the application declares itself, even on a class that otherwise extends a Panache base class.
        HibernateAttributeModel template =
                HibernateAttributeModel.from(AutoGeneratedValueEntity.class.getDeclaredField("id"));
        HibernateAttributeModel panacheFrameworkIdentifier =
                withEntityName(template, "io.quarkus.hibernate.orm.panache.PanacheEntity");
        HibernateAttributeModel appOwnedIdentifier = withEntityName(template, "com.example.PanacheProductWithOwnId");

        HibernateEntityModel panacheEntity =
                new HibernateEntityModel("com.example.PanacheProduct", null, List.of(panacheFrameworkIdentifier));
        HibernateEntityModel appOwnedIdEntity =
                new HibernateEntityModel("com.example.PanacheProductWithOwnId", null, List.of(appOwnedIdentifier));
        HibernateContext context = new HibernateContext(
                List.of(panacheEntity, appOwnedIdEntity),
                List.of(),
                new TestEnvironment().lookup(),
                List.of(),
                "7.3.9.Final");

        HibernateRuleResultDto result = new GeneratedValueWithoutStrategyRule().evaluate(context);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations()).hasSize(1);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("PanacheProductWithOwnId#id"));
    }

    @Test
    void generatedValueWithoutStrategyRuleSkipsUuidIdentifiersSoOnlyHibId005OwnsThem() {
        // A UUID-typed @Id @GeneratedValue with no explicit strategy resolves to Hibernate's UuidGenerator, not
        // a sequence, so HIB-ID-004's "AUTO always resolves to a sequence" rationale does not apply to it; that
        // finding belongs exclusively to HIB-ID-005, which is asserted separately below.
        HibernateContext context = context(new TestEnvironment(), UuidIdentifierEntity.class);

        HibernateRuleResultDto result = new GeneratedValueWithoutStrategyRule().evaluate(context);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-ID-005 -----------------------------------------------------------

    @Test
    void uuidIdentifierGeneratorRuleFlagsUuidIdWithoutUuidGeneratorAndOnlyThatRuleFires() {
        HibernateContext context = context(new TestEnvironment(), UuidIdentifierEntity.class);

        HibernateRuleResultDto uuidResult = new UuidIdentifierGeneratorRule().evaluate(context);
        HibernateRuleResultDto generatedValueResult = new GeneratedValueWithoutStrategyRule().evaluate(context);

        assertThat(uuidResult.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(uuidResult.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("supported generated UUID", "not observed"));
        assertThat(generatedValueResult.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void uuidIdentifierGeneratorRuleDoesNotInferIndexLocalityFromHibernate7() {
        HibernateEntityModel entity = HibernateEntityModel.fromClass(UuidIdentifierEntity.class);
        HibernateContext context = new HibernateContext(
                List.of(entity), List.of(), new TestEnvironment().lookup(), List.of(), "7.0.0.Final");

        HibernateRuleResultDto result = new UuidIdentifierGeneratorRule().evaluate(context);

        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("not observed")
                        .doesNotContain("style = VERSION_7", "style = TIME"));
    }

    @Test
    void uuidIdentifierGeneratorRuleDoesNotPrescribeTimeStyleBeforeHibernate7() {
        HibernateEntityModel entity = HibernateEntityModel.fromClass(UuidIdentifierEntity.class);
        HibernateContext context = new HibernateContext(
                List.of(entity), List.of(), new TestEnvironment().lookup(), List.of(), "6.6.5.Final");

        HibernateRuleResultDto result = new UuidIdentifierGeneratorRule().evaluate(context);

        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("not observed")
                        .doesNotContain("style = TIME")
                        .doesNotContain("VERSION_7")
                        .doesNotContain("VERSION_6"));
    }

    @Test
    void uuidIdentifierGeneratorRuleChecksUuidGeneratorStyleForMonotonicOrdering() {
        HibernateContext monotonicContext = context(
                new TestEnvironment(),
                List.of(new HibernateRepositoryModel("Repo", Version7UuidEntity.class, List.of(), true)),
                Version7UuidEntity.class,
                Version6UuidEntity.class,
                CustomAlgorithmUuidEntity.class);
        HibernateRuleResultDto monotonic = new UuidIdentifierGeneratorRule().evaluate(monotonicContext);
        assertThat(monotonic.status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(new AssignedIdPersistableRule().evaluate(monotonicContext).status())
                .isEqualTo(HibernateRuleSupport.PASS);

        HibernateRuleResultDto nonMonotonic = new UuidIdentifierGeneratorRule()
                .evaluate(context(
                        new TestEnvironment(),
                        DefaultStyleUuidEntity.class,
                        RandomStyleUuidEntity.class,
                        TimeStyleUuidEntity.class));
        assertThat(nonMonotonic.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(nonMonotonic.violationCount()).isEqualTo(3);
        assertThat(nonMonotonic.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("DefaultStyleUuidEntity#id", "style = AUTO"))
                .anySatisfy(sample -> assertThat(sample).contains("RandomStyleUuidEntity#id", "style = RANDOM"))
                .anySatisfy(sample -> assertThat(sample).contains("TimeStyleUuidEntity#id", "style = TIME"));
    }

    @Test
    void derivedDeleteByQueryRuleExcludesSingleRowIdAndNaturalIdDeletes() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.NaturalIdOrderRepository",
                CompositeNaturalIdEntity.class,
                List.of(
                        derivedDeleteMethod(
                                "removeByOrderIdEquals", CompositeNaturalIdEntity.class, List.of(Long.class), true),
                        derivedDeleteMethod(
                                "deleteByTenantAndCode",
                                CompositeNaturalIdEntity.class,
                                List.of(String.class, String.class),
                                true),
                        derivedDeleteMethod("deleteById", CompositeNaturalIdEntity.class, List.of(String.class), true),
                        derivedDeleteMethod(
                                "deleteByTenant", CompositeNaturalIdEntity.class, List.of(String.class), true),
                        derivedDeleteMethod("deleteByIdIn", CompositeNaturalIdEntity.class, List.of(List.class), true),
                        derivedDeleteMethod(
                                "deleteByStatus", CompositeNaturalIdEntity.class, List.of(String.class), true)));

        HibernateRuleResultDto result = new DerivedDeleteByQueryRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), CompositeNaturalIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.violationCount()).isEqualTo(4);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("#deleteById "))
                .anySatisfy(sample -> assertThat(sample).contains("#deleteByTenant "))
                .anySatisfy(sample -> assertThat(sample).contains("#deleteByIdIn "))
                .anySatisfy(sample -> assertThat(sample).contains("#deleteByStatus "))
                .noneMatch(sample ->
                        sample.contains("#removeByOrderIdEquals ") || sample.contains("#deleteByTenantAndCode "));
    }

    @Test
    void sqlLoggingInProductionRuleIgnoresBindLoggerAndFlagsOnlyStatementLogging() {
        TestEnvironment binderOnly =
                new TestEnvironment().withProperty("logging.level.org.hibernate.orm.jdbc.bind", "TRACE");
        binderOnly.setActiveProfiles("prod");
        assertThat(new SqlLoggingInProductionRule()
                        .evaluate(context(binderOnly))
                        .status())
                .isEqualTo(HibernateRuleSupport.PASS);

        HibernatePersistenceUnitObservation unit = new HibernatePersistenceUnitObservation(
                "orders",
                "orders",
                List.of(HibernateEntityModel.fromClass(IdentityEntity.class)),
                List.of(),
                "7.4.5.Final",
                HibernateObservationFixtures.settings(new TestEnvironment()),
                false);
        HibernateContext observedBinderOnly = HibernateContext.observed(
                unit, new HibernateApplicationFacts(List.of("prod"), false, false, true, false));
        assertThat(new SqlLoggingInProductionRule().evaluate(observedBinderOnly).status())
                .isEqualTo(HibernateRuleSupport.PASS);

        HibernateContext observedSql = HibernateContext.observed(
                unit, new HibernateApplicationFacts(List.of("prod"), false, true, false, false));
        assertThat(new SqlLoggingInProductionRule().evaluate(observedSql).status())
                .isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void failOnPaginationOverCollectionFetchRuleSkipsWhenUnitHasZeroCollections() {
        HibernateContext withoutCollections = context(new TestEnvironment(), IdentityEntity.class);
        HibernateRuleResultDto skipped = new FailOnPaginationOverCollectionFetchRule().evaluate(withoutCollections);
        assertThat(skipped.status()).isEqualTo(HibernateRuleSupport.SKIPPED);

        HibernateContext withCollections = context(new TestEnvironment(), SubselectCollectionEntity.class);
        HibernateRuleResultDto violation = new FailOnPaginationOverCollectionFetchRule().evaluate(withCollections);
        assertThat(violation.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void isFrameworkDeclaredPanacheIdentifierMatchesBothOrmAndReactiveBaseClasses() {
        HibernateAttributeModel ormIdentifier = new HibernateAttributeModel(
                "io.quarkus.hibernate.orm.panache.PanacheEntity",
                "id",
                Long.class,
                Long.class,
                null,
                true,
                true,
                List.of());
        HibernateAttributeModel reactiveIdentifier = new HibernateAttributeModel(
                "io.quarkus.hibernate.reactive.panache.PanacheEntity",
                "id",
                Long.class,
                Long.class,
                null,
                true,
                true,
                List.of());
        HibernateAttributeModel applicationOwnedIdentifier = new HibernateAttributeModel(
                "com.example.Order", "id", Long.class, Long.class, null, false, true, List.of());

        assertThat(HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(ormIdentifier))
                .isTrue();
        assertThat(HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(reactiveIdentifier))
                .isTrue();
        assertThat(HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(applicationOwnedIdentifier))
                .isFalse();
    }

    // --- HIB-ENTITY-006 --------------------------------------------------------

    @Test
    void primitiveIdentifierOrVersionRuleAcceptsLegalPrimitiveIdentifier() {
        HibernateRuleResultDto result = new PrimitiveIdentifierOrVersionRule()
                .evaluate(context(new TestEnvironment(), PrimitiveIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(result.sampleViolations()).isEmpty();
    }

    @Test
    void primitiveIdentifierOrVersionRuleFlagsPrimitiveVersion() {
        HibernateRuleResultDto result = new PrimitiveIdentifierOrVersionRule()
                .evaluate(context(
                        new TestEnvironment(),
                        List.of(new HibernateRepositoryModel("Repo", PrimitiveVersionEntity.class, List.of(), true)),
                        PrimitiveVersionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("primitive int"));
    }

    @Test
    void primitiveIdentifierOrVersionRulePassesForWrapperTypes() {
        HibernateRuleResultDto result =
                new PrimitiveIdentifierOrVersionRule().evaluate(context(new TestEnvironment(), SequenceEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-ENTITY-007 --------------------------------------------------------

    @Test
    void assignedIdPersistableRuleFlagsAssignedIdWithoutPersistable() {
        HibernateRepositoryModel repository =
                new HibernateRepositoryModel("com.example.Repo", AssignedIdEntity.class, List.of());
        HibernateRuleResultDto result = new AssignedIdPersistableRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), AssignedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("no nullable @Version", "Persistable"));
    }

    @Test
    void assignedIdPersistableRulePassesWhenEntityImplementsPersistable() {
        HibernateRepositoryModel repository =
                new HibernateRepositoryModel("com.example.Repo", PersistableAssignedIdEntity.class, List.of());
        HibernateRuleResultDto result = new AssignedIdPersistableRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), PersistableAssignedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void assignedIdPersistableRulePassesForGeneratedIdentifiers() {
        HibernateRepositoryModel repository =
                new HibernateRepositoryModel("com.example.Repo", IdentityEntity.class, List.of());
        HibernateRuleResultDto result = new AssignedIdPersistableRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void assignedIdPersistableRuleSkipsEntitiesWithoutRepositoryMetadata() {
        HibernateRuleResultDto result =
                new AssignedIdPersistableRule().evaluate(context(new TestEnvironment(), AssignedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    @Test
    void isSpringDataPersistableAvailableIsTrueWhenSpringDataCommonsIsOnTheClasspath() {
        assertThat(HibernateRuleModelSupport.isSpringDataPersistableAvailable()).isTrue();
    }

    // --- HIB-ID-007 -------------------------------------------------------------

    @Test
    void compositeIdentifierContractRulePassesForWellFormedEmbeddedId() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), WellFormedEmbeddedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void compositeIdentifierContractRuleFlagsEmbeddedIdViolatingTheFullContract() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), BrokenEmbeddedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .doesNotContain("not Serializable")
                        .contains("no public/protected no-arg ctor")
                        .contains("no equals() override")
                        .contains("no hashCode() override"));
    }

    @Test
    void compositeIdentifierContractRulePassesForWellFormedIdClass() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), WellFormedIdClassEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void compositeIdentifierContractRuleAcceptsProtectedNoArgConstructor() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), ProtectedConstructorEmbeddedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void compositeIdentifierContractRuleAcceptsRecordPrimaryKeys() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), RecordEmbeddedIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void compositeIdentifierContractRuleAcceptsPersistence32KeyWithoutSerializable() {
        HibernateRuleResultDto result = new CompositeIdentifierContractRule()
                .evaluate(context(new TestEnvironment(), BrokenIdClassEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(result.sampleViolations()).isEmpty();
    }

    // --- HIB-CONFIG-018 ----------------------------------------------------------

    @Test
    void bindParameterLoggingInProductionRuleFlagsTraceBinderLoggingInProduction() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("logging.level.org.hibernate.orm.jdbc.bind", "TRACE");
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new BindParameterLoggingInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
    }

    @Test
    void bindParameterLoggingInProductionRuleFlagsLegacyBasicBinderTraceLoggingInProduction() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("logging.level.org.hibernate.type.descriptor.sql.BasicBinder", "trace");
        environment.setActiveProfiles("production");

        HibernateRuleResultDto result = new BindParameterLoggingInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
    }

    @Test
    void bindParameterLoggingInProductionRulePassesWhenNotInProduction() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("logging.level.org.hibernate.orm.jdbc.bind", "TRACE");

        HibernateRuleResultDto result = new BindParameterLoggingInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void jdbcValueLoggingCannotConcludeFromMissingBindDeclarationsAlone() {
        TestEnvironment environment = new TestEnvironment();
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new BindParameterLoggingInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    @Test
    void jdbcValueLoggingCannotConcludeFromDebugBindDeclarationAlone() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("logging.level.org.hibernate.orm.jdbc.bind", "DEBUG");
        environment.setActiveProfiles("prod");

        HibernateRuleResultDto result = new BindParameterLoggingInProductionRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    // --- Hypersistence-inspired configuration and fetching checks ----------------

    @Test
    void jdbcBatchSizeRuleFlagsBatchSizeOne() {
        TestEnvironment environment = new TestEnvironment().withProperty("hibernate.jdbc.batch_size", "1");

        HibernateRuleResultDto result = new JdbcBatchSizeRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .containsExactly("hibernate.jdbc.batch_size is not configured with a value greater than 1.");
    }

    @Test
    void orderedBatchingRuleSkipsBatchSizeOne() {
        TestEnvironment environment = new TestEnvironment().withProperty("hibernate.jdbc.batch_size", "1");

        HibernateRuleResultDto result = new OrderedBatchingRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    @Test
    void subselectCollectionFetchRuleFlagsSubselectMapping() {
        HibernateRuleResultDto result = new SubselectCollectionFetchRule()
                .evaluate(context(new TestEnvironment(), SubselectCollectionEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("children", "cardinalities stay bounded"));
    }

    @Test
    void sqlCommentsRuleFlagsEnabledComments() {
        TestEnvironment environment = new TestEnvironment().withProperty("hibernate.use_sql_comments", "true");

        HibernateRuleResultDto result = new SqlCommentsRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
    }

    @Test
    void oracleJdbcFetchSizeRuleFlagsMissingAndSmallValues() {
        for (String fetchSize : List.of("", "10")) {
            TestEnvironment environment = new TestEnvironment()
                    .withProperty("spring.datasource.url", "jdbc:oracle:thin:@localhost:1521/FREEPDB1");
            if (!fetchSize.isEmpty()) {
                environment.withProperty("hibernate.jdbc.fetch_size", fetchSize);
            }

            HibernateRuleResultDto result = new OracleJdbcFetchSizeRule().evaluate(context(environment));

            assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        }
    }

    @Test
    void oracleJdbcFetchSizeRulePassesForMeasuredLargerValue() {
        TestEnvironment environment = new TestEnvironment()
                .withProperty("quarkus.datasource.db-kind", "oracle")
                .withProperty("hibernate.jdbc.fetch_size", "50");

        HibernateRuleResultDto result = new OracleJdbcFetchSizeRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void oracleJdbcFetchSizeRuleSkipsOtherDatabases() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://localhost/app");

        HibernateRuleResultDto result = new OracleJdbcFetchSizeRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    @Test
    void oracleJdbcFetchSizeRuleDoesNotMatchOracleInAnUnrelatedJdbcUrlSegment() {
        TestEnvironment environment =
                new TestEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://oracle-migration/app");

        HibernateRuleResultDto result = new OracleJdbcFetchSizeRule().evaluate(context(environment));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    // --- HIB-ENTITY-009 ----------------------------------------------------------

    @Test
    void naturalIdCandidateRuleFlagsUniqueColumnWithoutNaturalId() {
        HibernateRuleResultDto result = new NaturalIdCandidateRule()
                .evaluate(context(new TestEnvironment(), UniqueColumnWithoutNaturalIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("email").contains("unique column"));
    }

    @Test
    void naturalIdCandidateRulePassesWhenNaturalIdIsDeclared() {
        HibernateRuleResultDto result =
                new NaturalIdCandidateRule().evaluate(context(new TestEnvironment(), NaturalIdEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void naturalIdCandidateRuleFlagsTableLevelUniqueConstraintWithoutNaturalId() {
        HibernateRuleResultDto result = new NaturalIdCandidateRule()
                .evaluate(context(new TestEnvironment(), TableUniqueConstraintEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("isbn"));
    }

    @Test
    void naturalIdCandidateRulePassesWhenNoUniqueColumnDeclared() {
        HibernateRuleResultDto result =
                new NaturalIdCandidateRule().evaluate(context(new TestEnvironment(), SequenceEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- Fixtures -----------------------------------------------------------

    /** Copies {@code template} onto a different declaring class name, without needing a real class of that name. */
    private static HibernateAttributeModel withEntityName(HibernateAttributeModel template, String entityName) {
        return new HibernateAttributeModel(
                entityName,
                template.name(),
                template.rawType(),
                template.genericType(),
                template.persistentAttributeType(),
                template.publicMember(),
                template.fieldMember(),
                template.annotations());
    }

    @Entity
    static class EagerFetchMappings {
        @Id
        Long id;

        @ManyToOne
        IdentityEntity defaultManyToOne;

        @ManyToOne(fetch = FetchType.EAGER)
        IdentityEntity explicitManyToOne;

        @OneToOne
        IdentityEntity defaultOneToOne;

        @OneToOne(fetch = FetchType.EAGER)
        IdentityEntity explicitOneToOne;

        @OneToMany(fetch = FetchType.EAGER)
        Set<IdentityEntity> children;

        @ManyToMany(fetch = FetchType.EAGER)
        Set<IdentityEntity> peers;

        @ElementCollection(fetch = FetchType.EAGER)
        Map<String, String> values;
    }

    @Entity
    static class LazyFetchMappings {
        @Id
        Long id;

        @ManyToOne(fetch = FetchType.LAZY)
        IdentityEntity manyToOne;

        @OneToOne(fetch = FetchType.LAZY)
        IdentityEntity oneToOne;

        @OneToMany
        Set<IdentityEntity> defaultChildren;

        @OneToMany(fetch = FetchType.LAZY)
        Set<IdentityEntity> children;

        @ManyToMany
        Set<IdentityEntity> defaultPeers;

        @ManyToMany(fetch = FetchType.LAZY)
        Set<IdentityEntity> peers;

        @ElementCollection
        Map<String, String> defaultValues;

        @ElementCollection(fetch = FetchType.LAZY)
        Map<String, String> values;

        @Basic(fetch = FetchType.EAGER)
        String text;

        List<String> nonassociationList;
    }

    @Entity
    static class IdentityEntity {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;
    }

    @Entity
    static class SequenceEntity {
        @Id
        @SequenceGenerator(name = "seq", allocationSize = 50)
        @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "seq")
        Long id;
    }

    @Entity
    static class JoinColumnOneToManyEntity {
        @Id
        Long id;

        @OneToMany
        @JoinColumn(name = "owner_id")
        List<Child> children;
    }

    @Entity
    static class ReadOnlyJoinColumnOneToManyEntity {
        @Id
        Long id;

        @OneToMany
        @JoinColumn(name = "owner_id", insertable = false, updatable = false)
        List<Child> children;
    }

    @Entity
    static class MappedByOneToManyEntity {
        @Id
        Long id;

        @OneToMany(mappedBy = "owner")
        List<Child> children;
    }

    @Entity
    static class MultiCollectionRoot {
        @Id
        Long id;

        @OneToMany(mappedBy = "root")
        List<Child> firstBag;

        @OneToMany(mappedBy = "root")
        List<Child> secondBag;

        @ManyToMany
        Set<Child> tagSet;
    }

    @Entity
    static class DependentOneToOneEntity {
        @Id
        Long id;

        @OneToOne(optional = false, cascade = CascadeType.ALL)
        Child child;
    }

    @Entity
    static class PlainOneToOneEntity {
        @Id
        Long id;

        @OneToOne
        Child child;
    }

    @Entity
    static class InverseOneToOneEntity {
        @Id
        Long id;

        @OneToOne(mappedBy = "owner", fetch = FetchType.LAZY)
        Child child;
    }

    @Entity
    static class OrderedManyToManyEntity {
        @Id
        Long id;

        @ManyToMany
        @OrderColumn(name = "child_order")
        List<Child> children;
    }

    @Entity
    static final class FinalEntity {
        @Id
        Long id;
    }

    @Entity
    static class EagerLobEntity {
        @Id
        Long id;

        @Lob
        String payload;
    }

    @Entity
    static class LazyLobEntity {
        @Id
        Long id;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        String payload;
    }

    enum TestStatus {
        ACTIVE,
        DISABLED
    }

    @Entity
    static class ExplicitOrdinalEntity {
        @Id
        Long id;

        @Enumerated(EnumType.ORDINAL)
        TestStatus status;
    }

    @Entity
    @Immutable
    @Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
    static class ImmutableReadWriteCacheEntity {
        @Id
        Long id;
    }

    @Entity
    @Immutable
    @Cache(usage = CacheConcurrencyStrategy.READ_ONLY)
    static class ImmutableReadOnlyCacheEntity {
        @Id
        Long id;
    }

    @Entity
    static class OrderColumnElementCollectionEntity {
        @Id
        Long id;

        @ElementCollection
        @OrderColumn(name = "tag_order")
        List<String> tags;
    }

    @Entity
    static class UnorderedElementCollectionEntity {
        @Id
        Long id;

        @ElementCollection
        List<String> tags;
    }

    @Entity
    static class OrderByOnlyElementCollectionEntity {
        @Id
        Long id;

        @ElementCollection
        @OrderBy("name")
        List<String> tags;
    }

    @Entity
    static class AutoGeneratedValueEntity {
        @Id
        @GeneratedValue
        Long id;
    }

    @Entity
    static class UuidIdentifierEntity {
        @Id
        @GeneratedValue
        UUID id;
    }

    @Entity
    static class PrimitiveIdEntity {
        @Id
        long id;
    }

    @Entity
    static class PrimitiveVersionEntity {
        @Id
        Long id;

        @Version
        int version;
    }

    @Entity(name = "Versioned")
    static class VersionedNamedEntity {
        @Id
        Long id;

        @Version
        int version;
    }

    @Entity
    static class AssignedIdEntity {
        @Id
        Long id;
    }

    @Entity
    static class PersistableAssignedIdEntity implements Persistable<Long> {
        @Id
        Long id;

        @Override
        public Long getId() {
            return id;
        }

        @Override
        public boolean isNew() {
            return id == null;
        }
    }

    /**
     * Plain (non-Panache) entity with a real public field, used to prove PublicPersistentFieldRule still flags a
     * public field in the default, Panache-absent case.
     */
    @Entity
    static class PublicFieldEntity {
        @Id
        Long id;

        public String name;
    }

    /**
     * Entity with one genuinely persistent public field and one {@code @Transient} public field, used to prove
     * PublicPersistentFieldRule only flags the persistent one - a {@code @Transient} field is never written to the
     * database, so it carries none of the lazy-loading/dirty-tracking risk the rule targets.
     */
    @Entity
    static class PublicTransientAndPersistentFieldEntity {
        @Id
        Long id;

        public String persistentName;

        @Transient
        public boolean cachedFlag;
    }

    /**
     * Entity using property (getter) access - "name" is backed by a public getter Method, not a field. This is
     * fully supported, instrumented JPA/Hibernate behavior and must not be treated as an exposed public field.
     */
    @Entity
    static class PropertyAccessEntity {
        private Long id;
        private String name;

        @Id
        public Long getId() {
            return id;
        }

        public String getName() {
            return name;
        }
    }

    static class Child {}

    /** Well-formed composite identifier class: implements Serializable, public no-arg ctor, equals + hashCode. */
    static class WellFormedEmbeddedIdKey implements Serializable {
        private Long orderId;
        private Long lineNumber;

        public WellFormedEmbeddedIdKey() {}

        WellFormedEmbeddedIdKey(Long orderId, Long lineNumber) {
            this.orderId = orderId;
            this.lineNumber = lineNumber;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof WellFormedEmbeddedIdKey key
                    && java.util.Objects.equals(orderId, key.orderId)
                    && java.util.Objects.equals(lineNumber, key.lineNumber);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(orderId, lineNumber);
        }
    }

    @Entity
    static class WellFormedEmbeddedIdEntity {
        @EmbeddedId
        WellFormedEmbeddedIdKey id;
    }

    /** A protected no-arg constructor is valid for a non-record composite primary-key class. */
    static class ProtectedConstructorEmbeddedIdKey implements Serializable {
        private Long value;

        protected ProtectedConstructorEmbeddedIdKey() {}

        @Override
        public boolean equals(Object other) {
            return other instanceof ProtectedConstructorEmbeddedIdKey key && java.util.Objects.equals(value, key.value);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(value);
        }
    }

    @Entity
    static class ProtectedConstructorEmbeddedIdEntity {
        @EmbeddedId
        ProtectedConstructorEmbeddedIdKey id;
    }

    record RecordEmbeddedIdKey(Long orderId, Long lineNumber) {}

    @Entity
    static class RecordEmbeddedIdEntity {
        @EmbeddedId
        RecordEmbeddedIdKey id;
    }

    /** Composite identifier class violating every part of the JPA contract HIB-ID-007 checks. */
    static class BrokenEmbeddedIdKey {
        private final Long orderId;

        BrokenEmbeddedIdKey(Long orderId) {
            this.orderId = orderId;
        }
    }

    @Entity
    static class BrokenEmbeddedIdEntity {
        @EmbeddedId
        BrokenEmbeddedIdKey id;
    }

    /** Well-formed @IdClass identifier class. */
    static class WellFormedIdClassKey implements Serializable {
        private Long orderId;
        private Long lineNumber;

        public WellFormedIdClassKey() {}

        @Override
        public boolean equals(Object other) {
            return other instanceof WellFormedIdClassKey;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    @Entity
    @IdClass(WellFormedIdClassKey.class)
    static class WellFormedIdClassEntity {
        @Id
        Long orderId;

        @Id
        Long lineNumber;
    }

    /** @IdClass identifier class missing only Serializable - has a public no-arg ctor and overrides equals/hashCode. */
    static class BrokenIdClassKey {

        public BrokenIdClassKey() {}

        @Override
        public boolean equals(Object other) {
            return other instanceof BrokenIdClassKey;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    @Entity
    @IdClass(BrokenIdClassKey.class)
    static class BrokenIdClassEntity {
        @Id
        Long orderId;

        @Id
        Long lineNumber;
    }

    @Entity
    static class UniqueColumnWithoutNaturalIdEntity {
        @Id
        Long id;

        @Column(unique = true)
        String email;
    }

    @Entity
    static class NaturalIdEntity {
        @Id
        Long id;

        @NaturalId
        @Column(unique = true)
        String email;
    }

    @Entity
    @Table(uniqueConstraints = @UniqueConstraint(columnNames = "isbn"))
    static class TableUniqueConstraintEntity {
        @Id
        Long id;

        String isbn;
    }

    @Entity
    static class SubselectCollectionEntity {
        @Id
        Long id;

        @OneToMany
        @Fetch(FetchMode.SUBSELECT)
        List<SequenceEntity> children;
    }

    @jakarta.persistence.MappedSuperclass
    abstract static class SuperclassVersionBase {
        @Version
        Long version;
    }

    @Entity
    static class InheritedVersionEntity extends SuperclassVersionBase {
        @Id
        Long id;

        String name;
    }

    @Entity
    static class PropertyVersionEntity {
        private Long id;
        private Long version;

        @Id
        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        @Version
        public Long getVersion() {
            return version;
        }

        public void setVersion(Long version) {
            this.version = version;
        }
    }

    @Entity
    static class TimestampVersionEntity {
        @Id
        Long id;

        @Version
        Timestamp lastModified;
    }

    @jakarta.persistence.MappedSuperclass
    abstract static class InstantVersionBase {
        @Version
        Instant lastModified;
    }

    @Entity
    static class InheritedInstantVersionEntity extends InstantVersionBase {
        @Id
        Long id;
    }

    @Entity
    static class PropertyDateTimeVersionEntity {
        private Long id;
        private LocalDateTime lastModified;

        @Id
        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        @Version
        public LocalDateTime getLastModified() {
            return lastModified;
        }

        public void setLastModified(LocalDateTime lastModified) {
            this.lastModified = lastModified;
        }
    }

    private static HibernateRepositoryMethodModel derivedDeleteMethod(
            String name, Class<?> domainType, List<Class<?>> parameters, boolean verified) {
        return new HibernateRepositoryMethodModel(
                "com.example.NaturalIdOrderRepository",
                name,
                domainType,
                long.class,
                null,
                false,
                null,
                false,
                false,
                false,
                false,
                parameters,
                new HibernateQueryEvidence(
                        true, false, verified, false, false, Long.class, false, null, null, List.of()));
    }

    @Entity
    static class Version7UuidEntity {
        @Id
        @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.VERSION_7)
        UUID id;
    }

    @Entity
    static class Version6UuidEntity {
        @Id
        @GeneratedValue
        @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.VERSION_6)
        UUID id;
    }

    @Entity
    static class DefaultStyleUuidEntity {
        @Id
        @org.hibernate.annotations.UuidGenerator
        UUID id;
    }

    @Entity
    static class RandomStyleUuidEntity {
        @Id
        @GeneratedValue
        @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.RANDOM)
        UUID id;
    }

    @Entity
    static class TimeStyleUuidEntity {
        @Id
        @GeneratedValue
        @org.hibernate.annotations.UuidGenerator(style = org.hibernate.annotations.UuidGenerator.Style.TIME)
        UUID id;
    }

    enum Status {
        ACTIVE,
        INACTIVE
    }

    @Entity
    static class JdbcTypeCodeEnumEntity {
        @Id
        Long id;

        @org.hibernate.annotations.JdbcTypeCode(6001)
        Status namedEnumStatus;

        @org.hibernate.annotations.JdbcTypeCode(6000)
        Status mysqlEnumStatus;

        @org.hibernate.annotations.JdbcTypeCode(java.sql.Types.VARCHAR)
        @Enumerated(EnumType.ORDINAL)
        Status varcharEnumStatus;
    }

    @Entity
    @jakarta.persistence.Convert(attributeName = "status", converter = jakarta.persistence.AttributeConverter.class)
    static class ClassConvertedEnumEntity {
        @Id
        Long id;

        Status status;
    }

    @Entity
    @jakarta.persistence.Converts(
            @jakarta.persistence.Convert(
                    attributeName = "status",
                    converter = jakarta.persistence.AttributeConverter.class))
    static class RepeatableClassConvertedEnumEntity {
        @Id
        Long id;

        @Enumerated(EnumType.ORDINAL)
        Status status;
    }

    @Entity
    @jakarta.persistence.Convert(attributeName = "other", converter = jakarta.persistence.AttributeConverter.class)
    static class UnrelatedClassConvertedEnumEntity {
        @Id
        Long id;

        Status status;
    }

    @Entity
    static class OrdinalJdbcTypeCodeEnumEntity {
        @Id
        Long id;

        @org.hibernate.annotations.JdbcTypeCode(6002)
        Status status;
    }

    @Entity
    static class CustomAlgorithmUuidEntity {
        @Id
        @org.hibernate.annotations.UuidGenerator(algorithm = String.class)
        UUID id;
    }

    @jakarta.persistence.Embeddable
    static class InnerConvertedEmbeddable {
        Status status;
    }

    @jakarta.persistence.Embeddable
    static class OuterConvertedEmbeddable {
        @jakarta.persistence.Embedded
        InnerConvertedEmbeddable inner;
    }

    @Entity
    static class NestedEmbeddedConvertedEnumEntity {
        @Id
        Long id;

        @jakarta.persistence.Embedded
        @jakarta.persistence.Convert(
                attributeName = "inner.status",
                converter = jakarta.persistence.AttributeConverter.class)
        OuterConvertedEmbeddable outer;
    }

    @jakarta.persistence.Embeddable
    @jakarta.persistence.Convert(attributeName = "status", converter = jakarta.persistence.AttributeConverter.class)
    static class DefaultConvertedEmbeddable {
        Status status;
    }

    @Entity
    static class DisabledEmbeddedConvertedEnumEntity {
        @Id
        Long id;

        @jakarta.persistence.Embedded
        @jakarta.persistence.Convert(attributeName = "status", disableConversion = true)
        DefaultConvertedEmbeddable embedded;
    }

    @Entity
    static class CompositeNaturalIdEntity {
        @Id
        Long orderId;

        String id;

        @NaturalId
        String tenant;

        @NaturalId
        String code;

        String status;
    }

    // --- HIB-MAP-025 --------------------------------------------------------

    @Test
    void mismatchedAccessPlacementFlagsGetterAnnotationsOnFieldAccessAndFieldAnnotationsOnPropertyAccess() {
        HibernateRuleResultDto result = new MismatchedAccessPlacementRule()
                .evaluate(context(
                        new TestEnvironment(),
                        FieldAccessWithGetterColumnEntity.class,
                        PropertyAccessWithFieldColumnEntity.class,
                        FieldAccessWithEmbeddedGetterColumnEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.violationCount()).isEqualTo(4);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("FieldAccessWithGetterColumnEntity#getName() places @Column on a getter"))
                .anySatisfy(sample -> assertThat(sample)
                        .contains("FieldAccessWithGetterColumnEntity#getAuditLabel() places @Formula on a getter"))
                .anySatisfy(sample -> assertThat(sample)
                        .contains("PropertyAccessWithFieldColumnEntity#status places @Enumerated on a field"))
                .anySatisfy(sample -> assertThat(sample)
                        .contains("FieldAccessWithEmbeddedGetterColumnEntity#address.getCity() places @Column"));
    }

    @Test
    void mismatchedAccessPlacementIgnoresLifecycleCallbacksAndRespectsExplicitAccess() {
        HibernateRuleResultDto result = new MismatchedAccessPlacementRule()
                .evaluate(context(
                        new TestEnvironment(),
                        FieldAccessWithLifecycleAndExplicitPropertyAccessEntity.class,
                        PropertyAccessWithExplicitFieldAccessEntity.class,
                        FieldAccessSubclassOfExplicitFieldBaseWithOwnPropertyMappings.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    @Test
    void mismatchedAccessPlacementFlagsBackingFieldTransientMismatchAndDeduplicatesEmbeddedGetter() {
        HibernateRuleResultDto result = new MismatchedAccessPlacementRule()
                .evaluate(context(new TestEnvironment(), FieldAccessWithBackingFieldTransientOnGetterEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("FieldAccessWithBackingFieldTransientOnGetterEntity#getSecret() places @Transient");
    }

    // --- HIB-MAP-027 --------------------------------------------------------

    @Test
    void deprecatedGenericGeneratorRuleFlagsClassAndAttributeDeclarations() {
        HibernateRuleResultDto result = new DeprecatedGenericGeneratorRule()
                .evaluate(context(
                        new TestEnvironment(),
                        FieldGenericGeneratorEntity.class,
                        ClassGenericGeneratorsEntity.class,
                        SequenceEntity.class,
                        Version7UuidEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.LOW);
        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("FieldGenericGeneratorEntity#id"))
                .anySatisfy(sample -> assertThat(sample).contains("ClassGenericGeneratorsEntity declares deprecated"));
    }

    @Test
    void generatorDeprecationIsInapplicableBefore65AndOnHibernate8RatherThanAConclusivePass() {
        for (String version : List.of("6.4.10.Final", "8.0.0.CR1", "8.0.0.CR2")) {
            HibernateContext context = new HibernateContext(
                    List.of(HibernateEntityModel.fromClass(FieldGenericGeneratorEntity.class)),
                    List.of(),
                    key -> null,
                    List.of(),
                    version);

            var result = new DeprecatedGenericGeneratorRule().evaluate(context);

            assertThat(result.status()).as(version).isEqualTo(HibernateRuleSupport.SKIPPED);
            assertThat(result.violationCount()).isZero();
            assertThat(context.evidence().applicable()).isFalse();
            assertThat(context.evidence().usable()).isFalse();
            assertThat(context.evidence().requiredUnknown()).isFalse();
        }
    }

    @Test
    void generatorDeprecationWithUnknownVersionRemainsMissingEvidence() {
        for (String version : List.of("unknown", "6")) {
            HibernateContext context = new HibernateContext(
                    List.of(HibernateEntityModel.fromClass(FieldGenericGeneratorEntity.class)),
                    List.of(),
                    key -> null,
                    List.of(),
                    version);

            var result = new DeprecatedGenericGeneratorRule().evaluate(context);

            assertThat(result.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
            assertThat(result.violationCount()).isZero();
            assertThat(context.evidence().applicable()).isFalse();
            assertThat(context.evidence().usable()).isFalse();
            assertThat(context.evidence().gaps()).containsOnlyKeys(HibernateEvidenceGap.HIBERNATE_VERSION);
        }
    }

    @Test
    void generatorDeprecationStillAppliesAtThe65Boundary() {
        HibernateContext context = new HibernateContext(
                List.of(HibernateEntityModel.fromClass(FieldGenericGeneratorEntity.class)),
                List.of(),
                key -> null,
                List.of(),
                "6.5.0.Final");

        var result = new DeprecatedGenericGeneratorRule().evaluate(context);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(context.evidence().applicable()).isTrue();
        assertThat(context.evidence().usable()).isTrue();
    }

    // --- HIB-ENTITY-011 -----------------------------------------------------

    @Test
    void kotlinDataClassEntityRuleFlagsOnlyDataClasses() {
        HibernateRuleResultDto result = new KotlinDataClassEntityRule()
                .evaluate(context(
                        new TestEnvironment(),
                        io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinConstructorAssociationEntity
                                .class,
                        io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinBodyAssociationEntity.class,
                        io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinValueClassPropertyDataEntity
                                .class,
                        KotlinLateinitEntity.class,
                        io.github.jdubois.bootui.engine.hibernate.kotlinfixtures.KotlinNullableVersionEntity.class,
                        SequenceEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.violationCount()).isEqualTo(3);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("KotlinConstructorAssociationEntity"))
                .anySatisfy(sample -> assertThat(sample).contains("KotlinBodyAssociationEntity"))
                .anySatisfy(sample -> assertThat(sample).contains("KotlinValueClassPropertyDataEntity"));
    }

    // --- HIB-ENTITY-012 -----------------------------------------------------

    @Test
    void panacheEntityIdShadowingRuleFlagsShadowedIdAndCustomIdButPassesCleanSubclass() throws NoSuchFieldException {
        HibernateAttributeModel template =
                HibernateAttributeModel.from(AutoGeneratedValueEntity.class.getDeclaredField("id"));
        HibernateAttributeModel panacheFrameworkId =
                withEntityName(template, "io.quarkus.hibernate.orm.panache.PanacheEntity");
        HibernateAttributeModel shadowedId = withEntityName(template, "com.example.ShadowedPanacheProduct");
        HibernateAttributeModel customUuid = new HibernateAttributeModel(
                "com.example.CustomIdPanacheProduct",
                "customId",
                UUID.class,
                UUID.class,
                null,
                true,
                true,
                template.annotations());

        HibernateEntityModel cleanPanache =
                new HibernateEntityModel("com.example.CleanPanacheProduct", null, List.of(panacheFrameworkId));
        HibernateEntityModel shadowedPanache = new HibernateEntityModel(
                "com.example.ShadowedPanacheProduct", null, List.of(panacheFrameworkId, shadowedId));
        HibernateEntityModel customIdPanache = new HibernateEntityModel(
                "com.example.CustomIdPanacheProduct", null, List.of(panacheFrameworkId, customUuid));

        HibernateContext context = new HibernateContext(
                List.of(cleanPanache, shadowedPanache, customIdPanache),
                List.of(),
                new TestEnvironment().lookup(),
                List.of(),
                "7.4.5.Final");

        HibernateRuleResultDto result = new PanacheEntityIdShadowingRule().evaluate(context);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.HIGH);
        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("ShadowedPanacheProduct", "PanacheEntityBase"))
                .anySatisfy(sample -> assertThat(sample).contains("CustomIdPanacheProduct", "customId"));
    }

    // --- HIB-FETCH-009 ------------------------------------------------------

    @Test
    void multipleLazyLobSameGroupRuleFlagsSharedGroupOnEnhancedEntityAndPassesDistinctGroups() {
        TestEnvironment enhanced =
                new TestEnvironment().withProperty(HibernateScanner.BYTECODE_ENHANCEMENT_VERIFIED_PROPERTY, "true");

        HibernateRuleResultDto violation = new MultipleLazyLobSameGroupRule()
                .evaluate(context(
                        enhanced,
                        SharedDefaultLazyLobGroupEntity.class,
                        DistinctLazyLobGroupsEntity.class,
                        LazyBlobLocatorsEntity.class,
                        LazyLobEntity.class));

        assertThat(violation.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(violation.severity()).isEqualTo(HibernateRuleSupport.LOW);
        assertThat(violation.violationCount()).isEqualTo(1);
        assertThat(violation.sampleViolations())
                .singleElement()
                .asString()
                .contains("SharedDefaultLazyLobGroupEntity", "summary, body", "@LazyGroup \"DEFAULT\"");

        HibernateRuleResultDto unenhanced = new MultipleLazyLobSameGroupRule()
                .evaluate(context(new TestEnvironment(), SharedDefaultLazyLobGroupEntity.class));
        assertThat(unenhanced.status()).isEqualTo(HibernateRuleSupport.PASS);
    }

    // --- HIB-QUERY-009 ------------------------------------------------------

    @Test
    void openProjectionValueRuleFlagsSpelValueProjectionAndPassesClosedAndScalarQueryProjections() {
        HibernateRepositoryModel repository = new HibernateRepositoryModel(
                "com.example.OrderProjectionRepository",
                SequenceEntity.class,
                List.of(
                        new HibernateRepositoryMethodModel(
                                "com.example.OrderProjectionRepository",
                                "findOpenById",
                                SequenceEntity.class,
                                RedeclaredChildOpenOrderProjection.class,
                                null,
                                false,
                                null,
                                false,
                                false,
                                false,
                                false,
                                List.of(Long.class)),
                        new HibernateRepositoryMethodModel(
                                "com.example.OrderProjectionRepository",
                                "findScalarOpenById",
                                SequenceEntity.class,
                                OpenOrderProjection.class,
                                "select s.id as id from SequenceEntity s where s.id = :id",
                                false,
                                null,
                                false,
                                false,
                                false,
                                false,
                                List.of(Long.class)),
                        new HibernateRepositoryMethodModel(
                                "com.example.OrderProjectionRepository",
                                "findClosedById",
                                SequenceEntity.class,
                                ClosedOrderProjection.class,
                                null,
                                false,
                                null,
                                false,
                                false,
                                false,
                                false,
                                List.of(Long.class))));

        HibernateRuleResultDto result = new OpenProjectionValueRule()
                .evaluate(context(new TestEnvironment(), List.of(repository), SequenceEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("findOpenById", "RedeclaredChildOpenOrderProjection", "@Value on getDisplayLabel()");
    }

    // --- HIB-CACHE-004 ------------------------------------------------------

    @Test
    void naturalIdCacheRuleFlagsUncachedEntityAndPassesWhenEntityCachedOrUnitCacheDisabled() {
        HibernateRuleResultDto result = new NaturalIdCacheWithoutEntityCacheRule()
                .evaluate(context(
                        new TestEnvironment(),
                        UncachedNaturalIdCacheEntity.class,
                        ExplicitlyUncachedNaturalIdCacheEntity.class,
                        JpaCachedNaturalIdCacheEntity.class,
                        HibernateCachedNaturalIdCacheEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.MEDIUM);
        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample).contains("UncachedNaturalIdCacheEntity"))
                .anySatisfy(sample -> assertThat(sample).contains("ExplicitlyUncachedNaturalIdCacheEntity"));

        TestEnvironment cacheDisabled =
                new TestEnvironment().withProperty("hibernate.cache.use_second_level_cache", "false");
        HibernateRuleResultDto skipped = new NaturalIdCacheWithoutEntityCacheRule()
                .evaluate(context(cacheDisabled, UncachedNaturalIdCacheEntity.class));
        assertThat(skipped.status()).isEqualTo(HibernateRuleSupport.SKIPPED);
    }

    // --- HIB-ID-001 / HIB-ID-006 / HIB-CONFIG-004 sequence support gating ---

    @Test
    void identityRulesSkipOnMysqlWithoutSequencesButStillFlagMariaDbAndPostgres() {
        TestEnvironment mysqlEnv = new TestEnvironment()
                .withProperty("spring.datasource.url", "jdbc:mysql://localhost:3306/app")
                .withProperty("hibernate.jdbc.batch_size", "25");
        assertThat(new IdentityDisablesBatchingRule()
                        .evaluate(context(mysqlEnv, IdentityEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.SKIPPED);
        assertThat(new IdentityIdentifierRule()
                        .evaluate(context(
                                new TestEnvironment()
                                        .withProperty("hibernate.dialect", "org.hibernate.dialect.MySQLDialect"),
                                IdentityEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.SKIPPED);

        TestEnvironment mariaDbEnv = new TestEnvironment()
                .withProperty("spring.datasource.url", "jdbc:mariadb://localhost:3306/app")
                .withProperty("hibernate.jdbc.batch_size", "25");
        assertThat(new IdentityDisablesBatchingRule()
                        .evaluate(context(mariaDbEnv, IdentityEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(new IdentityIdentifierRule()
                        .evaluate(context(
                                new TestEnvironment()
                                        .withProperty("hibernate.dialect", "org.hibernate.dialect.MariaDBDialect"),
                                IdentityEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.VIOLATION);

        HibernateContext observedMysql = HibernateContext.observed(
                new HibernatePersistenceUnitObservation(
                        "orders",
                        "orders",
                        List.of(HibernateEntityModel.fromClass(IdentityEntity.class)),
                        List.of(),
                        "7.4.5.Final",
                        HibernateObservationFixtures.settings(new TestEnvironment()
                                .withProperty("bootui.test.dialect", "mysql")
                                .withProperty("hibernate.jdbc.batch_size", "25")),
                        false),
                HibernateObservationFixtures.application(new TestEnvironment()));
        assertThat(new IdentityDisablesBatchingRule().evaluate(observedMysql).status())
                .isEqualTo(HibernateRuleSupport.SKIPPED);
        assertThat(observedMysql.evidence().requiredUnknown()).isFalse();
    }

    @Test
    void jdbcBatchSizeRuleClarifiesUpdateAndDeleteBatchingWhenAllWritableEntitiesUseIdentity() {
        HibernateRuleResultDto result =
                new JdbcBatchSizeRule().evaluate(context(new TestEnvironment(), IdentityEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("GenerationType.IDENTITY", "UPDATE and DELETE");
    }

    // --- HIB-ENTITY-008 non-updatable append-only entities ------------------

    @Test
    void missingVersionRuleSkipsAppendOnlyNonUpdatableEntitiesAndJavaRecords() {
        HibernateRuleResultDto result = new MissingVersionRule()
                .evaluate(context(
                        new TestEnvironment(),
                        AppendOnlyAuditEntity.class,
                        JavaRecordEntity.class,
                        PartiallyMutableAuditEntity.class));

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("PartiallyMutableAuditEntity")
                .doesNotContain("AppendOnlyAuditEntity", "JavaRecordEntity");
    }

    // --- HIB-MAP-028 deprecated @Cascade ------------------------------------

    @Test
    void deprecatedCascadeRuleFlagsHibernateCascadeWithCanonicalIdentityAndPassesStandardJpaCascade() {
        io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector collector =
                new io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector(10);
        HibernateContext evaluated = context(new TestEnvironment(), DeprecatedCascadeEntity.class, SequenceEntity.class)
                .withViolationCollector(collector, "orders");

        HibernateRuleResultDto result = new DeprecatedCascadeRule().evaluate(evaluated);

        assertThat(result.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(result.id()).isEqualTo("HIB-MAP-028");
        assertThat(result.severity()).isEqualTo(HibernateRuleSupport.LOW);
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("DeprecatedCascadeEntity#items", "@org.hibernate.annotations.Cascade");
        assertThat(collector.retained("HIB-MAP-028"))
                .extracting(io.github.jdubois.bootui.engine.advisor.AdvisorViolation::identity)
                .containsExactly("v1:unit=orders|entity=" + DeprecatedCascadeEntity.class.getName() + "|member=items");
    }

    // --- Quarkus Data ManagedEntity / RecordEntity & HIB-QUERY-005 ----------

    @Test
    void quarkusDataManagedAndRecordEntitiesAndJavaRecordsDoNotTriggerFalsePositives() throws NoSuchFieldException {
        assertThat(JpaMetamodelReader.isFrameworkProvided(SequenceEntity.class)).isFalse();

        HibernateAttributeModel templateId =
                HibernateAttributeModel.from(AutoGeneratedValueEntity.class.getDeclaredField("id"));
        HibernateAttributeModel quarkusDataAutoLongId =
                withEntityName(templateId, "io.quarkus.data.hibernate.WithId$AutoLong");
        HibernateAttributeModel publicName = new HibernateAttributeModel(
                "com.example.CatRecord", "name", String.class, String.class, "BASIC", true, true, List.of(), "name");

        HibernateEntityModel managedCat =
                new HibernateEntityModel("com.example.Cat", null, List.of(quarkusDataAutoLongId, publicName));
        HibernateEntityModel recordCat = new HibernateEntityModel(
                "com.example.CatRecord",
                null,
                List.of(withEntityName(templateId, "io.quarkus.data.hibernate.RecordEntity"), publicName));
        HibernateEntityModel javaRecord = HibernateEntityModel.fromClass(JavaRecordEntity.class);

        HibernateContext quarkusContext = new HibernateContext(
                List.of(managedCat, recordCat, javaRecord),
                List.of(),
                new TestEnvironment().lookup(),
                List.of(),
                "7.4.5.Final");

        assertThat(new FinalEntityRule().evaluate(quarkusContext).status()).isEqualTo(HibernateRuleSupport.PASS);
        assertThat(new PanacheEntityIdShadowingRule().evaluate(quarkusContext).status())
                .isEqualTo(HibernateRuleSupport.PASS);
        assertThat(new GeneratedValueWithoutStrategyRule()
                        .evaluate(quarkusContext)
                        .status())
                .isEqualTo(HibernateRuleSupport.PASS);
        assertThat(new PublicPersistentFieldRule().evaluate(quarkusContext).status())
                .isEqualTo(HibernateRuleSupport.PASS);

        assertThat(new EagerToOneFetchJoinRule().definition().recommendation())
                .startsWith("Prefer changing the association to fetch = FetchType.LAZY (HIB-FETCH-001) unless every"
                        + " caller needs it; only add JOIN FETCH here if eager loading is intentional.");
    }

    // --- HIB-CONFIG-022 unnecessary explicit standard hibernate.dialect -----

    @Test
    void explicitStandardDialectRuleFlagsBuiltInDialectsUnlessMetadataAccessIsDisabled() {
        io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector collector =
                new io.github.jdubois.bootui.engine.advisor.AdvisorViolationCollector(10);
        HibernateContext flaggedContext = context(
                        new TestEnvironment()
                                .withProperty(
                                        "spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect"),
                        SequenceEntity.class)
                .withViolationCollector(collector, "orders");

        HibernateRuleResultDto flagged = new ExplicitStandardDialectRule().evaluate(flaggedContext);
        assertThat(flagged.status()).isEqualTo(HibernateRuleSupport.VIOLATION);
        assertThat(flagged.id()).isEqualTo("HIB-CONFIG-022");
        assertThat(flagged.severity()).isEqualTo(HibernateRuleSupport.INFO);
        assertThat(collector.retained("HIB-CONFIG-022"))
                .extracting(io.github.jdubois.bootui.engine.advisor.AdvisorViolation::identity)
                .containsExactly("v1:unit=orders|setting=hibernate.dialect");

        TestEnvironment metadataDisabled = new TestEnvironment()
                .withProperty("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .withProperty("hibernate.boot.allow_jdbc_metadata_access", "false");
        assertThat(new ExplicitStandardDialectRule()
                        .evaluate(context(metadataDisabled, SequenceEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.SKIPPED);

        TestEnvironment communityDialect = new TestEnvironment()
                .withProperty("hibernate.dialect", "org.hibernate.community.dialect.SQLiteDialect");
        assertThat(new ExplicitStandardDialectRule()
                        .evaluate(context(communityDialect, SequenceEntity.class))
                        .status())
                .isEqualTo(HibernateRuleSupport.PASS);
    }

    @jakarta.persistence.MappedSuperclass
    abstract static class FieldAccessMappedSuperclass {
        @Id
        Long id;

        private String auditLabel;

        @org.hibernate.annotations.Formula("upper(name)")
        public String getAuditLabel() {
            return auditLabel;
        }
    }

    @Entity
    static class FieldAccessWithGetterColumnEntity extends FieldAccessMappedSuperclass {
        private String name;

        @Column(nullable = false)
        public String getName() {
            return name;
        }
    }

    @Entity
    static class PropertyAccessWithFieldColumnEntity {
        private Long id;

        @Enumerated(EnumType.STRING)
        private Status status;

        @Id
        public Long getId() {
            return id;
        }

        public Status getStatus() {
            return status;
        }
    }

    @jakarta.persistence.Embeddable
    static class MismatchedAddressEmbeddable {
        private String city;

        @Column(length = 80)
        public String getCity() {
            return city;
        }
    }

    @jakarta.persistence.Embeddable
    record RecordZipEmbeddable(@Column(length = 16) String zip) {}

    @Entity
    static class FieldAccessWithEmbeddedGetterColumnEntity {
        @Id
        Long id;

        @jakarta.persistence.Embedded
        MismatchedAddressEmbeddable address;

        public MismatchedAddressEmbeddable getAddress() {
            return address;
        }
    }

    @Entity
    static class FieldAccessWithBackingFieldTransientOnGetterEntity {
        @Id
        Long id;

        private String secret;

        @Transient
        public String getSecret() {
            return secret;
        }
    }

    @jakarta.persistence.MappedSuperclass
    @jakarta.persistence.Access(jakarta.persistence.AccessType.FIELD)
    abstract static class ExplicitFieldBaseSuperclass {
        @Id
        Long id;
    }

    @Entity
    static class FieldAccessSubclassOfExplicitFieldBaseWithOwnPropertyMappings extends ExplicitFieldBaseSuperclass {
        private String extra;

        @Column(name = "extra_col")
        public String getExtra() {
            return extra;
        }
    }

    @Entity
    static class FieldAccessWithLifecycleAndExplicitPropertyAccessEntity {
        @Id
        Long id;

        @Transient
        private String rawCode;

        @jakarta.persistence.Embedded
        RecordZipEmbeddable zip;

        @jakarta.persistence.Access(jakarta.persistence.AccessType.PROPERTY)
        @Column(name = "code", nullable = false)
        public String getCode() {
            return rawCode;
        }

        @Transient
        public boolean isNew() {
            return id == null;
        }

        @jakarta.persistence.PrePersist
        public void onPrePersist() {}

        @jakarta.persistence.PostLoad
        public String afterLoadSummary() {
            return "loaded";
        }
    }

    @Entity
    @jakarta.persistence.Access(jakarta.persistence.AccessType.PROPERTY)
    static class PropertyAccessWithExplicitFieldAccessEntity {
        private Long id;

        @jakarta.persistence.Access(jakarta.persistence.AccessType.FIELD)
        @Column(nullable = false)
        private String internalCode;

        @Id
        public Long getId() {
            return id;
        }
    }

    @Entity
    static class FieldGenericGeneratorEntity {
        @Id
        @GeneratedValue(generator = "legacy-uuid")
        @org.hibernate.annotations.GenericGenerator(name = "legacy-uuid", strategy = "uuid2")
        String id;
    }

    @Entity
    @org.hibernate.annotations.GenericGenerators(
            @org.hibernate.annotations.GenericGenerator(name = "legacy-seq", strategy = "sequence"))
    static class ClassGenericGeneratorsEntity {
        @Id
        Long id;
    }

    @Entity
    static class SharedDefaultLazyLobGroupEntity {
        @Id
        Long id;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        String summary;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        byte[] body;
    }

    @Entity
    static class DistinctLazyLobGroupsEntity {
        @Id
        Long id;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        @org.hibernate.annotations.LazyGroup("summary")
        String summary;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        @org.hibernate.annotations.LazyGroup("body")
        byte[] body;
    }

    @Entity
    static class LazyBlobLocatorsEntity {
        @Id
        Long id;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        java.sql.Blob firstBlob;

        @Lob
        @Basic(fetch = FetchType.LAZY)
        java.sql.Clob secondClob;
    }

    interface OpenOrderProjection {
        Long getId();

        @org.springframework.beans.factory.annotation.Value("#{target.id + '-' + target.name}")
        String getDisplayLabel();
    }

    interface RedeclaredChildOpenOrderProjection extends OpenOrderProjection {
        @Override
        String getDisplayLabel();
    }

    interface ClosedOrderProjection {
        Long getId();

        default String getDisplayLabel() {
            return String.valueOf(getId());
        }
    }

    @Entity
    @org.hibernate.annotations.NaturalIdCache
    static class UncachedNaturalIdCacheEntity {
        @Id
        Long id;

        @NaturalId
        String code;
    }

    @Entity
    @jakarta.persistence.Cacheable(false)
    @org.hibernate.annotations.NaturalIdCache
    static class ExplicitlyUncachedNaturalIdCacheEntity {
        @Id
        Long id;

        @NaturalId
        String code;
    }

    @Entity
    @jakarta.persistence.Cacheable
    @org.hibernate.annotations.NaturalIdCache
    static class JpaCachedNaturalIdCacheEntity {
        @Id
        Long id;

        @NaturalId
        String code;
    }

    @Entity
    @Cache(usage = CacheConcurrencyStrategy.READ_WRITE)
    @org.hibernate.annotations.NaturalIdCache
    static class HibernateCachedNaturalIdCacheEntity {
        @Id
        Long id;

        @NaturalId
        String code;
    }

    @jakarta.persistence.Embeddable
    static class ImmutableAuditStamp {
        @Column(updatable = false)
        String actor;
    }

    @Entity
    static class AppendOnlyAuditEntity {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        Long id;

        @Column(updatable = false)
        String payload;

        @org.hibernate.annotations.CreationTimestamp
        Instant createdAt;

        @ManyToOne(fetch = FetchType.LAZY)
        @JoinColumn(updatable = false)
        SequenceEntity target;

        @jakarta.persistence.Embedded
        ImmutableAuditStamp stamp;
    }

    @Entity
    static class PartiallyMutableAuditEntity {
        @Id
        Long id;

        @org.hibernate.annotations.CreationTimestamp
        Instant createdAt;

        String mutableNote;
    }

    @Entity
    record JavaRecordEntity(@Id Long id, String title) {}

    @Entity
    @SuppressWarnings("removal")
    static class DeprecatedCascadeEntity {
        @Id
        Long id;

        @OneToMany(mappedBy = "id")
        @org.hibernate.annotations.Cascade(org.hibernate.annotations.CascadeType.PERSIST)
        List<SequenceEntity> items;
    }
}
