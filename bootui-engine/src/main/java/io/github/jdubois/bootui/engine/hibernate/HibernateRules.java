package io.github.jdubois.bootui.engine.hibernate;

import io.github.jdubois.bootui.core.dto.HibernateRuleResultDto;
import io.github.jdubois.bootui.engine.advisor.AdvisorFindings;
import io.github.jdubois.bootui.engine.advisor.AdvisorViolation;
import io.github.jdubois.bootui.engine.support.KotlinReflection;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

abstract class AbstractHibernateRule implements HibernateRule {

    private final HibernateRuleDefinition definition;

    AbstractHibernateRule(HibernateRuleDefinition definition) {
        this.definition = definition;
    }

    @Override
    public final HibernateRuleDefinition definition() {
        return definition;
    }

    abstract HibernateRuleResultDto evaluateRule(HibernateContext context);

    @Override
    public final HibernateRuleResultDto evaluate(HibernateContext context) {
        context.evidence().reset();
        try {
            HibernateRuleResultDto result = evaluateRule(context);
            context.evidence().complete(result);
            return context.evidence().requiredUnknown() && HibernateRuleSupport.PASS.equals(result.status())
                    ? skipped("Required observation is unavailable.")
                    : result;
        } catch (HibernateRequiredObservationException ex) {
            return skipped("Required observation is unavailable.");
        } catch (RuntimeException | LinkageError ex) {
            return HibernateRuleSupport.error(definition, "Rule evaluation failed.");
        }
    }

    HibernateRuleResultDto pass() {
        return HibernateRuleSupport.pass(definition);
    }

    HibernateRuleResultDto skipped(String reason) {
        return HibernateRuleSupport.skipped(definition, reason);
    }

    HibernateRuleResultDto settingViolation(HibernateContext context, String setting, String detail) {
        return settingViolation(context, null, setting, detail);
    }

    HibernateRuleResultDto settingViolation(
            HibernateContext context, String severityOverride, String setting, String detail) {
        AdvisorFindings findings = new AdvisorFindings();
        findings.add(detail, null, HibernateIdentities.setting(context, setting));
        return violation(context, severityOverride, findings);
    }

    HibernateRuleResultDto violation(HibernateContext context, AdvisorFindings details) {
        return violation(context, null, details);
    }

    HibernateRuleResultDto violation(HibernateContext context, String severityOverride, AdvisorFindings details) {
        return record(context, severityOverride, details.list());
    }

    private HibernateRuleResultDto record(
            HibernateContext context, String severityOverride, List<AdvisorViolation> details) {
        if (details.isEmpty()) return pass();
        String severity = HibernateRuleSupport.severity(definition, severityOverride);
        List<AdvisorViolation> graded = new java.util.AbstractList<>() {
            @Override
            public AdvisorViolation get(int index) {
                return details.get(index).withEvaluationSeverity(severity);
            }

            @Override
            public int size() {
                return details.size();
            }
        };
        List<AdvisorViolation> samples = context.retainViolations(definition.id(), graded);
        return HibernateRuleSupport.violation(definition, severity, details.size(), samples);
    }
}

final class HibernateRuleModelSupport {

    private static final Pattern FROM_ALIAS =
            Pattern.compile("\\bfrom\\s+[\\w.$]+\\s+(?:as\\s+)?([A-Za-z_]\\w*)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN_FETCH = Pattern.compile(
            "\\bjoin\\s++fetch\\s++([A-Za-z_]\\w*+(?:\\.[A-Za-z_]\\w*+)++)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern SELECT_CLAUSE =
            Pattern.compile("^\\s*select\\b(.*?)\\bfrom\\b", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DISTINCT_PREFIX = Pattern.compile("(?i)^distinct\\s+");
    private static final Pattern OBJECT_WRAPPER = Pattern.compile("(?i)^object\\(\\s*([A-Za-z_]\\w*)\\s*\\)$");

    // Panache base-class names are compared by string so bootui-engine never imports io.quarkus.* directly
    // (EngineBoundaryArchitectureTests bans it); presence is probed reflectively instead.
    private static final String PANACHE_ORM_ENTITY_BASE = "io.quarkus.hibernate.orm.panache.PanacheEntityBase";
    private static final String PANACHE_REACTIVE_ENTITY_BASE =
            "io.quarkus.hibernate.reactive.panache.PanacheEntityBase";
    private static final String PANACHE_ORM_ENTITY = "io.quarkus.hibernate.orm.panache.PanacheEntity";
    private static final String PANACHE_REACTIVE_ENTITY = "io.quarkus.hibernate.reactive.panache.PanacheEntity";
    private static final String PANACHE_KOTLIN_ORM_ENTITY = "io.quarkus.hibernate.orm.panache.kotlin.PanacheEntity";
    private static final String PANACHE_KOTLIN_REACTIVE_ENTITY =
            "io.quarkus.hibernate.reactive.panache.kotlin.PanacheEntity";
    private static final String QUARKUS_DATA_PACKAGE_PREFIX = "io.quarkus.data.hibernate.";
    private static final String QUARKUS_DATA_MANAGED_ENTITY = "io.quarkus.data.hibernate.ManagedEntity";
    private static final String QUARKUS_DATA_RECORD_ENTITY = "io.quarkus.data.hibernate.RecordEntity";
    private static final String SPRING_DATA_PERSISTABLE = "org.springframework.data.domain.Persistable";

    private HibernateRuleModelSupport() {}

    static boolean hasDeclaredEagerFetch(HibernateContext context, HibernateAttributeModel attribute) {
        return "EAGER".equals(declaredFetchType(context, attribute));
    }

    static String declaredFetchType(HibernateContext context, HibernateAttributeModel attribute) {
        Annotation mapping = attribute.isElementCollection()
                ? attribute.elementCollectionAnnotation()
                : attribute.associationAnnotation();
        String fetch = mapping == null ? null : attribute.annotationValueName(mapping, "fetch");
        for (Annotation annotation : attribute.annotations()) {
            String annotationType = annotation.annotationType().getName();
            Annotation[] options;
            if ("jakarta.persistence.Fetch".equals(annotationType)) {
                options = new Annotation[] {annotation};
            } else if ("jakarta.persistence.Fetch$Fetches".equals(annotationType)) {
                options = attribute.annotationArrayValue(annotation, "value");
                if (options == null) {
                    context.missingEvidence(HibernateEvidenceGap.FETCH_MAPPING, attribute.description());
                    return null;
                }
            } else {
                continue;
            }
            for (Annotation option : options) {
                String graph = attribute.annotationStringValue(option, "graph");
                String[] subgraphs = attribute.annotationStringArrayValue(option, "subgraph");
                if (graph == null || subgraphs == null) {
                    context.missingEvidence(HibernateEvidenceGap.FETCH_MAPPING, attribute.description());
                    return null;
                }
                if (graph.isEmpty() && subgraphs.length == 0) {
                    fetch = attribute.annotationValueName(option, "type");
                    return resolveDeclaredFetchType(context, attribute, fetch);
                }
            }
        }
        return resolveDeclaredFetchType(context, attribute, fetch);
    }

    private static String resolveDeclaredFetchType(
            HibernateContext context, HibernateAttributeModel attribute, String fetch) {
        if ("DEFAULT".equals(fetch) && (attribute.isCollectionAssociation() || attribute.isElementCollection())) {
            return "LAZY";
        }
        if ("DEFAULT".equals(fetch) && attribute.isToOneAssociation()) {
            HibernateFactorySettings.ToOneFetchType unitDefault = context.factorySettings() == null
                    ? HibernateFactorySettings.ToOneFetchType.UNKNOWN
                    : context.factorySettings().defaultToOneFetchType();
            if (unitDefault == HibernateFactorySettings.ToOneFetchType.EAGER) return "EAGER";
            if (unitDefault == HibernateFactorySettings.ToOneFetchType.LAZY) return "LAZY";
            context.evidence().markApplicable(true);
            context.missingEvidence(HibernateEvidenceGap.FETCH_DEFAULT, attribute.description());
            return null;
        }
        if (!"EAGER".equals(fetch) && !"LAZY".equals(fetch)) {
            context.missingEvidence(HibernateEvidenceGap.FETCH_MAPPING, attribute.description());
            return null;
        }
        return fetch;
    }

    /** The declared {@code targetEntity} of a {@code @OneToOne}, falling back to the attribute's Java type. */
    static Class<?> oneToOneTargetType(HibernateAttributeModel attribute, Annotation oneToOne) {
        try {
            Object declared =
                    oneToOne.annotationType().getMethod("targetEntity").invoke(oneToOne);
            if (declared instanceof Class<?> type && type != void.class) {
                return type;
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            // Fall back to the declared attribute type.
        }
        return attribute.rawType();
    }

    /**
     * Whether the owning side of an inverse {@code @OneToOne(mappedBy=...)} shares its primary key with this entity,
     * through {@code @MapsId} or {@code @PrimaryKeyJoinColumn}. Only a simple {@code mappedBy} name is resolved.
     */
    static boolean owningSideSharesPrimaryKey(HibernateAttributeModel inverse, Annotation oneToOne, String mappedBy) {
        Class<?> owner = oneToOneTargetType(inverse, oneToOne);
        if (owner == null || mappedBy.contains(".")) {
            return false;
        }
        return HibernateEntityModel.fromClass(owner).attributes().stream()
                .filter(candidate -> mappedBy.equals(candidate.propertyName()))
                .anyMatch(candidate -> candidate.hasMapsId()
                        || candidate.annotation("jakarta.persistence.PrimaryKeyJoinColumn") != null);
    }

    /**
     * The concrete entity each attribute was read from, by identity: an attribute inherited from a mapped
     * superclass is a separate object per entity, and its finding is keyed on that entity.
     */
    static Map<HibernateAttributeModel, HibernateEntityModel> attributeOwners(List<HibernateEntityModel> entities) {
        Map<HibernateAttributeModel, HibernateEntityModel> owners = new java.util.IdentityHashMap<>();
        for (HibernateEntityModel entity : entities) {
            for (HibernateAttributeModel attribute : entity.attributes()) owners.put(attribute, entity);
        }
        return owners;
    }

    /**
     * True when a Quarkus Panache extension (ORM or Reactive) is present on the classpath. Panache rewrites public
     * field access application-wide on every JPA-managed class, not only on classes that extend
     * {@code PanacheEntityBase}/{@code PanacheEntity} (see {@code PanacheHibernateCommonResourceProcessor} and
     * {@code MetamodelInfo} in the Quarkus Panache deployment sources), so once either extension is present, a
     * public persistent field is safe from bypassing Hibernate's instrumentation and no longer a real risk.
     */
    static boolean isPanacheFieldAccessRewriteActive() {
        return isClassPresent(PANACHE_ORM_ENTITY_BASE)
                || isClassPresent(PANACHE_REACTIVE_ENTITY_BASE)
                || isClassPresent(QUARKUS_DATA_MANAGED_ENTITY)
                || isClassPresent(QUARKUS_DATA_RECORD_ENTITY);
    }

    /**
     * True when the attribute is the {@code id} field declared by Panache's own {@code PanacheEntity} (ORM or
     * Reactive) or Quarkus Data's {@code WithId}/{@code ManagedEntity}/{@code RecordEntity} base classes, which the
     * application inherits as-is and cannot annotate or edit.
     */
    static boolean isFrameworkDeclaredPanacheIdentifier(HibernateAttributeModel attribute) {
        String declaringType = attribute.entityName();
        return PANACHE_ORM_ENTITY.equals(declaringType)
                || PANACHE_REACTIVE_ENTITY.equals(declaringType)
                || PANACHE_KOTLIN_ORM_ENTITY.equals(declaringType)
                || PANACHE_KOTLIN_REACTIVE_ENTITY.equals(declaringType)
                || (declaringType != null && declaringType.startsWith(QUARKUS_DATA_PACKAGE_PREFIX));
    }

    static boolean isQuarkusDataEntity(HibernateEntityModel entity) {
        if (hasSupertypeMatching(entity.javaType(), name -> name.startsWith(QUARKUS_DATA_PACKAGE_PREFIX))) {
            return true;
        }
        return entity.attributes().stream()
                .anyMatch(attribute -> attribute.entityName() != null
                        && attribute.entityName().startsWith(QUARKUS_DATA_PACKAGE_PREFIX));
    }

    static boolean isQuarkusDataRecordOrJavaRecord(HibernateEntityModel entity) {
        if (entity.javaType() != null && entity.javaType().isRecord()) {
            return true;
        }
        if (hasSupertypeMatching(
                entity.javaType(),
                name -> name.equals(QUARKUS_DATA_RECORD_ENTITY) || name.startsWith(QUARKUS_DATA_RECORD_ENTITY + "$"))) {
            return true;
        }
        return entity.attributes().stream()
                .anyMatch(attribute -> attribute.entityName() != null
                        && (attribute.entityName().equals(QUARKUS_DATA_RECORD_ENTITY)
                                || attribute.entityName().startsWith(QUARKUS_DATA_RECORD_ENTITY + "$")));
    }

    private static boolean hasSupertypeMatching(Class<?> type, java.util.function.Predicate<String> predicate) {
        if (type == null) {
            return false;
        }
        if (predicate.test(type.getName())) {
            return true;
        }
        for (Class<?> iface : type.getInterfaces()) {
            if (hasSupertypeMatching(iface, predicate)) {
                return true;
            }
        }
        return hasSupertypeMatching(type.getSuperclass(), predicate);
    }

    /**
     * Whether the persistence unit's dialect supports database sequences. In observed mode, reads the dialect's
     * {@code SequenceSupport#supportsSequences()} and treats {@code null} as missing factory evidence. In property
     * fallback mode, infers {@code false} for Oracle MySQL while preserving {@code true} for MariaDB 10.3+ and other
     * sequence-capable dialects.
     */
    static boolean supportsSequences(HibernateContext context) {
        if (context.observed()) {
            return context.required(
                    context.factorySettings().supportsSequences(), HibernateEvidenceGap.FACTORY_SETTING);
        }
        String dialect = context.firstProperty(
                "spring.jpa.database-platform",
                "spring.jpa.properties.hibernate.dialect",
                "hibernate.dialect",
                "jakarta.persistence.jdbc.dialect");
        if (dialect != null) {
            String normalized = dialect.trim().toLowerCase(Locale.ROOT);
            if (normalized.contains("mariadb")) {
                return true;
            }
            if (normalized.startsWith("org.hibernate.dialect.mysql")
                    || normalized.endsWith(".mysqldialect")
                    || normalized.equals("mysql")) {
                return false;
            }
        }
        String databaseKind = context.firstProperty("quarkus.datasource.db-kind", "spring.jpa.database");
        if (databaseKind != null) {
            if ("mariadb".equalsIgnoreCase(databaseKind)) {
                return true;
            }
            if ("mysql".equalsIgnoreCase(databaseKind)) {
                return false;
            }
        }
        String url = context.firstProperty(
                "spring.datasource.url",
                "quarkus.datasource.jdbc.url",
                "jakarta.persistence.jdbc.url",
                "hibernate.connection.url");
        if (url != null) {
            String normalized = url.trim().toLowerCase(Locale.ROOT);
            if (normalized.startsWith("jdbc:mariadb:")) {
                return true;
            }
            if (normalized.startsWith("jdbc:mysql:")) {
                return false;
            }
        }
        String driver = context.firstProperty(
                "spring.datasource.driver-class-name",
                "jakarta.persistence.jdbc.driver",
                "hibernate.connection.driver_class");
        if (driver != null) {
            String normalized = driver.trim().toLowerCase(Locale.ROOT);
            if (normalized.startsWith("org.mariadb.")) {
                return true;
            }
            if (normalized.startsWith("com.mysql.")) {
                return false;
            }
        }
        return true;
    }

    static boolean isBuiltInHibernateDialect(String dialectClassName) {
        if (dialectClassName == null || dialectClassName.isBlank()) {
            return false;
        }
        String trimmed = dialectClassName.trim();
        if (!trimmed.startsWith("org.hibernate.dialect.") || "org.hibernate.dialect.Dialect".equals(trimmed)) {
            return false;
        }
        String remainder = trimmed.substring("org.hibernate.dialect.".length());
        return !remainder.isEmpty() && remainder.indexOf('.') < 0;
    }

    static boolean isMetadataAccessDisabled(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return !bool;
        }
        String normalized = value.toString().trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "false", "disallow", "off", "no", "0" -> true;
            default -> false;
        };
    }

    /** True when Spring Data Commons' {@code Persistable} marker interface is present on the classpath. */
    static boolean isSpringDataPersistableAvailable() {
        return isClassPresent(SPRING_DATA_PERSISTABLE);
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, HibernateRuleModelSupport.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ex) {
            return false;
        }
    }

    static Map<String, HibernateEntityModel> entitiesByJavaType(List<HibernateEntityModel> entities) {
        Map<String, HibernateEntityModel> byJavaType = new LinkedHashMap<>();
        for (HibernateEntityModel entity : entities) {
            if (entity.javaType() != null) {
                byJavaType.put(entity.javaType().getName(), entity);
            }
        }
        return byJavaType;
    }

    static String rootAlias(String query) {
        query = HibernateQueryShape.lexical(query);
        if (query == null) {
            return null;
        }
        Matcher matcher = FROM_ALIAS.matcher(query);
        return matcher.find() ? matcher.group(1) : null;
    }

    static List<String> joinFetchPaths(String query) {
        List<String> paths = new ArrayList<>();
        query = HibernateQueryShape.lexical(query);
        if (query == null) {
            return paths;
        }
        Matcher matcher = JOIN_FETCH.matcher(query);
        while (matcher.find()) {
            paths.add(matcher.group(1));
        }
        return paths;
    }

    static String directAttribute(String rootAlias, String path) {
        if (rootAlias == null || path == null) {
            return null;
        }
        String prefix = rootAlias + ".";
        if (!path.startsWith(prefix)) {
            return null;
        }
        String remainder = path.substring(prefix.length());
        return remainder.indexOf('.') == -1 ? remainder : null;
    }

    /**
     * Returns one detail per Spring Data repository method that pages (Pageable parameter) a JPQL query whose
     * {@code JOIN FETCH} targets a collection association declared directly on the query root, as HIB-FETCH-003
     * findings.
     */
    static AdvisorFindings paginatedCollectionFetchFindings(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (!method.hasPageableParameter() || method.nativeQuery() || method.query() == null) {
                    continue;
                }
                if (HibernateQueryShape.verifiedFetchFreeSelect(context, method)) continue;
                HibernateEntityModel domainEntity = HibernateQueryShape.entityRoot(context, method);
                if (domainEntity == null) continue;
                Set<String> collectionNames = collectionAttributeNames(domainEntity);
                if (!collectionNames.isEmpty()) context.evidence().markApplicable(true);
                String rootAlias = rootAlias(method.query());
                if (rootAlias == null) {
                    continue;
                }
                for (String path : joinFetchPaths(method.query())) {
                    String attributeName = directAttribute(rootAlias, path);
                    if (attributeName != null && collectionNames.contains(attributeName)) {
                        if (context.hibernateVersion().major() == null) {
                            context.missingEvidence(HibernateEvidenceGap.HIBERNATE_VERSION, method);
                            continue;
                        }
                        if (context.hasHibernateCollectionFetchPaginationFix()
                                && !Boolean.TRUE.equals(method.evidence().limitInMemory())) {
                            context.missingEvidence(HibernateEvidenceGap.QUERY_HINT, method);
                            continue;
                        }
                        details.add(
                                method.description() + " pages a collection JOIN FETCH path " + path + ".",
                                HibernateLocations.of(method),
                                HibernateIdentities.of(context, repository, method, "path=" + path));
                    }
                }
            }
        }
        return details;
    }

    static Set<String> collectionAttributeNames(HibernateEntityModel entity) {
        Set<String> names = new HashSet<>();
        for (HibernateAttributeModel attribute : entity.collectionAttributes()) {
            names.add(attribute.name());
        }
        return names;
    }

    /**
     * Returns true when the JPQL query hydrates the whole root entity (e.g. {@code select o from Entity o},
     * {@code select distinct o ...}, {@code select object(o) ...}, or an implicit {@code from Entity o}) rather than a
     * constructor expression, scalar value, aggregate, or multi-select projection.
     */
    static boolean selectsWholeRootEntity(String query) {
        query = HibernateQueryShape.lexical(query);
        if (query == null || query.isBlank()) {
            return false;
        }
        String alias = rootAlias(query);
        if (alias == null) {
            return false;
        }
        String trimmed = query.trim();
        Matcher select = SELECT_CLAUSE.matcher(trimmed);
        String selectItem;
        if (select.find()) {
            selectItem = select.group(1).trim();
        } else if (trimmed.regionMatches(true, 0, "from", 0, 4)) {
            return true;
        } else {
            return false;
        }
        String normalized = DISTINCT_PREFIX.matcher(selectItem).replaceFirst("").trim();
        Matcher object = OBJECT_WRAPPER.matcher(normalized);
        if (object.matches()) {
            normalized = object.group(1);
        }
        return normalized.equalsIgnoreCase(alias);
    }

    static Class<?> associationTargetType(HibernateAttributeModel attribute) {
        if (attribute.isCollectionAssociation()) {
            java.lang.reflect.Type generic = attribute.genericType();
            if (generic instanceof java.lang.reflect.ParameterizedType parameterized) {
                java.lang.reflect.Type[] args = parameterized.getActualTypeArguments();
                if (args.length > 0 && args[args.length - 1] instanceof Class<?> raw) {
                    return raw;
                }
            }
            return null;
        }
        return attribute.rawType();
    }

    static boolean implementsPersistable(Class<?> type) {
        if (type == null) return false;
        if ("org.springframework.data.domain.Persistable".equals(type.getName())) return true;
        for (Class<?> iface : type.getInterfaces()) if (implementsPersistable(iface)) return true;
        return implementsPersistable(type.getSuperclass());
    }

    private static final Set<Integer> NON_ORDINAL_ENUM_JDBC_TYPES = Set.of(
            java.sql.Types.CHAR,
            java.sql.Types.VARCHAR,
            java.sql.Types.LONGVARCHAR,
            4001, // org.hibernate.type.SqlTypes.LONG32VARCHAR
            java.sql.Types.NCHAR,
            java.sql.Types.NVARCHAR,
            java.sql.Types.LONGNVARCHAR,
            4002, // org.hibernate.type.SqlTypes.LONG32NVARCHAR
            6000, // org.hibernate.type.SqlTypes.ENUM
            6001 // org.hibernate.type.SqlTypes.NAMED_ENUM
            );

    static boolean hasCustomIdentifierGenerator(HibernateAttributeModel attribute) {
        if (!attribute.hasId()) return false;
        for (Annotation annotation : attribute.annotations()) {
            for (Annotation meta : annotation.annotationType().getAnnotations()) {
                if ("org.hibernate.annotations.IdGeneratorType"
                        .equals(meta.annotationType().getName())) return true;
            }
        }
        return false;
    }

    static boolean hasEnumeratedValue(HibernateAttributeModel attribute) {
        if (attribute.rawType() == null || !attribute.rawType().isEnum()) return false;
        for (java.lang.reflect.Field field : attribute.rawType().getDeclaredFields()) {
            for (Annotation annotation : field.getAnnotations()) {
                if ("jakarta.persistence.EnumeratedValue"
                        .equals(annotation.annotationType().getName())) return true;
            }
        }
        return false;
    }

    static boolean hasExplicitNonOrdinalEnumMapping(HibernateEntityModel entity, HibernateAttributeModel attribute) {
        Annotation jdbcTypeCode = attribute.annotation("org.hibernate.annotations.JdbcTypeCode");
        if (jdbcTypeCode != null) {
            Integer code = attribute.annotationIntValue(jdbcTypeCode, "value");
            if (code != null && NON_ORDINAL_ENUM_JDBC_TYPES.contains(code)) {
                return true;
            }
        }
        if (attribute.annotation("org.hibernate.annotations.JdbcType") != null
                || attribute.annotation("org.hibernate.annotations.Type") != null) {
            return true;
        }
        return hasActiveConversion(entity, attribute);
    }

    private static boolean hasActiveConversion(HibernateEntityModel entity, HibernateAttributeModel attribute) {
        for (Annotation annotation : attribute.annotations()) {
            String typeName = annotation.annotationType().getName();
            if ("jakarta.persistence.Convert".equals(typeName)) {
                return !Boolean.TRUE.equals(attribute.annotationBooleanValue(annotation, "disableConversion"));
            }
            if ("jakarta.persistence.Converts".equals(typeName)) {
                Boolean decision = evaluateConvertsDecision(annotation, attribute, true);
                if (decision != null) {
                    return decision;
                }
            }
        }
        if (entity != null && entity.javaType() != null) {
            for (Class<?> current = entity.javaType();
                    current != null && current != Object.class;
                    current = current.getSuperclass()) {
                for (Annotation annotation : current.getDeclaredAnnotations()) {
                    String typeName = annotation.annotationType().getName();
                    if ("jakarta.persistence.Convert".equals(typeName)
                            && matchesClassLevelConvertPath(annotation, attribute)) {
                        return !Boolean.TRUE.equals(attribute.annotationBooleanValue(annotation, "disableConversion"));
                    }
                    if ("jakarta.persistence.Converts".equals(typeName)) {
                        Boolean decision = evaluateConvertsDecision(annotation, attribute, false);
                        if (decision != null) {
                            return decision;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static Boolean evaluateConvertsDecision(
            Annotation converts, HibernateAttributeModel attribute, boolean alreadyScopedToAttribute) {
        try {
            Object value = converts.annotationType().getMethod("value").invoke(converts);
            if (value instanceof Annotation[] array) {
                for (Annotation convert : array) {
                    if (alreadyScopedToAttribute || matchesClassLevelConvertPath(convert, attribute)) {
                        return !Boolean.TRUE.equals(attribute.annotationBooleanValue(convert, "disableConversion"));
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
        return null;
    }

    private static boolean matchesClassLevelConvertPath(Annotation convert, HibernateAttributeModel attribute) {
        String attributeName = attribute.annotationStringValue(convert, "attributeName");
        if (attributeName == null || attributeName.isBlank()) {
            return true;
        }
        String trimmed = attributeName.trim();
        return trimmed.equals(attribute.name()) || trimmed.equals(attribute.propertyName());
    }

    static boolean isSingleRowKeyDelete(
            HibernateContext context, HibernateRepositoryModel repository, HibernateRepositoryMethodModel method) {
        if (method == null
                || method.hasCollectionParameter()
                || method.parameterTypes().isEmpty()
                || method.methodName() == null) {
            return false;
        }
        String suffix;
        if (method.methodName().startsWith("deleteBy")) {
            suffix = method.methodName().substring("deleteBy".length());
        } else if (method.methodName().startsWith("removeBy")) {
            suffix = method.methodName().substring("removeBy".length());
        } else {
            return false;
        }
        if (suffix.isBlank()) {
            return false;
        }
        String[] rawTerms = suffix.split("And(?=[A-Z])", -1);
        if (rawTerms.length != method.parameterTypes().size()) {
            return false;
        }
        Set<String> terms = new LinkedHashSet<>();
        for (String rawTerm : rawTerms) {
            String normalized = normalizeEqualityTerm(rawTerm);
            if (normalized == null || normalized.isEmpty()) {
                return false;
            }
            terms.add(normalized);
        }
        if (terms.size() != method.parameterTypes().size()) {
            return false;
        }
        Class<?> domainType = method.domainType() != null ? method.domainType() : repository.domainType();
        HibernateEntityModel entity = null;
        if (domainType != null) {
            entity = entitiesByJavaType(context.entities()).get(domainType.getName());
            if (entity == null) {
                entity = HibernateEntityModel.fromClass(domainType);
            }
        }
        Set<String> idProperties = new LinkedHashSet<>();
        Set<String> naturalIdProperties = new LinkedHashSet<>();
        if (entity != null) {
            for (HibernateAttributeModel attribute : entity.attributes()) {
                String cap = capitalize(attribute.propertyName());
                if (cap == null) {
                    continue;
                }
                if (attribute.hasId() || attribute.annotation("jakarta.persistence.EmbeddedId") != null) {
                    idProperties.add(cap);
                }
                if (attribute.annotation("org.hibernate.annotations.NaturalId") != null) {
                    naturalIdProperties.add(cap);
                }
            }
        }
        if (!idProperties.isEmpty() && terms.equals(idProperties)) {
            return true;
        }
        return !naturalIdProperties.isEmpty() && terms.equals(naturalIdProperties);
    }

    private static String normalizeEqualityTerm(String term) {
        if (term == null || term.isEmpty() || !Character.isUpperCase(term.charAt(0))) {
            return null;
        }
        if (term.endsWith("Equals") && term.length() > "Equals".length()) {
            return term.substring(0, term.length() - "Equals".length());
        }
        if (term.endsWith("Is") && term.length() > "Is".length()) {
            return term.substring(0, term.length() - "Is".length());
        }
        return term;
    }

    private static String capitalize(String propertyName) {
        if (propertyName == null || propertyName.isBlank() || propertyName.contains(".")) {
            return null;
        }
        return Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
    }
}

final class EagerFetchRule extends AbstractHibernateRule {

    EagerFetchRule() {
        super(new HibernateRuleDefinition(
                "HIB-FETCH-001",
                "Review eager to-one fetch plans",
                HibernateCategory.FETCHING,
                "MEDIUM",
                "Reviews @ManyToOne and @OneToOne mappings with FetchType.EAGER, including JPA's default."
                        + " The declaration alone does not establish query counts or unbounded loading.",
                "Review whether each use case needs the to-one association. Consider LAZY mappings with explicit"
                        + " fetch joins, entity graphs, or DTO queries; verify the actual query plan.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isToOneAssociation)) {
                if (HibernateRuleModelSupport.hasDeclaredEagerFetch(context, attribute)) {
                    details.add(
                            attribute.description() + " is mapped as FetchType.EAGER.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class EagerCollectionFetchRule extends AbstractHibernateRule {

    EagerCollectionFetchRule() {
        super(new HibernateRuleDefinition(
                "HIB-FETCH-010",
                "Eager collection fetching should stay bounded",
                HibernateCategory.FETCHING,
                "HIGH",
                "Detects @OneToMany, @ManyToMany, and @ElementCollection mappings with FetchType.EAGER."
                        + " Loading all collection members can amplify the fetched graph and payload.",
                "Prefer LAZY collections and fetch required members explicitly with targeted queries, fetch joins,"
                        + " entity graphs, or DTO queries. Bound collection loading to the use case.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(),
                    candidate -> candidate.isCollectionAssociation() || candidate.isElementCollection())) {
                if (HibernateRuleModelSupport.hasDeclaredEagerFetch(context, attribute)) {
                    details.add(
                            attribute.description()
                                    + (attribute.isElementCollection()
                                            ? " is an @ElementCollection mapped as FetchType.EAGER."
                                            : " is mapped as FetchType.EAGER."),
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class IdentityIdentifierRule extends AbstractHibernateRule {

    IdentityIdentifierRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-001",
                        "Review IDENTITY insert-generation trade-offs",
                        HibernateCategory.IDENTIFIERS,
                        "MEDIUM",
                        "IDENTITY is supported but prevents batching the affected inserts. HIB-ID-006 owns the"
                                + " stronger finding when this unit has a batch size above one.",
                        "Keep IDENTITY when it fits the database and workload. Consider sequence allocation where"
                                + " supported and insert batching matters.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        Integer batchSize = context.observed()
                ? context.factorySettings().jdbcBatchSize()
                : context.firstIntegerProperty(
                        "spring.jpa.properties.hibernate.jdbc.batch_size", "hibernate.jdbc.batch_size");
        if (batchSize != null && batchSize > 1)
            return skipped("HIB-ID-006 owns the observed insert-batching conflict.");
        List<Map.Entry<HibernateEntityModel, HibernateAttributeModel>> identityAttributes = new ArrayList<>();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.generatedValueAnnotation() != null)) {
                Annotation generatedValue = attribute.generatedValueAnnotation();
                if (generatedValue != null
                        && "IDENTITY".equals(attribute.annotationValueName(generatedValue, "strategy"))) {
                    identityAttributes.add(Map.entry(entity, attribute));
                }
            }
        }
        if (identityAttributes.isEmpty()) {
            return pass();
        }
        if (!HibernateRuleModelSupport.supportsSequences(context)) {
            context.evidence().markApplicable(false);
            return skipped(
                    "The persistence unit's dialect does not support sequences, so GenerationType.IDENTITY is native.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (Map.Entry<HibernateEntityModel, HibernateAttributeModel> entry : identityAttributes) {
            HibernateEntityModel entity = entry.getKey();
            HibernateAttributeModel attribute = entry.getValue();
            details.add(
                    attribute.description() + " uses GenerationType.IDENTITY.",
                    HibernateLocations.of(attribute),
                    HibernateIdentities.of(context, entity, attribute));
        }
        return violation(context, details);
    }
}

final class TableIdentifierRule extends AbstractHibernateRule {

    TableIdentifierRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-002",
                        "Review table-based identifier allocation",
                        HibernateCategory.IDENTIFIERS,
                        "MEDIUM",
                        "Reviews TABLE generator declarations and their allocation-table trade-off; actual contention"
                                + " and optimizer behavior are not measured.",
                        "Compare generator and pooling choices against the database and insert workload. The"
                                + " declaration does not demonstrate contention, and pooled table allocation may be"
                                + " intentional.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.generatedValueAnnotation() != null)) {
                Annotation generatedValue = attribute.generatedValueAnnotation();
                if (generatedValue == null) {
                    continue;
                }
                String strategy = attribute.annotationValueName(generatedValue, "strategy");
                if ("TABLE".equals(strategy)) {
                    details.add(
                            attribute.description() + " uses GenerationType.TABLE.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class SequenceAllocationSizeRule extends AbstractHibernateRule {

    SequenceAllocationSizeRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-003",
                        "Review sequence allocation declarations",
                        HibernateCategory.IDENTIFIERS,
                        "MEDIUM",
                        "Detects @SequenceGenerator declarations with allocationSize=1.",
                        "Review which generator is actually selected before tuning allocation; larger allocations"
                                + " require optimizer/schema interoperability and are not universally mandatory.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators-sequence"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            Annotation entitySequence = entity.annotation("jakarta.persistence.SequenceGenerator");
            if (entitySequence != null) context.evidence().markApplicable(true);
            if (allocationSizeIsOne(entitySequence, entity)) {
                details.add(
                        entity.name() + " declares @SequenceGenerator(allocationSize=1).",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(), candidate -> candidate.sequenceGeneratorAnnotation() != null)) {
                Annotation sequenceGenerator = attribute.sequenceGeneratorAnnotation();
                if (allocationSizeIsOne(sequenceGenerator, entity)) {
                    details.add(
                            attribute.description() + " declares @SequenceGenerator(allocationSize=1).",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private boolean allocationSizeIsOne(Annotation annotation, HibernateEntityModel entity) {
        if (annotation == null) {
            return false;
        }
        Integer allocationSize = entity.annotationIntValue(annotation, "allocationSize");
        return Integer.valueOf(1).equals(allocationSize);
    }
}

final class UnidirectionalOneToManyRule extends AbstractHibernateRule {

    UnidirectionalOneToManyRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-001",
                        "One-to-many associations should be bidirectional or join-column based",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Reviews declared unidirectional @OneToMany mappings without mappedBy or join columns."
                                + " Join-table mutation cost depends on effective mapping and workload.",
                        "Prefer a bidirectional association: put @ManyToOne on the child and @OneToMany(mappedBy=...)"
                                + " on the parent so the child's foreign key owns the relationship. If a unidirectional"
                                + " mapping is intentional, add @JoinColumn to drop the join table (note the extra UPDATE"
                                + " statements flagged by HIB-MAP-020).",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#associations-one-to-many"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isOneToMany)) {
                Annotation oneToMany = attribute.oneToManyAnnotation();
                if (!attribute.isOneToMany() || oneToMany == null) {
                    continue;
                }
                String mappedBy = attribute.annotationStringValue(oneToMany, "mappedBy");
                if ((mappedBy == null || mappedBy.isBlank()) && !attribute.hasJoinColumn()) {
                    details.add(
                            attribute.description() + " is unidirectional @OneToMany without mappedBy or @JoinColumn.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class ManyToManyListRule extends AbstractHibernateRule {

    ManyToManyListRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-002",
                        "Review many-to-many list semantics",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Reviews @ManyToMany Lists without an explicit order column. Ordered lists are intentional"
                                + " mappings; effective default list semantics and mutation SQL are not reconstructed.",
                        "Preserve domain ordering and benchmark mutation behavior. Consider Set only when its"
                                + " uniqueness semantics fit, or a link entity when the relationship has its own"
                                + " attributes or lifecycle.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#associations-many-to-many"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isManyToMany)) {
                if (attribute.isManyToMany() && attribute.isListAttribute() && !attribute.hasOrderColumn()) {
                    details.add(
                            attribute.description()
                                    + " is @ManyToMany and declared as a List without @OrderColumn."
                                    + " Consider a link entity when link lifecycle or attributes matter.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class ManyToManyRemoveCascadeRule extends AbstractHibernateRule {

    ManyToManyRemoveCascadeRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-004",
                "Many-to-many associations should not cascade remove",
                HibernateCategory.MAPPING,
                "HIGH",
                "Detects @ManyToMany mappings whose cascade list contains REMOVE or ALL.",
                "Remove REMOVE/ALL cascades from many-to-many associations; model the join table as an entity"
                        + " when lifecycle ownership is needed.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#pc-cascade"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isManyToMany)) {
                Annotation manyToMany = attribute.manyToManyAnnotation();
                if (manyToMany != null && hasRemoveCascade(attribute, manyToMany)) {
                    details.add(
                            attribute.description() + " cascades REMOVE/ALL across @ManyToMany.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private boolean hasRemoveCascade(HibernateAttributeModel attribute, Annotation annotation) {
        return attribute.annotationEnumArrayContains(annotation, "cascade", "REMOVE")
                || attribute.annotationEnumArrayContains(annotation, "cascade", "ALL");
    }
}

final class ManyToOneRemoveCascadeRule extends AbstractHibernateRule {

    ManyToOneRemoveCascadeRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-005",
                "Many-to-one associations should not cascade remove",
                HibernateCategory.MAPPING,
                "HIGH",
                "Detects @ManyToOne mappings whose cascade list contains REMOVE or ALL.",
                "Remove REMOVE/ALL cascades from many-to-one associations so deletes do not propagate from"
                        + " children to shared parents.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#pc-cascade"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.manyToOneAnnotation() != null)) {
                Annotation manyToOne = attribute.manyToOneAnnotation();
                if (manyToOne != null && hasRemoveCascade(attribute, manyToOne)) {
                    details.add(
                            attribute.description() + " cascades REMOVE/ALL across @ManyToOne.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private boolean hasRemoveCascade(HibernateAttributeModel attribute, Annotation annotation) {
        return attribute.annotationEnumArrayContains(annotation, "cascade", "REMOVE")
                || attribute.annotationEnumArrayContains(annotation, "cascade", "ALL");
    }
}

final class OneToOneWithoutMapsIdRule extends AbstractHibernateRule {

    OneToOneWithoutMapsIdRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-006",
                        "One-to-one associations should prefer shared primary keys",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Detects owning-side @OneToOne mappings that do not use @MapsId.",
                        "Use @MapsId for dependent one-to-one entities when the child row has the same lifecycle and"
                                + " identifier as the parent.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-derived"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings dependentDetails = new AdvisorFindings();
        AdvisorFindings plainDetails = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.oneToOneAnnotation() != null)) {
                Annotation oneToOne = attribute.oneToOneAnnotation();
                if (oneToOne == null || attribute.hasMapsId() || attribute.hasId()) {
                    continue;
                }
                String mappedBy = attribute.annotationStringValue(oneToOne, "mappedBy");
                if (mappedBy != null && !mappedBy.isBlank()) {
                    continue;
                }
                if (targetsOwnHierarchy(entity, attribute, oneToOne)) {
                    continue;
                }
                if (hasDependentSignal(attribute, oneToOne)) {
                    dependentDetails.add(
                            attribute.description()
                                    + " is an owning @OneToOne that looks lifecycle-dependent (optional=false or"
                                    + " cascade REMOVE/ALL) but does not use @MapsId.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                } else {
                    plainDetails.add(
                            attribute.description()
                                    + " is an owning @OneToOne without @MapsId; consider a shared primary key when the"
                                    + " child shares the parent's lifecycle and identifier.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        if (!dependentDetails.isEmpty()) {
            for (AdvisorViolation plain : plainDetails.list())
                dependentDetails.add(plain.text(), plain.location(), plain.identity());
            return violation(context, HibernateRuleSupport.MEDIUM, dependentDetails);
        }
        return violation(context, HibernateRuleSupport.LOW, plainDetails);
    }

    /**
     * A shared primary key is impossible when the association targets the owning entity or another entity of its
     * inheritance hierarchy: both rows live in one identifier space. Two entities that merely share a
     * {@code @MappedSuperclass} are independent hierarchies and stay reportable.
     */
    private boolean targetsOwnHierarchy(
            HibernateEntityModel entity, HibernateAttributeModel attribute, Annotation oneToOne) {
        Class<?> ownerRoot = entityRoot(entity.javaType());
        Class<?> targetRoot = entityRoot(HibernateRuleModelSupport.oneToOneTargetType(attribute, oneToOne));
        return ownerRoot != null && ownerRoot == targetRoot;
    }

    /**
     * The topmost {@code @Entity} class in the superclass chain. An entity declared only in {@code orm.xml} carries no
     * annotation, so the type itself stands for its own hierarchy.
     */
    private Class<?> entityRoot(Class<?> type) {
        Class<?> root = type;
        boolean annotated = false;
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            for (Annotation annotation : current.getDeclaredAnnotations()) {
                if ("jakarta.persistence.Entity"
                        .equals(annotation.annotationType().getName())) {
                    root = current;
                    annotated = true;
                    break;
                }
            }
        }
        return annotated || type == null ? root : type;
    }

    private boolean hasDependentSignal(HibernateAttributeModel attribute, Annotation oneToOne) {
        Boolean optional = attribute.annotationBooleanValue(oneToOne, "optional");
        boolean mandatory = Boolean.FALSE.equals(optional);
        boolean cascadesRemove = attribute.annotationEnumArrayContains(oneToOne, "cascade", "REMOVE")
                || attribute.annotationEnumArrayContains(oneToOne, "cascade", "ALL");
        return mandatory || cascadesRemove;
    }
}

final class TablePerClassInheritanceRule extends AbstractHibernateRule {

    TablePerClassInheritanceRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-007",
                        "Review TABLE_PER_CLASS polymorphic queries",
                        HibernateCategory.MAPPING,
                        "INFO",
                        "Detects @Inheritance(strategy = TABLE_PER_CLASS), which requires UNION queries for"
                                + " polymorphic loads.",
                        "Evaluate the polymorphic query workload before changing inheritance strategy. Subtype-only"
                                + " access can make TABLE_PER_CLASS intentional; the declaration does not prove expensive"
                                + " queries are executed.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#entity-inheritance"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            Annotation inheritance = entity.annotation("jakarta.persistence.Inheritance");
            String strategy = entity.annotationValueName(inheritance, "strategy");
            if ("TABLE_PER_CLASS".equals(strategy)) {
                details.add(
                        entity.name() + " uses InheritanceType.TABLE_PER_CLASS.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class NotFoundIgnoreRule extends AbstractHibernateRule {

    NotFoundIgnoreRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-008",
                        "@NotFound(IGNORE) should be reviewed",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Detects Hibernate @NotFound(action = IGNORE), which hides missing references and forces eager"
                                + " resolution.",
                        "Fix referential integrity or model optional data explicitly instead of suppressing missing"
                                + " target rows.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#associations-not-found"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(),
                    candidate -> candidate.isAssociation()
                            || candidate.annotation("org.hibernate.annotations.NotFound") != null)) {
                Annotation notFound = attribute.annotation("org.hibernate.annotations.NotFound");
                if ("IGNORE".equals(attribute.annotationValueName(notFound, "action"))) {
                    details.add(
                            attribute.description() + " uses @NotFound(action=IGNORE).",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class OptionalPersistentAttributeRule extends AbstractHibernateRule {

    OptionalPersistentAttributeRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-009",
                "Persistent attributes should not be Optional",
                HibernateCategory.MAPPING,
                "MEDIUM",
                "Detects mapped attributes declared as java.util.Optional.",
                "Map the underlying nullable type and expose Optional from a non-persistent getter if desired.",
                "https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2.html#a19"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(entity.attributes())) {
                if (attribute.isOptionalAttribute()) {
                    details.add(
                            attribute.description() + " is mapped as java.util.Optional.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class OrdinalEnumRule extends AbstractHibernateRule {

    OrdinalEnumRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-003",
                "Enum attributes should declare an explicit storage strategy",
                HibernateCategory.MAPPING,
                "MEDIUM",
                "Reviews enum declarations without explicit storage metadata, respecting local converters and"
                        + " @EnumeratedValue. Auto-apply converters and XML mappings remain unobserved, so ordinal storage"
                        + " is not established.",
                "Declare the enum mapping explicitly. Prefer STRING, a database-native enum type, or a converter with"
                        + " stable database codes.",
                "https://vladmihalcea.com/the-best-way-to-map-an-enum-type-with-jpa-and-hibernate/"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isEnumAttribute)) {
                if (!attribute.isEnumAttribute()) {
                    continue;
                }
                Annotation enumerated = attribute.enumeratedAnnotation();
                if (enumerated == null
                        && !HibernateRuleModelSupport.hasExplicitNonOrdinalEnumMapping(entity, attribute)
                        && !HibernateRuleModelSupport.hasEnumeratedValue(attribute)) {
                    details.add(
                            attribute.description()
                                    + " has no explicit enum storage annotation; review converters and effective"
                                    + " mapping before assuming ORDINAL.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class ExplicitOrdinalEnumRule extends AbstractHibernateRule {

    ExplicitOrdinalEnumRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-022",
                "Explicit ordinal enum mappings should be reviewed",
                HibernateCategory.MAPPING,
                "INFO",
                "Detects enum attributes explicitly mapped with @Enumerated(ORDINAL).",
                "Prefer STRING, a database-native enum type, or a converter with stable database codes. Keep ORDINAL"
                        + " only when append-only enum ordering is an explicit schema contract.",
                "https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2.html"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isEnumAttribute)) {
                Annotation enumerated = attribute.enumeratedAnnotation();
                if (attribute.isEnumAttribute()
                        && enumerated != null
                        && !HibernateRuleModelSupport.hasExplicitNonOrdinalEnumMapping(entity, attribute)
                        && !HibernateRuleModelSupport.hasEnumeratedValue(attribute)
                        && "ORDINAL".equals(attribute.annotationValueName(enumerated, "value"))) {
                    details.add(
                            attribute.description() + " explicitly uses EnumType.ORDINAL.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class MissingBatchFetchRule extends AbstractHibernateRule {

    MissingBatchFetchRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-002",
                        "Batch fetching should cover lazy secondary-select associations",
                        HibernateCategory.FETCHING,
                        "INFO",
                        "Detects lazy to-one and collection associations that can initialize through secondary selects"
                                + " without hibernate.default_batch_fetch_size or an applicable @BatchSize.",
                        "Set a bounded hibernate.default_batch_fetch_size or targeted @BatchSize for associations"
                                + " traversed across multiple owner rows; use explicit fetch plans or paged queries for a"
                                + " single oversized collection.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching-batch"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.hasAssociations()) {
            return skipped("No mapped associations were detected.");
        }
        Integer defaultBatchSize = context.defaultBatchFetchSize();
        List<HibernateAttributeModel> candidates = context.targets(
                context.entities().stream()
                        .flatMap(entity -> entity.attributes().stream())
                        .toList(),
                attribute -> isBatchFetchCandidate(context, attribute));
        context.evidence()
                .markApplicable(!candidates.isEmpty()
                        || context.evidence().gaps().containsKey(HibernateEvidenceGap.FETCH_DEFAULT));
        if (defaultBatchSize != null && defaultBatchSize > 0) {
            return pass();
        }
        Map<String, HibernateEntityModel> entitiesByJavaType =
                HibernateRuleModelSupport.entitiesByJavaType(context.entities());
        Map<HibernateAttributeModel, HibernateEntityModel> owners =
                HibernateRuleModelSupport.attributeOwners(context.entities());
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateAttributeModel attribute : candidates) {
            if (isCoveredByBatchSize(attribute, entitiesByJavaType)) {
                continue;
            }
            details.add(
                    attribute.description()
                            + " can initialize through secondary selects without a global batch-fetch size or"
                            + " applicable @BatchSize.",
                    HibernateLocations.of(attribute),
                    HibernateIdentities.of(context, owners.get(attribute), attribute));
        }
        return violation(context, details);
    }

    private boolean isBatchFetchCandidate(HibernateContext context, HibernateAttributeModel attribute) {
        Annotation association = attribute.associationAnnotation();
        if (association == null || hasNonBatchFetchMode(attribute)) {
            return false;
        }
        String fetch = HibernateRuleModelSupport.declaredFetchType(context, attribute);
        if ("EAGER".equals(fetch)) {
            return false;
        }
        return attribute.isCollectionAssociation() || (attribute.isToOneAssociation() && "LAZY".equals(fetch));
    }

    private boolean hasNonBatchFetchMode(HibernateAttributeModel attribute) {
        Annotation fetch = attribute.fetchAnnotation();
        if (fetch == null) {
            return false;
        }
        String mode = attribute.annotationValueName(fetch, "value");
        return "JOIN".equals(mode) || "SUBSELECT".equals(mode);
    }

    private boolean isCoveredByBatchSize(
            HibernateAttributeModel attribute, Map<String, HibernateEntityModel> entitiesByJavaType) {
        if (attribute.hasBatchSizeAnnotation()) {
            return true;
        }
        if (!attribute.isToOneAssociation()) {
            return false;
        }
        Class<?> targetType = HibernateRuleModelSupport.associationTargetType(attribute);
        HibernateEntityModel target = targetType == null ? null : entitiesByJavaType.get(targetType.getName());
        return target != null && target.hasBatchSizeAnnotation();
    }
}

final class CollectionJoinFetchPageableRule extends AbstractHibernateRule {

    CollectionJoinFetchPageableRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-003",
                        "Collection fetch joins should not be paged directly",
                        HibernateCategory.FETCHING,
                        "HIGH",
                        "Detects Spring Data JPQL queries that combine Pageable with a collection JOIN FETCH.",
                        "Page root ids first, then fetch the required collection graph in a second query inside the"
                                + " same transaction.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#hql-explicit-fetch-join"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        return violation(context, HibernateRuleModelSupport.paginatedCollectionFetchFindings(context));
    }
}

final class LazyLoadNoTransRule extends AbstractHibernateRule {

    LazyLoadNoTransRule() {
        super(new HibernateRuleDefinition(
                "HIB-CONFIG-003",
                "Lazy loading outside transactions should stay disabled",
                HibernateCategory.CONFIGURATION,
                "HIGH",
                "Detects hibernate.enable_lazy_load_no_trans=true.",
                "Remove this setting and fetch required data inside transaction boundaries with explicit fetch"
                        + " plans or DTO queries.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.isPropertyTrue(
                "spring.jpa.properties.hibernate.enable_lazy_load_no_trans", "hibernate.enable_lazy_load_no_trans")) {
            return settingViolation(
                    context,
                    "hibernate.enable_lazy_load_no_trans",
                    "hibernate.enable_lazy_load_no_trans=true is enabled.");
        }
        return pass();
    }
}

final class JdbcBatchSizeRule extends AbstractHibernateRule {

    JdbcBatchSizeRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-004",
                        "JDBC batching should be configured for writes",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects hibernate.jdbc.batch_size values below 2, which cannot combine multiple statements"
                                + " into one JDBC batch. Even when entities use GenerationType.IDENTITY (leaving"
                                + " inserts unbatched), a batch size above 1 still batches UPDATE and DELETE"
                                + " statements.",
                        "Benchmark a bounded JDBC batch size for write workloads; no single batch size is optimal for"
                                + " every application.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#batch-session-batch"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        Integer batchSize = context.firstIntegerProperty(
                "spring.jpa.properties.hibernate.jdbc.batch_size", "hibernate.jdbc.batch_size");
        if (batchSize != null && batchSize > 1) {
            return pass();
        }
        String detail = allWritableEntitiesUseIdentity(context)
                ? "hibernate.jdbc.batch_size is not configured with a value greater than 1; even though writable"
                        + " entities use GenerationType.IDENTITY (so inserts remain unbatched), a positive batch size"
                        + " still batches UPDATE and DELETE statements."
                : "hibernate.jdbc.batch_size is not configured with a value greater than 1.";
        return settingViolation(context, "hibernate.jdbc.batch_size", detail);
    }

    private static boolean allWritableEntitiesUseIdentity(HibernateContext context) {
        List<HibernateEntityModel> writable = context.entities().stream()
                .filter(entity ->
                        !entity.isImmutable() && !HibernateRuleModelSupport.isQuarkusDataRecordOrJavaRecord(entity))
                .toList();
        if (writable.isEmpty()) {
            return false;
        }
        for (HibernateEntityModel entity : writable) {
            boolean identityId = entity.attributes().stream().anyMatch(attribute -> {
                if (!attribute.hasId()) {
                    return false;
                }
                Annotation generatedValue = attribute.generatedValueAnnotation();
                return generatedValue != null
                        && "IDENTITY".equals(attribute.annotationValueName(generatedValue, "strategy"));
            });
            if (!identityId) {
                return false;
            }
        }
        return true;
    }
}

final class OrderedBatchingRule extends AbstractHibernateRule {

    OrderedBatchingRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-005",
                        "JDBC batching should order inserts and updates",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects configured JDBC batching without hibernate.order_inserts and hibernate.order_updates.",
                        "Benchmark insert/update ordering: grouping can improve batches but sorting also has a cost."
                                + " Factory defaults do not prove per-session behavior.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#batch-session-batch"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        Integer batchSize = context.firstIntegerProperty(
                "spring.jpa.properties.hibernate.jdbc.batch_size", "hibernate.jdbc.batch_size");
        if (batchSize == null || batchSize <= 1) {
            return skipped("JDBC batching is not configured.");
        }
        AdvisorFindings details = new AdvisorFindings();
        if (context.observed()) {
            Boolean inserts = context.factorySettings().orderInserts();
            Boolean updates = context.factorySettings().orderUpdates();
            if (inserts == null || updates == null) context.missingEvidence(HibernateEvidenceGap.FACTORY_SETTING);
            if (Boolean.FALSE.equals(inserts))
                details.add(
                        "The factory insert-ordering default is disabled.",
                        null,
                        HibernateIdentities.setting(context, "hibernate.order_inserts"));
            if (Boolean.FALSE.equals(updates))
                details.add(
                        "The factory update-ordering default is disabled.",
                        null,
                        HibernateIdentities.setting(context, "hibernate.order_updates"));
            return violation(context, details);
        }
        if (!context.isPropertyTrue("spring.jpa.properties.hibernate.order_inserts", "hibernate.order_inserts")) {
            details.add(
                    "hibernate.order_inserts is not enabled.",
                    null,
                    HibernateIdentities.setting(context, "hibernate.order_inserts"));
        }
        if (!context.isPropertyTrue("spring.jpa.properties.hibernate.order_updates", "hibernate.order_updates")) {
            details.add(
                    "hibernate.order_updates is not enabled.",
                    null,
                    HibernateIdentities.setting(context, "hibernate.order_updates"));
        }
        return violation(context, details);
    }
}

final class SlowQueryLogRule extends AbstractHibernateRule {

    SlowQueryLogRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-006",
                        "Slow query logging should be available in development",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects missing Hibernate slow-query threshold configuration.",
                        "Configure a bounded slow-query threshold in development and staging profiles to surface"
                                + " expensive SQL early.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.log_slow_query"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        Integer threshold = context.firstIntegerProperty(
                "spring.jpa.properties.hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS",
                "hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS",
                "spring.jpa.properties.hibernate.log_slow_query",
                "hibernate.log_slow_query");
        if (threshold != null && threshold > 0) {
            return pass();
        }
        return settingViolation(
                context, "hibernate.log_slow_query", "No positive Hibernate slow-query threshold was detected.");
    }
}

/**
 * What an observed, resource-local persistence unit says about auto-commit: Hibernate's effective belief that its
 * connection provider disables it, and the auto-commit default of the pool the unit was attributed to. Anything
 * that cannot be proven yields a controlled skip reason instead of values, so an unknown never becomes a pass.
 */
record PoolAutoCommitEvidence(
        String skipReason, boolean providerDisablesAutoCommit, HibernatePoolObservation pool, boolean poolAutoCommit) {

    static PoolAutoCommitEvidence of(HibernateContext context) {
        HibernateFactorySettings settings = context.factorySettings();
        context.evidence().markApplicableIf(!context.entities().isEmpty());
        switch (settings.transactionMode()) {
            case JTA -> {
                return skip("JTA transaction management was detected; the pool's auto-commit default does not apply.");
            }
            case UNKNOWN -> {
                context.missingEvidence(HibernateEvidenceGap.FACTORY_SETTING);
                return skip("The persistence unit's transaction mode could not be observed.");
            }
            default -> {}
        }
        if (settings.providerDisablesAutoCommit() == null) {
            context.missingEvidence(HibernateEvidenceGap.FACTORY_SETTING);
            return skip("Hibernate's effective hibernate.connection.provider_disables_autocommit could not be"
                    + " observed.");
        }
        HibernatePoolObservation pool = context.pool();
        if (pool == null) {
            context.missingEvidence(HibernateEvidenceGap.POOL_GUARANTEES_BY_DESIGN);
            return skip("The persistence unit could not be attributed to one HikariCP or Agroal pool; no connection is"
                    + " acquired to find out.");
        }
        if (pool.autoCommit() == null) {
            context.missingEvidence(HibernateEvidenceGap.POOL_GUARANTEES_BY_DESIGN);
            return skip("The attributed pool did not report its auto-commit default; no connection is acquired to"
                    + " find out.");
        }
        return new PoolAutoCommitEvidence(null, settings.providerDisablesAutoCommit(), pool, pool.autoCommit());
    }

    private static PoolAutoCommitEvidence skip(String reason) {
        return new PoolAutoCommitEvidence(reason, false, null, false);
    }

    boolean skipped() {
        return skipReason != null;
    }

    String poolDescription() {
        String implementation = pool.implementation() == null ? "Connection" : pool.implementation();
        return implementation + " pool " + pool.dataSourceName();
    }
}

final class ProviderDisablesAutocommitRule extends AbstractHibernateRule {

    ProviderDisablesAutocommitRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-008",
                        "Connection providers should disable auto-commit explicitly",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects resource-local persistence units whose pool already hands out connections with"
                                + " auto-commit disabled while hibernate.connection.provider_disables_autocommit is"
                                + " not enabled.",
                        "Set hibernate.connection.provider_disables_autocommit=true only because the pool"
                                + " already disables auto-commit (Spring Boot with HikariCP:"
                                + " spring.datasource.hikari.auto-commit=false), so Hibernate can skip"
                                + " setAutoCommit(false) and delay acquiring the connection until the first"
                                + " statement. Never set it for a pool that hands out auto-commit connections.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#database-connectionprovider"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()) {
            PoolAutoCommitEvidence evidence = PoolAutoCommitEvidence.of(context);
            if (evidence.skipped()) return skipped(evidence.skipReason());
            if (!evidence.providerDisablesAutoCommit() && !evidence.poolAutoCommit()) {
                return settingViolation(
                        context,
                        "hibernate.connection.provider_disables_autocommit",
                        evidence.poolDescription() + " disables auto-commit (autoCommit=false) but"
                                + " hibernate.connection.provider_disables_autocommit is off, so Hibernate acquires"
                                + " connections eagerly.");
            }
            return pass();
        }
        if (context.isPropertyTrue("spring.jta.enabled")
                || "JTA"
                        .equalsIgnoreCase(context.firstProperty(
                                "spring.jpa.properties.jakarta.persistence.transactionType",
                                "spring.jpa.properties.javax.persistence.transactionType",
                                "jakarta.persistence.transactionType",
                                "javax.persistence.transactionType"))) {
            return skipped("JTA transaction management was detected.");
        }
        if (context.isPropertyTrue(
                "spring.jpa.properties.hibernate.connection.provider_disables_autocommit",
                "hibernate.connection.provider_disables_autocommit")) {
            return pass();
        }
        Boolean hikariAutoCommit = context.booleanProperty("spring.datasource.hikari.auto-commit");
        if (Boolean.FALSE.equals(hikariAutoCommit)) {
            return settingViolation(
                    context,
                    "hibernate.connection.provider_disables_autocommit",
                    "spring.datasource.hikari.auto-commit=false but"
                            + " hibernate.connection.provider_disables_autocommit is not enabled, so Hibernate"
                            + " acquires the JDBC connection eagerly on transaction start.");
        }
        return skipped("Auto-commit handling could not be confirmed; set"
                + " hibernate.connection.provider_disables_autocommit=true when the connection pool disables"
                + " auto-commit.");
    }
}

final class ProviderAutoCommitContradictionRule extends AbstractHibernateRule {

    ProviderAutoCommitContradictionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-021",
                        "Provider auto-commit setting should match the pool",
                        HibernateCategory.CONFIGURATION,
                        "HIGH",
                        "Detects resource-local persistence units where"
                                + " hibernate.connection.provider_disables_autocommit is enabled but the pool hands"
                                + " out auto-commit connections, so Hibernate never disables auto-commit and each"
                                + " statement commits on its own.",
                        "Disable auto-commit in the pool (Spring Boot with HikariCP:"
                                + " spring.datasource.hikari.auto-commit=false) or remove"
                                + " hibernate.connection.provider_disables_autocommit so Hibernate disables"
                                + " auto-commit itself. Quarkus has no quarkus.datasource.jdbc.auto-commit"
                                + " setting for Agroal, so there remove the property.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#database-connectionprovider"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.observed()) {
            return skipped("The pool's auto-commit default is only observed for a live persistence unit.");
        }
        PoolAutoCommitEvidence evidence = PoolAutoCommitEvidence.of(context);
        if (evidence.skipped()) return skipped(evidence.skipReason());
        if (evidence.providerDisablesAutoCommit() && evidence.poolAutoCommit()) {
            return settingViolation(
                    context,
                    "hibernate.connection.provider_disables_autocommit",
                    "hibernate.connection.provider_disables_autocommit=true, but "
                            + evidence.poolDescription() + " hands out auto-commit connections (autoCommit=true), so"
                            + " transactions are not atomic.");
        }
        return pass();
    }
}

final class InClausePaddingRule extends AbstractHibernateRule {

    private static final Pattern QUOTED_LITERAL = Pattern.compile("'(?:''|[^'])*'");
    private static final Pattern IN_PREDICATE = Pattern.compile("(?is)\\b(?:not\\s+)?in\\s*(?:\\(|:|\\?)");

    InClausePaddingRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-009",
                        "Collection-parameter queries should use IN-clause padding",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects repository queries with collection parameters when"
                                + " hibernate.query.in_clause_parameter_padding is disabled.",
                        "Enable IN-clause parameter padding when variable-length IN predicates are common and the"
                                + " database benefits from plan reuse.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.query.in_clause_parameter_padding"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) return skipped("No repository query metadata is available.");
        boolean padding = context.isPropertyTrue(
                "spring.jpa.properties.hibernate.query.in_clause_parameter_padding",
                "hibernate.query.in_clause_parameter_padding");
        List<HibernateRepositoryMethodModel> methods = context.targets(
                context.repositories().stream()
                        .flatMap(repository -> repository.methods().stream())
                        .toList(),
                candidate ->
                        !candidate.nativeQuery() && candidate.query() != null && candidate.hasCollectionParameter());
        context.evidence().markApplicable(!methods.isEmpty());
        if (padding) {
            return pass();
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryMethodModel method : methods) {
            String query = HibernateQueryShape.lexical(method.query());
            if (query == null || HibernateQueryShape.root(context, method, false) == null) continue;
            boolean bound = !context.observed()
                    || method.evidence().collectionParameterBindings().stream()
                            .anyMatch(binding -> Pattern.compile(
                                            "(?i)\\bin\\s*\\(?\\s*" + Pattern.quote(binding) + "(?![\\w])")
                                    .matcher(query)
                                    .find());
            if (bound && hasInPredicate(query)) {
                details.add(
                        method.description() + " has a collection parameter in an IN predicate.",
                        HibernateLocations.of(method),
                        HibernateIdentities.of(context, method));
            }
        }
        return violation(context, details);
    }

    private boolean hasInPredicate(String query) {
        String stripped = QUOTED_LITERAL.matcher(query).replaceAll(" ");
        return IN_PREDICATE.matcher(stripped).find();
    }
}

final class QueryCacheRegionFactoryRule extends AbstractHibernateRule {

    QueryCacheRegionFactoryRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-010",
                        "Query caching requires effective region support",
                        HibernateCategory.CONFIGURATION,
                        "HIGH",
                        "Checks the observed query-cache flag against the selected region factory. Entity"
                                + " second-level-cache eligibility is a separate concern and explicit factory property"
                                + " absence is not a failure.",
                        "Provide a supported query-cache region service or disable query caching; measure cacheable"
                                + " query use and entity caching independently.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#caching-query"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()) {
            if (!context.required(context.factorySettings().queryCache(), HibernateEvidenceGap.FACTORY_SETTING))
                return pass();
            if (context.factorySettings().regionFactory() == HibernateFactorySettings.RegionFactory.UNKNOWN) {
                context.missingEvidence(HibernateEvidenceGap.CACHE_STRATEGY);
                return skipped("Effective query-cache region support is unknown.");
            }
            return context.factorySettings().regionFactory() == HibernateFactorySettings.RegionFactory.NONE
                    ? settingViolation(
                            context,
                            "hibernate.cache.use_query_cache",
                            "Query caching is enabled but the selected region factory provides no caching.")
                    : pass();
        }
        if (!context.isPropertyTrue(
                "spring.jpa.properties.hibernate.cache.use_query_cache", "hibernate.cache.use_query_cache")) {
            return pass();
        }
        String regionFactory = context.firstProperty(
                "spring.jpa.properties.hibernate.cache.region.factory_class", "hibernate.cache.region.factory_class");
        boolean secondLevelCacheDisabled = context.isPropertyFalse(
                "spring.jpa.properties.hibernate.cache.use_second_level_cache",
                "hibernate.cache.use_second_level_cache");
        if (regionFactory == null || secondLevelCacheDisabled) {
            return settingViolation(
                    context,
                    "hibernate.cache.use_query_cache",
                    "Query cache is enabled without an effective second-level cache region factory.");
        }
        return pass();
    }
}

final class RiskyDdlAutoRule extends AbstractHibernateRule {

    RiskyDdlAutoRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-002",
                        "Schema generation should not mutate non-test databases",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Reviews the unit's normalized database action: drop and drop-and-create are destructive;"
                                + " create-only and update may change schema objects without guaranteeing deletion.",
                        "Use versioned migrations for shared databases and reserve ddl-auto=create/create-drop/update"
                                + " for disposable test environments.",
                        "https://docs.spring.io/spring-boot/reference/data/sql.html#data.sql.jpa-and-spring-data.creating-and-dropping"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        context.evidence().markApplicable(!context.entities().isEmpty());
        String ddlAuto = context.observed()
                ? null
                : context.firstProperty(
                        "spring.jpa.hibernate.ddl-auto",
                        "spring.jpa.properties.hibernate.hbm2ddl.auto",
                        "hibernate.hbm2ddl.auto");
        HibernateFactorySettings.SchemaAction action = context.observed()
                ? context.factorySettings().schemaAction()
                : HibernateFactorySettings.SchemaAction.hibernate(ddlAuto);
        if (action == HibernateFactorySettings.SchemaAction.UNKNOWN) {
            context.missingEvidence(HibernateEvidenceGap.FACTORY_SETTING);
            return skipped("Effective database schema action is unknown.");
        }
        if (action == HibernateFactorySettings.SchemaAction.NONE) return pass();
        ddlAuto = action.name();
        String[] profiles = context.activeProfiles().toArray(new String[0]);
        boolean creates = action == HibernateFactorySettings.SchemaAction.DROP
                || action == HibernateFactorySettings.SchemaAction.DROP_AND_CREATE;
        // Highest-risk profile wins: a production-like profile is dangerous even if a test/dev profile is also active.
        if (context.isProductionProfileActive()) {
            String severity = creates ? HibernateRuleSupport.CRITICAL : HibernateRuleSupport.HIGH;
            return settingViolation(
                    context,
                    severity,
                    "hibernate.hbm2ddl.auto",
                    "ddl-auto is set to " + ddlAuto
                            + " while a production-like profile is active, so application startup can "
                            + (creates ? "drop schema objects" : "change schema objects without a guaranteed drop")
                            + ".");
        }
        if (hasTestProfile(profiles)) {
            return pass();
        }
        if (isDisposableProfile(profiles)) {
            return settingViolation(
                    context,
                    HibernateRuleSupport.INFO,
                    "hibernate.hbm2ddl.auto",
                    "ddl-auto is set to " + ddlAuto
                            + " under a dev/local profile; this is fine for a disposable database but must not reach"
                            + " shared or production environments.");
        }
        return settingViolation(
                context,
                HibernateRuleSupport.MEDIUM,
                "hibernate.hbm2ddl.auto",
                "ddl-auto is set to " + ddlAuto
                        + " with no profile pinning it to a disposable database; use versioned migrations for any"
                        + " shared database.");
    }

    private boolean hasTestProfile(String[] profiles) {
        for (String profile : profiles) {
            String normalized = profile.toLowerCase(Locale.ROOT);
            if (normalized.equals("test") || normalized.startsWith("test-") || normalized.endsWith("-test")) {
                return true;
            }
        }
        return false;
    }

    private boolean isDisposableProfile(String[] profiles) {
        for (String profile : profiles) {
            String normalized = profile.toLowerCase(Locale.ROOT);
            if (normalized.equals("dev")
                    || normalized.equals("local")
                    || normalized.startsWith("dev-")
                    || normalized.endsWith("-dev")
                    || normalized.startsWith("local-")
                    || normalized.endsWith("-local")) {
                return true;
            }
        }
        return false;
    }
}

final class EqualsHashCodePairRule extends AbstractHibernateRule {

    EqualsHashCodePairRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-001",
                        "Entities should override equals and hashCode consistently",
                        HibernateCategory.ENTITY_DESIGN,
                        "INFO",
                        "Detects entities that override equals without hashCode, or hashCode without equals.",
                        "Implement equals and hashCode as a pair, and review generated identifier semantics before"
                                + " using entities in sets or maps.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#mapping-model-pojo-equalshashcode"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            if (entity.overridesEquals() != entity.overridesHashCode()) {
                details.add(
                        entity.name() + " overrides "
                                + (entity.overridesEquals() ? "equals but not hashCode." : "hashCode but not equals."),
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class LobLazyFetchRule extends AbstractHibernateRule {

    LobLazyFetchRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-005",
                        "Enhanced @Lob attributes should be loaded lazily",
                        HibernateCategory.FETCHING,
                        "LOW",
                        "Detects materialized @Lob attributes (for example String or byte[]) that remain eager on"
                                + " entities where Hibernate bytecode enhancement can honor @Basic(fetch=LAZY). JDBC"
                                + " Blob/Clob locators are excluded; the benefit depends on payload size and access.",
                        "On bytecode-enhanced entities, annotate infrequently accessed @Lob attributes with"
                                + " @Basic(fetch = FetchType.LAZY). Without enhancement, do not add the annotation:"
                                + " Hibernate cannot defer the column load.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#BytecodeEnhancement-lazy-loading"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        boolean postgresql = context.observed()
                && Boolean.TRUE.equals(context.factorySettings().postgresql());
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.isLob() && !isLocator(candidate))) {
                // On PostgreSQL, HIB-MAP-024 recommends removing @Lob from the same attribute instead.
                if (postgresql && PostgresLobRule.reports(attribute)) continue;
                if (attribute.isLob()
                        && !isLocator(attribute)
                        && !attribute.hasBasicLazy()
                        && context.isHibernateEnhancementEnabled(entity)) {
                    details.add(
                            attribute.description()
                                    + " is annotated with @Lob but does not declare @Basic(fetch = LAZY).",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    /** JDBC LOB locators are not materialized when the owning row is hydrated, so lazy loading adds little. */
    private static boolean isLocator(HibernateAttributeModel attribute) {
        Class<?> type = attribute.rawType();
        return type != null
                && (java.sql.Blob.class.isAssignableFrom(type) || java.sql.Clob.class.isAssignableFrom(type));
    }
}

final class LazyBasicWithoutEnhancementRule extends AbstractHibernateRule {

    LazyBasicWithoutEnhancementRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-007",
                        "Lazy basic attributes require bytecode enhancement",
                        HibernateCategory.FETCHING,
                        "MEDIUM",
                        "Detects @Basic(fetch=LAZY) attributes on entities where Hibernate bytecode enhancement is not"
                                + " available.",
                        "Enable Hibernate bytecode enhancement so lazy basic attributes can defer their columns, or"
                                + " remove the ineffective LAZY declaration.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#BytecodeEnhancement-lazy-loading"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(
                context.entities(),
                candidate -> candidate.attributes().stream().anyMatch(HibernateAttributeModel::hasBasicLazy))) {
            if (context.isHibernateEnhancementEnabled(entity)) {
                continue;
            }
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (attribute.hasBasicLazy()) {
                    details.add(
                            attribute.description()
                                    + " declares @Basic(fetch = LAZY), but the entity is not bytecode enhanced.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class CollectionFetchJoinAnnotationRule extends AbstractHibernateRule {

    CollectionFetchJoinAnnotationRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-006",
                        "Collection associations should not declare @Fetch(JOIN)",
                        HibernateCategory.FETCHING,
                        "MEDIUM",
                        "Reviews collection @Fetch(JOIN) declarations. Mapping fetch mode does not govern every JPQL"
                                + " query fetch plan and does not prove an unbounded result.",
                        "Prefer @Fetch(FetchMode.SELECT), explicit entity queries, or DTO projections, and request"
                                + " JOIN FETCH only on the specific query that needs the graph.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching-strategies"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isCollectionAssociation)) {
                if (!attribute.isCollectionAssociation()) {
                    continue;
                }
                Annotation fetch = attribute.fetchAnnotation();
                if (fetch != null && "JOIN".equals(attribute.annotationValueName(fetch, "value"))) {
                    details.add(
                            attribute.description() + " is a collection mapped with @Fetch(FetchMode.JOIN).",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class SubselectCollectionFetchRule extends AbstractHibernateRule {

    SubselectCollectionFetchRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-008",
                        "Subselect collection fetching should be reviewed",
                        HibernateCategory.FETCHING,
                        "INFO",
                        "Reviews collection @Fetch(SUBSELECT) declarations, which may initialize the role for an"
                                + " applicable owner-loading group, not every owner in the persistence context.",
                        "Use SUBSELECT only for bounded owner sets. Prefer an explicit entity query or DTO projection"
                                + " when the collection can be large or when only a subset is needed.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching-fetchmode-subselect"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isCollectionAssociation)) {
                if (!attribute.isCollectionAssociation()) {
                    continue;
                }
                Annotation fetch = attribute.fetchAnnotation();
                if (fetch != null && "SUBSELECT".equals(attribute.annotationValueName(fetch, "value"))) {
                    details.add(
                            attribute.description()
                                    + " uses @Fetch(FetchMode.SUBSELECT); verify that owner and collection"
                                    + " cardinalities stay bounded.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class GeneratedValueWithoutStrategyRule extends AbstractHibernateRule {

    GeneratedValueWithoutStrategyRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-004",
                        "Review provider-selected identifier strategies",
                        HibernateCategory.IDENTIFIERS,
                        "INFO",
                        "AUTO is a supported strategy. This review observes the declaration, not the selected"
                                + " generator, optimizer or database schema; UUID identifiers and framework-declared"
                                + " Panache identifiers are excluded.",
                        "Keep AUTO when provider selection fits the database and workload. Choose an explicit strategy"
                                + " only after reviewing the effective generator and portability requirements.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators-auto"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(),
                    candidate -> candidate.hasGeneratedValue()
                            && !HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(candidate)
                            && !candidate.isUuidType())) {
                Annotation generated = attribute.generatedValueAnnotation();
                if (generated == null) {
                    continue;
                }
                // Panache's own PanacheEntity declares "@Id @GeneratedValue public Long id" with no explicit
                // strategy; the application inherits it as-is and cannot annotate it, so it is not a real finding.
                if (HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(attribute)) {
                    continue;
                }
                // AUTO on a UUID-typed identifier resolves to Hibernate's UuidGenerator, not a sequence; that
                // case - and its own remediation - belongs exclusively to HIB-ID-005, so double-reporting the
                // same attribute here (with a rationale that is factually wrong for UUID ids) is avoided.
                if (attribute.isUuidType()) {
                    continue;
                }
                String strategy = attribute.annotationValueName(generated, "strategy");
                if (strategy == null || "AUTO".equals(strategy)) {
                    details.add(
                            attribute.description() + " uses @GeneratedValue without an explicit strategy.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class UuidIdentifierGeneratorRule extends AbstractHibernateRule {

    UuidIdentifierGeneratorRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-005",
                        "Review generated UUID strategy when index locality matters",
                        HibernateCategory.IDENTIFIERS,
                        "LOW",
                        "Detects UUID identifiers that rely on @GeneratedValue without a monotonic @UuidGenerator"
                                + " style (VERSION_7 or VERSION_6) or declare non-monotonic @UuidGenerator styles"
                                + " (AUTO, RANDOM, or TIME).",
                        "JPA-generated UUIDs are supported. Prefer @UuidGenerator(style = VERSION_7) (or VERSION_6)"
                                + " when B-tree index locality matters; AUTO, RANDOM, and RFC 4122 v1 TIME styles are"
                                + " not monotonic.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators-uuid"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.hasId() && candidate.isUuidType())) {
                if (!attribute.hasId() || !attribute.isUuidType()) {
                    continue;
                }
                if (attribute.hasUuidGenerator()) {
                    Annotation uuidGenerator = attribute.annotation("org.hibernate.annotations.UuidGenerator");
                    if (hasCustomUuidAlgorithm(uuidGenerator)) {
                        continue;
                    }
                    String style = attribute.annotationValueName(uuidGenerator, "style");
                    if (!"VERSION_7".equals(style) && !"VERSION_6".equals(style)) {
                        String effectiveStyle = style == null ? "AUTO" : style;
                        details.add(
                                attribute.description()
                                        + " uses @UuidGenerator(style = "
                                        + effectiveStyle
                                        + "), which is not monotonic; prefer VERSION_7 or VERSION_6 when index"
                                        + " locality matters.",
                                HibernateLocations.of(attribute),
                                HibernateIdentities.of(context, entity, attribute));
                    }
                } else if (attribute.hasGeneratedValue()) {
                    details.add(
                            attribute.description()
                                    + " uses a supported generated UUID without a declared Hibernate generator"
                                    + " style; effective style and index locality are not observed.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private static boolean hasCustomUuidAlgorithm(Annotation uuidGenerator) {
        if (uuidGenerator == null) {
            return false;
        }
        try {
            Object algorithm =
                    uuidGenerator.annotationType().getMethod("algorithm").invoke(uuidGenerator);
            return algorithm instanceof Class<?> type
                    && type != void.class
                    && !"org.hibernate.id.uuid.UuidValueGenerator".equals(type.getName());
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return false;
        }
    }
}

final class ElementCollectionListOrderRule extends AbstractHibernateRule {

    ElementCollectionListOrderRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-010",
                        "Review element-collection list ordering and mutation cost",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Observes @ElementCollection List without an explicit order column. Effective list"
                                + " classification and actual collection mutation SQL are not inspected.",
                        "Choose list, ordered-list or set semantics from domain requirements and measure"
                                + " representative mutations. Do not add competing ordering annotations merely to satisfy"
                                + " a check.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#collections-list"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isElementCollection)) {
                if (attribute.isElementCollection() && attribute.isListAttribute() && !attribute.hasOrderColumn()) {
                    details.add(
                            attribute.description() + " is an @ElementCollection List without @OrderColumn"
                                    + (attribute.hasOrderBy()
                                            ? " (its @OrderBy only affects read-time ordering and does not fix this)."
                                            : "."),
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class FinalEntityRule extends AbstractHibernateRule {

    FinalEntityRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-011",
                "Entity classes should not be final",
                HibernateCategory.MAPPING,
                "INFO",
                "Detects final entity classes that are not proven bytecode-enhanced. Final entities are not"
                        + " Jakarta-portable and cannot use subclass proxies for lazy to-one associations.",
                "Use non-final types when subclass proxies are needed. Verify emitted Kotlin classes: the JPA plugin"
                        + " enables no-arg and all-open together starting at 2.3.20; older versions require separate"
                        + " all-open setup. Enhancement is checked independently.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#entity"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(
                context.entities(),
                candidate -> !HibernateRuleModelSupport.isQuarkusDataRecordOrJavaRecord(candidate))) {
            if (entity.isFinalClass() && !context.isHibernateEnhancementEnabled(entity)) {
                details.add(
                        entity.name()
                                + " is declared final and is not proven bytecode-enhanced, so Hibernate cannot create"
                                + " subclass proxies for lazy to-one associations.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class StringColumnLengthRule extends AbstractHibernateRule {

    StringColumnLengthRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-013",
                "String columns should declare explicit length",
                HibernateCategory.MAPPING,
                "INFO",
                "Observes String attributes without length metadata on the inspected member. Effective schema length,"
                        + " validation, converters and XML overrides are not verified.",
                "Review domain constraints and actual schema ownership before specifying column length; an annotation"
                        + " is not application validation.",
                "https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2.html#a14330"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(),
                    candidate -> candidate.isStringType() && !candidate.hasId() && !candidate.isLob())) {
                if (!attribute.isStringType() || attribute.hasId() || attribute.isLob()) {
                    continue;
                }
                Annotation column = attribute.columnAnnotation();
                Integer length = column == null ? null : attribute.annotationIntValue(column, "length");
                String columnDefinition =
                        column == null ? null : attribute.annotationStringValue(column, "columnDefinition");
                if (length == null && (columnDefinition == null || columnDefinition.isBlank())) {
                    details.add(
                            attribute.description() + " is a String column without an explicit length.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class BigDecimalPrecisionRule extends AbstractHibernateRule {

    BigDecimalPrecisionRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-014",
                "BigDecimal columns should declare precision and scale",
                HibernateCategory.MAPPING,
                "LOW",
                "Detects BigDecimal attributes without @Column(precision=..., scale=...). When Hibernate generates the"
                        + " schema it then falls back to its dialect defaults (commonly numeric(38,2)), which can round"
                        + " stored values; migration-managed columns are not affected by the annotation.",
                "Review domain precision and actual schema mapping. Zero/default precision can be intentional; mapping"
                        + " annotations neither validate values nor define application rounding.",
                "https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2.html#a14330"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isBigDecimalType)) {
                if (!attribute.isBigDecimalType()) {
                    continue;
                }
                Annotation column = attribute.columnAnnotation();
                Integer precision = column == null ? null : attribute.annotationIntValue(column, "precision");
                Integer scale = column == null ? null : attribute.annotationIntValue(column, "scale");
                if (precision == null || precision == 0 || scale == null) {
                    details.add(
                            attribute.description() + " is a BigDecimal column without explicit precision and scale.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class LegacyDateTimeRule extends AbstractHibernateRule {

    LegacyDateTimeRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-015",
                        "Date/time attributes should use java.time",
                        HibernateCategory.MAPPING,
                        "LOW",
                        "Detects persistent attributes typed as java.util.Date, java.util.Calendar, or java.sql"
                                + " temporal types instead of java.time.",
                        "Choose a semantically equivalent java.time type while preserving date, instant and zone"
                                + " requirements. Not every java.time type is zone-aware; @Temporal is deprecated in"
                                + " Persistence 3.2.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#basic-temporal"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : context.targets(entity.attributes())) {
                if (attribute.isLegacyTemporalType()) {
                    details.add(
                            attribute.description() + " uses legacy temporal type "
                                    + attribute.rawType().getName() + "; prefer a java.time type.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class ManyToOneOptionalRule extends AbstractHibernateRule {

    ManyToOneOptionalRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-016",
                        "@ManyToOne should set optional=false when the join column is non-nullable",
                        HibernateCategory.MAPPING,
                        "LOW",
                        "Detects @ManyToOne associations whose @JoinColumn is non-nullable but whose mapping still"
                                + " allows optional=true (the default).",
                        "Align association optionality with the intended foreign-key nullability. This annotation"
                                + " consistency check does not establish secondary-select or proxy behavior.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#associations-many-to-one"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), candidate -> candidate.manyToOneAnnotation() != null)) {
                Annotation manyToOne = attribute.manyToOneAnnotation();
                if (manyToOne == null) {
                    continue;
                }
                Boolean optional = attribute.annotationBooleanValue(manyToOne, "optional");
                if (Boolean.FALSE.equals(optional)) {
                    continue;
                }
                Annotation joinColumn = attribute.joinColumnAnnotation();
                if (joinColumn == null) {
                    continue;
                }
                Boolean nullable = attribute.annotationBooleanValue(joinColumn, "nullable");
                if (Boolean.FALSE.equals(nullable)) {
                    details.add(
                            attribute.description()
                                    + " is @ManyToOne with @JoinColumn(nullable=false) but optional=true; set optional=false.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class PublicPersistentFieldRule extends AbstractHibernateRule {

    PublicPersistentFieldRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-005",
                        "Persistent fields should not be public",
                        HibernateCategory.ENTITY_DESIGN,
                        "LOW",
                        "Reviews public mapped fields as an encapsulation choice, not proof of broken dirty checking."
                                + " Verified Panache transformations and Kotlin accessor-backed fields are excluded.",
                        "Prefer controlled access where it protects invariants; preserve framework-supported field"
                                + " access and verify actual enhancement behavior.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#entity-pojo-accessors"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()
                ? context.applicationFacts().panacheEnhancementVerified()
                : HibernateRuleModelSupport.isPanacheFieldAccessRewriteActive()) {
            return pass();
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            if (HibernateRuleModelSupport.isQuarkusDataEntity(entity)
                    && (!context.observed() || context.isHibernateEnhancementEnabled(entity))) {
                continue;
            }
            for (HibernateAttributeModel attribute : context.targets(
                    entity.attributes(), candidate -> candidate.fieldMember() && !candidate.isTransient())) {
                // fieldMember (not the "()"-suffixed name heuristic) is what actually distinguishes field
                // access from property (getter) access; property-access entities resolve their attributes
                // from a public getter Method, which is fully JPA/Hibernate-instrumented and not a finding.
                if (attribute.publicMember()
                        && attribute.fieldMember()
                        && !attribute.isTransient()
                        && !HibernateRuleModelSupport.isFrameworkDeclaredPanacheIdentifier(attribute)
                        && !isKotlinPropertyBackingField(entity, attribute)) {
                    details.add(
                            attribute.description() + " is exposed as a public field.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    /**
     * Whether this attribute is the backing field of a Kotlin property, which the compiler must leave
     * public even though the author declared no public field.
     *
     * <p>A {@code lateinit var} is reached through its generated accessors from every language that
     * consumes it, so Hibernate's instrumentation is intact and there is nothing here to encapsulate.
     * A field the author did expose, written {@code @JvmField var}, has no accessors and stays reported.
     */
    private static boolean isKotlinPropertyBackingField(
            HibernateEntityModel entity, HibernateAttributeModel attribute) {
        String memberName = attribute.javaMemberName() != null ? attribute.javaMemberName() : attribute.name();
        return KotlinReflection.isAccessorBackedProperty(declaringClass(entity, attribute), memberName);
    }

    /**
     * The class that declares this attribute, found by walking the entity hierarchy or loading the declaring
     * embeddable class from the entity's class loader. Null when the model carries no Java type, as hand-built
     * models in tests do.
     */
    private static Class<?> declaringClass(HibernateEntityModel entity, HibernateAttributeModel attribute) {
        if (entity.javaType() == null) {
            return null;
        }
        for (Class<?> current = entity.javaType(); current != null && current != Object.class; ) {
            if (current.getName().equals(attribute.entityName())) {
                return current;
            }
            current = current.getSuperclass();
        }
        try {
            return Class.forName(
                    attribute.entityName(), false, entity.javaType().getClassLoader());
        } catch (ClassNotFoundException | LinkageError ex) {
            return null;
        }
    }
}

final class ModifyingClearAutomaticallyRule extends AbstractHibernateRule {

    ModifyingClearAutomaticallyRule() {
        super(new HibernateRuleDefinition(
                "HIB-QUERY-001",
                "@Modifying bulk queries should clear stale persistence context",
                HibernateCategory.QUERY,
                "INFO",
                "Detects Spring Data @Modifying queries that do not set clearAutomatically, so the persistence context"
                        + " can hold stale entities after the bulk update or delete. flushAutomatically synchronizes"
                        + " pending changes before the query but does not clear those stale entities afterward.",
                "Review flush/clear boundaries or isolate bulk work in its own persistence context. Clearing can"
                        + " discard unflushed state; automatic flags are not universally required.",
                "https://docs.spring.io/spring-data/jpa/reference/jpa/query-methods.html#jpa.modifying-queries"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (!method.modifying()
                        || !HibernateQueryShape.bulk(method.query())
                        || context.observed()
                                && (!method.evidence().verifiedQueryMethod()
                                        || method.evidence().queryRewriter())) {
                    continue;
                }
                context.evidence().markApplicable(true);
                if (!method.modifyingClearsAutomatically()) {
                    String flushDetail = method.modifyingFlushesAutomatically()
                            ? " flushAutomatically=true does not clear stale managed entities."
                            : "";
                    details.add(
                            method.description() + " is @Modifying without clearAutomatically." + flushDetail,
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }
}

final class StreamReturningMethodRule extends AbstractHibernateRule {

    StreamReturningMethodRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-002",
                        "Review streaming query resource lifetime",
                        HibernateCategory.QUERY,
                        "INFO",
                        "Detects Spring Data repository methods that return java.util.stream.Stream. They keep the"
                                + " underlying JDBC cursor open and must run inside an open transaction with the caller"
                                + " closing the stream.",
                        "Keep the required transaction open while consuming and closing streams, usually with"
                                + " try-with-resources. Read-only is optional; this declaration does not prove caller"
                                + " misuse.",
                        "https://docs.spring.io/spring-data/jpa/reference/repositories/query-methods-details.html#repositories.query-streaming"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : context.targets(
                    repository.methods(),
                    candidate -> !context.observed() || candidate.evidence().verifiedQueryMethod())) {
                if (method.returnsStream()
                        && (!context.observed() || method.evidence().verifiedQueryMethod())) {
                    details.add(
                            method.description() + " returns Stream; confirm callers run it inside a transaction.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }
}

final class NativePagedQueryCountRule extends AbstractHibernateRule {

    NativePagedQueryCountRule() {
        super(new HibernateRuleDefinition(
                "HIB-QUERY-003",
                "Native Page queries should review count derivation",
                HibernateCategory.QUERY,
                "INFO",
                "Detects native @Query methods returning Page without an explicit countQuery. Spring Data can derive"
                        + " counts for some simple native SQL, but complex queries may require an explicit count query or"
                        + " JSqlParser.",
                "Review the generated count query. Add countQuery=... when Spring Data cannot derive a correct count,"
                        + " especially for complex native SQL.",
                "https://docs.spring.io/spring-data/jpa/reference/jpa/query-methods.html#jpa.query-methods.at-query"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (!method.nativeQuery()
                        || !method.hasQuery()
                        || method.evidence().namedQuery()
                        || method.evidence().queryRewriter()) {
                    continue;
                }
                if (!method.returnsPage()) {
                    continue;
                }
                context.evidence().markApplicable(true);
                if (!method.hasCountQuery()) {
                    details.add(
                            method.description() + " is a native paged @Query without countQuery.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }
}

final class DerivedDeleteByQueryRule extends AbstractHibernateRule {

    DerivedDeleteByQueryRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-004",
                        "Derived deleteBy methods load entities before deletion",
                        HibernateCategory.QUERY,
                        "MEDIUM",
                        "Detects derived deleteBy.../removeBy... repository methods. Spring Data implements them by selecting"
                                + " matching entities first and then deleting them one by one, which is expensive on large result"
                                + " sets.",
                        "Review cardinality before replacing entity-by-entity deletion. Bulk queries change lifecycle"
                                + " callbacks and cascade semantics and require deliberate persistence-context handling.",
                        "https://docs.spring.io/spring-data/jpa/reference/jpa/query-methods.html#jpa.modifying-queries.derived-delete"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (method.isDerivedDeleteMethod() && !method.hasQuery()) {
                    context.evidence().markApplicable(true);
                    if (HibernateRuleModelSupport.isSingleRowKeyDelete(context, repository, method)) {
                        continue;
                    }
                    if (context.observed() && !method.evidence().derivedQueryVerified()) {
                        context.missingEvidence(HibernateEvidenceGap.DERIVED_QUERY, method);
                        continue;
                    }
                    details.add(
                            method.description()
                                    + " is a derived delete query; consider an explicit @Modifying bulk delete.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }
}

final class BulkUpdateVersionRule extends AbstractHibernateRule {

    BulkUpdateVersionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-008",
                        "Bulk updates leave @Version unchanged",
                        HibernateCategory.QUERY,
                        "MEDIUM",
                        "Detects JPQL/HQL bulk UPDATE queries targeting versioned entities that neither use UPDATE VERSIONED"
                                + " nor use a recognized explicit version assignment. Bulk updates leave the database version"
                                + " unchanged by default.",
                        "Review whether this operation should invalidate previously loaded entity versions. Where appropriate,"
                                + " use ordinary managed-entity updates, Hibernate's update versioned syntax, or explicitly maintain"
                                + " the version with a numeric increment, a type-compatible CURRENT_TIMESTAMP assignment, or a"
                                + " fresh version parameter. Parameter values, type compatibility, and actual version changes"
                                + " are not verified.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#batch-bulk-hql-update-delete"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (!method.modifying()
                        || method.nativeQuery()
                        || !HibernateQueryShape.isUpdate(method.query())
                        || context.observed()
                                && (!method.evidence().verifiedQueryMethod()
                                        || method.evidence().queryRewriter())) {
                    continue;
                }
                HibernateQueryShape.UpdateTarget target = HibernateQueryShape.resolveUpdateTarget(context, method);
                if (target == null) {
                    continue;
                }
                HibernateEntityModel entity = target.entity();
                if (!entity.hasVersionAttribute()) {
                    continue;
                }
                context.evidence().markApplicable(true);
                if (target.versioned()) {
                    continue;
                }
                HibernateAttributeModel versionAttr = entity.attributes().stream()
                        .filter(HibernateAttributeModel::hasVersion)
                        .findFirst()
                        .orElse(null);
                if (versionAttr != null
                        && (HibernateQueryShape.maintainsVersion(
                                        target.query(), target.alias(), versionAttr.propertyName())
                                || HibernateQueryShape.maintainsVersion(
                                        target.query(), target.alias(), versionAttr.name()))) {
                    continue;
                }
                details.add(
                        method.description() + " performs a bulk UPDATE on versioned entity " + entity.name()
                                + " without advancing its version attribute.",
                        HibernateLocations.of(method),
                        HibernateIdentities.of(context, repository, method));
            }
        }
        return violation(context, details);
    }
}

final class SqlLoggingInProductionRule extends AbstractHibernateRule {

    @Override
    public boolean applicationWide() {
        return true;
    }

    SqlLoggingInProductionRule() {
        super(new HibernateRuleDefinition(
                "HIB-CONFIG-012",
                "SQL logging should be off when a production profile is active",
                HibernateCategory.CONFIGURATION,
                "MEDIUM",
                "Detects show-sql or DEBUG/TRACE logging for Hibernate SQL categories while a production-like"
                        + " profile (prod, production, staging) is active.",
                "Review statement logging exposure in production-like profiles; performance cost depends"
                        + " on workload and logging configuration and is not measured here.",
                "https://docs.spring.io/spring-boot/reference/features/logging.html"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        if (context.observed()
                ? context.required(
                        context.applicationFacts().sqlLoggerEnabled(), HibernateEvidenceGap.APPLICATION_SETTING)
                : context.isSqlLoggingEnabled()) {
            return settingViolation(
                    context, "hibernate.show_sql", "SQL logging is enabled while a production profile is active.");
        }
        return pass();
    }
}

final class JdbcTimeZoneRule extends AbstractHibernateRule {

    JdbcTimeZoneRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-013",
                        "Review applicable JDBC temporal binding",
                        HibernateCategory.CONFIGURATION,
                        "LOW",
                        "Reviews a known absent JDBC time-zone setting only when timestamp or time mappings that"
                                + " Hibernate binds through a JDBC Calendar exist (LocalDateTime, LocalTime, OffsetTime,"
                                + " java.util.Date, Calendar). Instant, LocalDate and zoned/offset date-times are"
                                + " excluded; driver and converter semantics remain unobserved.",
                        "Choose time-zone handling consistent with the mapped temporal types and database; do not"
                                + " prescribe UTC without reviewing application semantics.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.jdbc.time_zone"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.entities().stream()
                .flatMap(entity -> entity.attributes().stream())
                .noneMatch(attribute -> isZoneSensitive(attribute.rawType()))) {
            return skipped("No temporal mappings bound through the JDBC time zone were observed.");
        }
        String value =
                context.firstProperty("spring.jpa.properties.hibernate.jdbc.time_zone", "hibernate.jdbc.time_zone");
        if (value == null || value.isBlank()) {
            return settingViolation(context, "hibernate.jdbc.time_zone", "hibernate.jdbc.time_zone is not configured.");
        }
        return pass();
    }

    /**
     * Types whose default JDBC binding uses the JVM zone unless hibernate.jdbc.time_zone supplies a Calendar.
     * Instant binds as UTC, and LocalDate and zoned or offset date-times do not use that Calendar.
     */
    private static boolean isZoneSensitive(Class<?> type) {
        if (type == null) return false;
        if (type == java.time.LocalDateTime.class
                || type == java.time.LocalTime.class
                || type == java.time.OffsetTime.class
                || java.util.Calendar.class.isAssignableFrom(type)) return true;
        return java.util.Date.class.isAssignableFrom(type) && !java.sql.Date.class.isAssignableFrom(type);
    }
}

final class HibernateBuiltinPoolRule extends AbstractHibernateRule {

    HibernateBuiltinPoolRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-014",
                        "Hibernate's built-in connection pool should not be used",
                        HibernateCategory.CONFIGURATION,
                        "HIGH",
                        "Checks the selected connection provider, not pool_size property presence, for Hibernate's"
                                + " built-in testing pool.",
                        "Use a managed, monitored connection pool for shared workloads; stale pool_size properties do"
                                + " not establish which provider is active.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#database-connectionprovider"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        context.evidence().markApplicable(!context.entities().isEmpty());
        if (!context.observed()
                || context.factorySettings().connectionProvider()
                        == HibernateFactorySettings.ConnectionProvider.UNKNOWN) {
            context.missingEvidence(HibernateEvidenceGap.CONNECTION_PROVIDER);
            return skipped("Selected connection provider is unknown; pool_size does not establish activation.");
        }
        if (context.factorySettings().connectionProvider() == HibernateFactorySettings.ConnectionProvider.BUILT_IN)
            return settingViolation(
                    context,
                    "hibernate.connection.provider_class",
                    "The selected provider is Hibernate's built-in connection pool; use a managed pool for"
                            + " shared workloads.");
        return pass();
    }
}

final class DeferDatasourceInitializationRule extends AbstractHibernateRule {

    @Override
    public boolean applicationWide() {
        return true;
    }

    DeferDatasourceInitializationRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-015",
                        "Deferred script initialization should have an intentional order",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects spring.jpa.defer-datasource-initialization=true, which moves script-based datasource"
                                + " initialization until after JPA initialization.",
                        "Verify that script-based initialization has the intended owner and order. This setting is valid with"
                                + " schema validation or externally managed schemas when scripts intentionally seed an existing"
                                + " schema.",
                        "https://docs.spring.io/spring-boot/how-to/data-initialization.html#howto.data-initialization.using-basic-sql-scripts"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.isPropertyTrue("spring.jpa.defer-datasource-initialization")) {
            return pass();
        }
        String detail = "spring.jpa.defer-datasource-initialization=true defers script-based datasource initialization"
                + " until after JPA initialization"
                + "."
                + " Verify that this ordering is intentional.";
        return settingViolation(
                context, HibernateRuleSupport.INFO, "spring.jpa.defer-datasource-initialization", detail);
    }
}

final class CacheAssociationCoverageRule extends AbstractHibernateRule {

    CacheAssociationCoverageRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CACHE-001",
                        "Cached entity association coverage should be reviewed",
                        HibernateCategory.CACHING,
                        "INFO",
                        "Detects cached entities whose associations target uncached entities. Association coverage is"
                                + " a workload-specific second-level-cache optimization, not a correctness requirement.",
                        "Measure cache hit rates and access patterns before caching associated entities or collection"
                                + " roles. Leave mutable or low-hit targets uncached when that better fits the workload.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#caching-entity"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()
                && !context.required(
                        context.factorySettings().secondLevelCache(), HibernateEvidenceGap.FACTORY_SETTING))
            return skipped("Unit second-level cache is disabled.");
        if (context.entities().isEmpty()) {
            return pass();
        }
        Map<String, HibernateEntityModel> byJavaType = HibernateRuleModelSupport.entitiesByJavaType(context.entities());
        context.evidence().markApplicable(false);
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            if (!entity.isJpaCacheable() && !entity.hasHibernateCacheAnnotation()) {
                continue;
            }
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isAssociation)) {
                if (!attribute.isAssociation()) {
                    continue;
                }
                Class<?> targetType = HibernateRuleModelSupport.associationTargetType(attribute);
                if (targetType == null) {
                    continue;
                }
                HibernateEntityModel target = byJavaType.get(targetType.getName());
                if (target == null) {
                    continue;
                }
                if (!target.isJpaCacheable() && !target.hasHibernateCacheAnnotation()) {
                    details.add(
                            attribute.description() + " references uncached entity " + target.name() + ".",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class ReadOnlyCacheOnWritableEntityRule extends AbstractHibernateRule {

    ReadOnlyCacheOnWritableEntityRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CACHE-002",
                        "READ_ONLY cache strategy on writable entities is unsafe",
                        HibernateCategory.CACHING,
                        "MEDIUM",
                        "Reviews READ_ONLY cache declarations with update-related annotations only while unit caching"
                                + " is enabled. @Immutable versioned entities are exempt; actual writes are not observed.",
                        "Confirm intended mutability and provider behavior before choosing a strategy. Cache"
                                + " strategies do not automatically detect external database writers.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#caching-mappings"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()
                && !context.required(
                        context.factorySettings().secondLevelCache(), HibernateEvidenceGap.FACTORY_SETTING))
            return skipped("Unit second-level cache is disabled.");
        AdvisorFindings details = new AdvisorFindings();
        context.evidence().markApplicable(false);
        for (HibernateEntityModel entity :
                context.targets(context.entities(), candidate -> candidate.hibernateCacheUsageName() != null)) {
            String usage = entity.hibernateCacheUsageName();
            if (!"READ_ONLY".equals(usage) || entity.isImmutable()) {
                continue;
            }
            if (entity.hasVersionAttribute() || entity.hasDynamicUpdate()) {
                details.add(
                        entity.name()
                                + " uses @Cache(usage=READ_ONLY) but appears to be writable (@Version or"
                                + " @DynamicUpdate present).",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class ImmutableEntityCacheStrategyRule extends AbstractHibernateRule {

    ImmutableEntityCacheStrategyRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CACHE-003",
                        "Immutable cached entities should use READ_ONLY",
                        HibernateCategory.CACHING,
                        "INFO",
                        "Detects @Immutable entities using a mutable second-level cache concurrency strategy.",
                        "Consider READ_ONLY when it simplifies intentionally immutable cached data; do not remove"
                                + " @Immutable solely to satisfy an advisory.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#caching-mappings"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()
                && !context.required(
                        context.factorySettings().secondLevelCache(), HibernateEvidenceGap.FACTORY_SETTING))
            return skipped("Unit second-level cache is disabled.");
        AdvisorFindings details = new AdvisorFindings();
        context.evidence().markApplicable(false);
        for (HibernateEntityModel entity : context.targets(
                context.entities(),
                candidate -> candidate.isImmutable() && candidate.hibernateCacheUsageName() != null)) {
            String usage = entity.hibernateCacheUsageName();
            if (entity.isImmutable() && usage != null && !"READ_ONLY".equals(usage) && !"NONE".equals(usage)) {
                details.add(
                        entity.name() + " is @Immutable but uses @Cache(usage=" + usage + ").",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class FailOnPaginationOverCollectionFetchRule extends AbstractHibernateRule {

    FailOnPaginationOverCollectionFetchRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-016",
                        "Fail on pagination over collection fetch",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Reviews the unit's fail-fast guard for limited queries that fetch-join a collection and would"
                                + " otherwise be limited in memory. HIB-FETCH-003 owns the individual repository queries;"
                                + " an explicit Hibernate 7.4 limitInMemory hint bypasses this guard.",
                        "Consider hibernate.query.fail_on_pagination_over_collection_fetch=true so a limited collection"
                                + " fetch that cannot be paginated in SQL fails fast instead of loading every matching row.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.query.fail_on_pagination_over_collection_fetch"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        boolean hasCollections = context.entities().stream()
                .anyMatch(entity -> !entity.collectionAttributes().isEmpty());
        context.evidence().markApplicable(hasCollections);
        if (!hasCollections) {
            return skipped("No collection associations are mapped in this persistence unit.");
        }
        if (context.isPropertyTrue(
                "spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch",
                "hibernate.query.fail_on_pagination_over_collection_fetch")) {
            return pass();
        }
        return settingViolation(
                context,
                HibernateRuleSupport.INFO,
                "hibernate.query.fail_on_pagination_over_collection_fetch",
                "The factory pagination guard is disabled, so a limited query that fetch-joins a collection and"
                        + " cannot be paginated in SQL is limited in memory with a warning instead of failing fast."
                        + " HIB-FETCH-003 reports the affected repository queries it can resolve.");
    }
}

final class FormatSqlInProductionRule extends AbstractHibernateRule {

    FormatSqlInProductionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-017",
                        "Disable SQL formatting in production",
                        HibernateCategory.CONFIGURATION,
                        "LOW",
                        "Detects hibernate.format_sql=true while SQL logging is enabled in a production profile.",
                        "Disable hibernate.format_sql when verbose SQL logging is enabled in production to avoid"
                                + " formatting every logged statement.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.format_sql"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        if (context.isPropertyTrue("spring.jpa.properties.hibernate.format_sql", "hibernate.format_sql")
                && context.isStatementLoggingEnabled()) {
            return settingViolation(
                    context,
                    "hibernate.format_sql",
                    "hibernate.format_sql and SQL logging are enabled while a production profile is active.");
        }
        return pass();
    }
}

final class BindParameterLoggingInProductionRule extends AbstractHibernateRule {

    @Override
    public boolean applicationWide() {
        return true;
    }

    BindParameterLoggingInProductionRule() {
        super(new HibernateRuleDefinition(
                "HIB-CONFIG-018",
                "JDBC value logging should be off in production",
                HibernateCategory.CONFIGURATION,
                "HIGH",
                "Detects effective TRACE logging for org.hibernate.orm.jdbc.bind or org.hibernate.orm.jdbc.extract"
                        + " while a production-like profile is active. These categories can log bound parameter"
                        + " values or extracted result values, exposing sensitive data in application logs."
                        + " Logger state establishes the exposure risk, not whether a value was actually logged.",
                "Keep bind-parameter and result-value logging off in production; only enable it temporarily,"
                        + " in a non-production environment, while diagnosing a specific issue.",
                "https://quarkus.io/guides/hibernate-orm"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!context.isProductionProfileActive()) {
            return pass();
        }
        context.evidence().markApplicableIf(!context.entities().isEmpty());
        Boolean bind = context.observed()
                ? context.applicationFacts().bindLoggerEnabled()
                : Boolean.valueOf(context.isBindParameterLoggingEnabled());
        Boolean extract = context.observed() ? context.applicationFacts().extractLoggerEnabled() : null;
        AdvisorFindings findings = new AdvisorFindings();
        if (bind == null) {
            context.missingEvidence(HibernateEvidenceGap.APPLICATION_SETTING, "org.hibernate.orm.jdbc.bind");
        } else if (bind) {
            findings.add(
                    "Bind-parameter logging is enabled at TRACE while a production profile is active.",
                    null,
                    HibernateIdentities.setting(context, "hibernate.type.descriptor.sql.BasicBinder"));
        }
        if (extract == null) {
            context.missingEvidence(HibernateEvidenceGap.APPLICATION_SETTING, "org.hibernate.orm.jdbc.extract");
        } else if (extract) {
            findings.add(
                    "Result-value logging is enabled at TRACE while a production profile is active.",
                    null,
                    HibernateIdentities.setting(context, "org.hibernate.orm.jdbc.extract"));
        }
        return violation(context, findings);
    }
}

final class SqlCommentsRule extends AbstractHibernateRule {

    SqlCommentsRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-019",
                        "SQL comments should be enabled intentionally",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Reviews enabled SQL comments as an observability trade-off. Stable comments need not increase"
                                + " statement-cache cardinality; actual text variability is not observed.",
                        "Retain SQL comments when their observability benefit justifies any measured overhead. Stable"
                                + " comments do not necessarily increase statement-cache cardinality.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#settings-hibernate.use_sql_comments"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.isPropertyTrue("spring.jpa.properties.hibernate.use_sql_comments", "hibernate.use_sql_comments")) {
            return settingViolation(
                    context,
                    "hibernate.use_sql_comments",
                    "hibernate.use_sql_comments is enabled; confirm that statement-cache efficiency and"
                            + " network overhead are acceptable.");
        }
        return pass();
    }
}

final class OracleJdbcFetchSizeRule extends AbstractHibernateRule {

    OracleJdbcFetchSizeRule() {
        super(new HibernateRuleDefinition(
                "HIB-CONFIG-020",
                "Oracle JDBC fetch size should exceed the driver default",
                HibernateCategory.CONFIGURATION,
                "INFO",
                "Detects Oracle-backed persistence units that leave hibernate.jdbc.fetch_size unset or at 10 or less.",
                "For result sets that commonly exceed ten rows, set and measure a bounded hibernate.jdbc.fetch_size"
                        + " above Oracle's default of 10; keep the driver default when queries are consistently small.",
                "https://vladmihalcea.com/resultset-statement-fetching-with-jdbc-and-hibernate/"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (!isOracle(context)) {
            return skipped("The persistence unit is not known to use Oracle.");
        }
        Integer fetchSize = context.firstIntegerProperty(
                "spring.jpa.properties.hibernate.jdbc.fetch_size", "hibernate.jdbc.fetch_size");
        if (fetchSize != null && fetchSize > 10) {
            return pass();
        }
        String configured = fetchSize == null || fetchSize <= 0 ? "not configured" : "set to " + fetchSize;
        return settingViolation(
                context,
                "hibernate.jdbc.fetch_size",
                "Oracle was detected and hibernate.jdbc.fetch_size is " + configured
                        + "; the Oracle JDBC driver defaults to fetching 10 rows per roundtrip.");
    }

    private boolean isOracle(HibernateContext context) {
        if (context.observed())
            return context.required(context.factorySettings().oracle(), HibernateEvidenceGap.FACTORY_SETTING);
        String databaseKind = context.firstProperty("quarkus.datasource.db-kind", "spring.jpa.database");
        if ("oracle".equalsIgnoreCase(databaseKind)) {
            return true;
        }
        String url = context.firstProperty(
                "spring.datasource.url", "jakarta.persistence.jdbc.url", "hibernate.connection.url");
        if (url != null && url.toLowerCase(Locale.ROOT).startsWith("jdbc:oracle:")) {
            return true;
        }
        String driver = context.firstProperty(
                "spring.datasource.driver-class-name",
                "jakarta.persistence.jdbc.driver",
                "hibernate.connection.driver_class");
        if (driver != null && driver.toLowerCase(Locale.ROOT).startsWith("oracle.jdbc.")) {
            return true;
        }
        String dialect = context.firstProperty("spring.jpa.database-platform", "hibernate.dialect");
        return dialect != null && dialect.toLowerCase(Locale.ROOT).startsWith("org.hibernate.dialect.oracle");
    }
}

final class ExplicitStandardDialectRule extends AbstractHibernateRule {

    ExplicitStandardDialectRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CONFIG-022",
                        "Unnecessary explicit standard hibernate.dialect configuration",
                        HibernateCategory.CONFIGURATION,
                        "INFO",
                        "Detects explicit built-in org.hibernate.dialect.* settings (hibernate.dialect or"
                                + " spring.jpa.database-platform) when JDBC metadata access on boot is enabled.",
                        "Remove explicit hibernate.dialect / spring.jpa.database-platform settings for built-in"
                                + " org.hibernate.dialect.* dialects so Hibernate 6/7 can resolve the dialect and live"
                                + " database version automatically; keep an explicit dialect only when"
                                + " hibernate.boot.allow_jdbc_metadata_access=false (or offline schema tooling) disables"
                                + " startup JDBC metadata access, or when using a custom/community dialect.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#database-dialect"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed()) {
            boolean unnecessary = context.required(
                    context.factorySettings().explicitStandardDialect(), HibernateEvidenceGap.FACTORY_SETTING);
            if (unnecessary) {
                return settingViolation(
                        context,
                        "hibernate.dialect",
                        "An explicit built-in org.hibernate.dialect.* configuration was detected while JDBC metadata"
                                + " access is enabled; hardcoding a standard dialect can blind Hibernate to live"
                                + " database version capabilities.");
            }
            return pass();
        }
        String metadataAccess = context.firstProperty(
                "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access",
                "hibernate.boot.allow_jdbc_metadata_access",
                "spring.jpa.properties.hibernate.temp.use_jdbc_metadata_defaults",
                "hibernate.temp.use_jdbc_metadata_defaults");
        if (HibernateRuleModelSupport.isMetadataAccessDisabled(metadataAccess)) {
            return skipped("JDBC metadata access on boot is disabled, so an explicit dialect is required.");
        }
        String dialect = context.firstProperty(
                "spring.jpa.database-platform",
                "spring.jpa.properties.hibernate.dialect",
                "hibernate.dialect",
                "jakarta.persistence.jdbc.dialect");
        if (HibernateRuleModelSupport.isBuiltInHibernateDialect(dialect)) {
            return settingViolation(
                    context,
                    "hibernate.dialect",
                    "Explicit standard dialect " + dialect.trim()
                            + " is configured while JDBC metadata access is enabled; hardcoding a standard dialect can"
                            + " blind Hibernate to live database version capabilities.");
        }
        return pass();
    }
}

final class NonOwningOneToOneEnhancementRule extends AbstractHibernateRule {

    NonOwningOneToOneEnhancementRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-018",
                        "Review lazy inverse @OneToOne without enhancement",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Detects declared lazy inverse one-to-one associations with known absence of enhancement;"
                                + " secondary-load behavior depends on the mapping and query plan.",
                        "Enable bytecode enhancement, or replace the bidirectional @OneToOne with a shared primary key"
                                + " (@MapsId) and a unidirectional mapping.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#BytecodeEnhancement-lazy-loading"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(
                context.entities(),
                candidate -> candidate.attributes().stream()
                        .anyMatch(attribute -> attribute.oneToOneAnnotation() != null))) {
            if (context.isHibernateEnhancementEnabled(entity)) {
                continue;
            }
            for (HibernateAttributeModel attribute : entity.attributes()) {
                java.lang.annotation.Annotation oneToOne = attribute.oneToOneAnnotation();
                if (oneToOne == null) {
                    continue;
                }
                String mappedBy = attribute.annotationStringValue(oneToOne, "mappedBy");
                if (mappedBy != null
                        && !mappedBy.isBlank()
                        && "LAZY".equals(HibernateRuleModelSupport.declaredFetchType(context, attribute))) {
                    // A mandatory inverse side whose owner shares the primary key can be proxied without enhancement.
                    if (Boolean.FALSE.equals(attribute.annotationBooleanValue(oneToOne, "optional"))
                            && HibernateRuleModelSupport.owningSideSharesPrimaryKey(attribute, oneToOne, mappedBy)) {
                        continue;
                    }
                    details.add(
                            attribute.description()
                                    + " is a non-owning @OneToOne but bytecode enhancement is disabled.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class PrimitiveIdentifierOrVersionRule extends AbstractHibernateRule {

    PrimitiveIdentifierOrVersionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-006",
                        "Review primitive-version newness semantics",
                        HibernateCategory.ENTITY_DESIGN,
                        "INFO",
                        "Primitive identifiers and versions are legal. For verified standard Spring Data JPA"
                                + " repositories, a primitive version cannot serve as the nullable-version newness"
                                + " signal.",
                        "Review the repository's actual save/persist/merge policy when nullable version detection is"
                                + " needed. Do not replace valid primitive IDs merely to satisfy a generic Hibernate"
                                + " warning.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#entity-pojo-identifier"));
    }

    // Optional Jakarta Persistence type: compare by class name instead of hard-referencing a class that may be
    // absent at runtime.
    @SuppressWarnings("java:S1872")
    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            if (HibernateRuleModelSupport.implementsPersistable(entity.javaType())) continue;
            boolean applicable = context.repositories().stream()
                    .anyMatch(repository -> entity.javaType().equals(repository.domainType())
                            && (!context.observed() || repository.standardJpaNewness()));
            if (context.observed()
                    && !applicable
                    && context.repositories().stream()
                            .anyMatch(repository -> entity.javaType().equals(repository.domainType())))
                context.missingEvidence(HibernateEvidenceGap.REPOSITORY_NEWNESS, entity.name());
            if (!applicable) continue;
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::hasVersion)) {
                if (attribute.hasVersion() && attribute.rawType().isPrimitive()) {
                    details.add(
                            attribute.description() + " uses primitive "
                                    + attribute.rawType().getName()
                                    + "; standard Spring Data JPA newness falls back to identifier inspection.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class AssignedIdPersistableRule extends AbstractHibernateRule {

    AssignedIdPersistableRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-007",
                        "Review assigned-ID Spring Data newness",
                        HibernateCategory.ENTITY_DESIGN,
                        "MEDIUM",
                        "Reviews assigned identifiers without a nullable-version or Persistable newness signal only"
                                + " for verified standard Spring Data JPA save behavior; custom save and generator"
                                + " behavior is not inferred.",
                        "Review standard Spring Data newness handling for assigned IDs. Use a nullable version or"
                                + " intentional Persistable state when appropriate; custom save/newness logic is not"
                                + " inferred and SQL counts are not predicted.",
                        "https://docs.spring.io/spring-data/jpa/reference/jpa/entity-persistence.html#jpa.entity-persistence.saving-entities.strategies"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        // The concern is specific to Spring Data JPA's generic save(): it inspects the id/version to guess whether
        // an entity is new. Quarkus/Panache calls entityManager.persist() directly and has no such ambiguity, so
        // without Spring Data Commons on the classpath there is nothing to recommend implementing Persistable for.
        if (!HibernateRuleModelSupport.isSpringDataPersistableAvailable()
                || context.repositories().isEmpty()) {
            return skipped("No Spring Data repository metadata was detected; this check only applies to Spring Data JPA"
                    + " repository domain types.");
        }
        Set<Class<?>> repositoryDomainTypes = context.repositories().stream()
                .filter(repository -> !context.observed() || repository.standardJpaNewness())
                .map(HibernateRepositoryModel::domainType)
                .collect(java.util.stream.Collectors.toSet());
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            if (context.observed()
                    && context.repositories().stream()
                            .anyMatch(repository -> entity.javaType() != null
                                    && entity.javaType().equals(repository.domainType())
                                    && !repository.standardJpaNewness())) {
                context.missingEvidence(HibernateEvidenceGap.REPOSITORY_NEWNESS, entity.name());
                continue;
            }
            if (entity.javaType() == null || !repositoryDomainTypes.contains(entity.javaType())) {
                continue;
            }
            context.evidence().markApplicable(true);
            boolean hasGeneratedId = entity.attributes().stream()
                    .anyMatch(a -> a.generatedValueAnnotation() != null || a.hasUuidGenerator());
            boolean hasVersion = entity.attributes().stream()
                    .anyMatch(attribute ->
                            attribute.hasVersion() && !attribute.rawType().isPrimitive());
            if (hasGeneratedId || hasVersion) {
                continue;
            }
            if (entity.attributes().stream().anyMatch(HibernateRuleModelSupport::hasCustomIdentifierGenerator)) {
                context.missingEvidence(HibernateEvidenceGap.CUSTOM_GENERATOR, entity.name());
                continue;
            }

            boolean assigned = entity.attributes().stream()
                    .anyMatch(attribute ->
                            attribute.hasId() || attribute.annotation("jakarta.persistence.EmbeddedId") != null);
            if (!assigned) {
                context.missingEvidence(HibernateEvidenceGap.ENTITY_METADATA, entity.name());
                continue;
            }
            if (!HibernateRuleModelSupport.implementsPersistable(entity.javaType())) {
                details.add(
                        entity.name()
                                + " has an assigned identifier and no nullable @Version; standard Spring Data save"
                                + " uses identifier newness unless Persistable is implemented.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class EagerToOneFetchJoinRule extends AbstractHibernateRule {

    EagerToOneFetchJoinRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-005",
                        "Eager to-one associations should be JOIN FETCHed in entity-returning queries",
                        HibernateCategory.QUERY,
                        "INFO",
                        "Reviews eligible entity-returning JPQL queries that omit declared eager to-one fetches."
                                + " Mapping @Fetch(JOIN) is not a JPQL exemption; secondary loads are possible but query"
                                + " counts are not measured.",
                        "Prefer changing the association to fetch = FetchType.LAZY (HIB-FETCH-001) unless every"
                                + " caller needs it; only add JOIN FETCH here if eager loading is intentional.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#fetching-strategies"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (method.nativeQuery() || !method.hasQuery() || !method.returnsMultiple()) {
                    continue;
                }
                if (!HibernateRuleModelSupport.selectsWholeRootEntity(method.query())) {
                    continue;
                }
                HibernateEntityModel domainEntity = HibernateQueryShape.entityRoot(context, method);
                if (domainEntity == null) continue;
                if (method.evidence().entityGraph()) {
                    context.missingEvidence(HibernateEvidenceGap.ENTITY_GRAPH, method);
                    continue;
                }
                List<HibernateAttributeModel> eagerToOne = eagerToOneAssociations(context, domainEntity);
                if (!eagerToOne.isEmpty()) context.evidence().markApplicable(true);
                Set<String> fetched = fetchedAttributes(method.query());
                List<String> uncovered = new ArrayList<>();
                for (HibernateAttributeModel association : eagerToOne) {
                    if (!fetched.contains(association.name())) {
                        uncovered.add(association.name());
                    }
                }
                if (!uncovered.isEmpty()) {
                    details.add(
                            method.description() + " selects whole entities but does not JOIN FETCH eager to-one "
                                    + String.join(", ", uncovered) + "; secondary loads are possible, not measured.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }

    private List<HibernateAttributeModel> eagerToOneAssociations(
            HibernateContext context, HibernateEntityModel entity) {
        List<HibernateAttributeModel> eager = new ArrayList<>();
        for (HibernateAttributeModel attribute : entity.attributes()) {
            if (!attribute.isToOneAssociation()) {
                continue;
            }
            if (!HibernateRuleModelSupport.hasDeclaredEagerFetch(context, attribute)) {
                continue;
            }
            eager.add(attribute);
        }
        return eager;
    }

    private Set<String> fetchedAttributes(String query) {
        Set<String> fetched = new HashSet<>();
        String rootAlias = HibernateRuleModelSupport.rootAlias(query);
        for (String path : HibernateRuleModelSupport.joinFetchPaths(query)) {
            String attribute = HibernateRuleModelSupport.directAttribute(rootAlias, path);
            if (attribute != null) {
                fetched.add(attribute);
            }
        }
        return fetched;
    }
}

final class MissingVersionRule extends AbstractHibernateRule {

    MissingVersionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-008",
                        "Mutable entities should declare @Version for optimistic locking",
                        HibernateCategory.ENTITY_DESIGN,
                        "INFO",
                        "Detects mutable mapped entities (entities with updatable non-identifier persistent state)"
                                + " that do not declare a @Version attribute and do not opt into Hibernate versionless"
                                + " optimistic locking or @Immutable.",
                        "Add a numeric @Version attribute (for example a Long) so concurrent updates fail fast"
                                + " instead of silently overwriting each other; skip this only for append-only, read-only,"
                                + " or reference data. Timestamp versions are less reliable (see HIB-ENTITY-010).",
                        "https://jakarta.ee/specifications/persistence/3.2/apidocs/jakarta.persistence/jakarta/persistence/version"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            if (entity.hasVersionAttribute()
                    || entity.annotationInHierarchy("org.hibernate.annotations.Immutable") != null
                    || HibernateRuleModelSupport.isQuarkusDataRecordOrJavaRecord(entity)) {
                continue;
            }
            String optimisticLockingType = entity.annotationValueName(
                    entity.annotationInHierarchy("org.hibernate.annotations.OptimisticLocking"), "type");
            if ("DIRTY".equals(optimisticLockingType) || "ALL".equals(optimisticLockingType)) {
                continue;
            }
            if (hasMutableState(entity)) {
                details.add(
                        entity.name()
                                + " has mutable persistent state but no @Version field, so concurrent updates can"
                                + " silently overwrite one another.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }

    private boolean hasMutableState(HibernateEntityModel entity) {
        for (HibernateAttributeModel attribute : entity.attributes()) {
            if (attribute.hasId()
                    || attribute.hasVersion()
                    || attribute.isAssociation()
                    || HibernateEntityModel.isExpandableEmbedded(attribute)
                    || attribute.annotation("jakarta.persistence.EmbeddedId") != null
                    || attribute.annotation("jakarta.persistence.Transient") != null
                    || isEffectivelyNonUpdatable(attribute)) {
                continue;
            }
            return true;
        }
        return false;
    }

    private static boolean isEffectivelyNonUpdatable(HibernateAttributeModel attribute) {
        if (attribute.annotation("org.hibernate.annotations.CreationTimestamp") != null) {
            return true;
        }
        Annotation column = attribute.columnAnnotation();
        if (column != null && Boolean.FALSE.equals(attribute.annotationBooleanValue(column, "updatable"))) {
            return true;
        }
        Annotation joinColumn = attribute.joinColumnAnnotation();
        if (joinColumn != null && Boolean.FALSE.equals(attribute.annotationBooleanValue(joinColumn, "updatable"))) {
            return true;
        }
        Annotation joinColumns = attribute.joinColumnsAnnotation();
        if (joinColumns != null) {
            try {
                Object value = joinColumns.annotationType().getMethod("value").invoke(joinColumns);
                if (value instanceof Annotation[] members && members.length > 0) {
                    boolean allNonUpdatable = true;
                    for (Annotation member : members) {
                        if (!Boolean.FALSE.equals(attribute.annotationBooleanValue(member, "updatable"))) {
                            allNonUpdatable = false;
                            break;
                        }
                    }
                    if (allNonUpdatable) {
                        return true;
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException ex) {
                // Treat unreadable @JoinColumns as potentially updatable.
            }
        }
        return false;
    }
}

final class NaturalIdCandidateRule extends AbstractHibernateRule {

    private static final String NATURAL_ID = "org.hibernate.annotations.NaturalId";

    NaturalIdCandidateRule() {
        super(new HibernateRuleDefinition(
                "HIB-ENTITY-009",
                "Unique business-key columns should consider @NaturalId",
                HibernateCategory.ENTITY_DESIGN,
                "INFO",
                "Detects entities with a @Column(unique = true) attribute, or a @Table(uniqueConstraints = ...)"
                        + " constraint, that have no attribute annotated org.hibernate.annotations.NaturalId.",
                "Consider @NaturalId for a genuine business lookup key. The annotation enables natural-id resolution"
                        + " but does not automatically reroute existing repository queries through natural-id lookup or"
                        + " cache APIs.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#naturalid"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            boolean hasNaturalId =
                    entity.attributes().stream().anyMatch(attribute -> attribute.annotation(NATURAL_ID) != null);
            if (hasNaturalId) {
                continue;
            }
            for (HibernateAttributeModel attribute : entity.attributes()) {
                Annotation column = attribute.columnAnnotation();
                if (column != null && Boolean.TRUE.equals(attribute.annotationBooleanValue(column, "unique"))) {
                    details.add(
                            attribute.description()
                                    + " is a unique column with no @NaturalId attribute on this entity; if it is a"
                                    + " business key (email, ISBN, order number, ...), consider"
                                    + " org.hibernate.annotations.NaturalId.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
            Set<String> tableUniqueColumns = tableUniqueConstraintColumns(entity.javaType());
            if (!tableUniqueColumns.isEmpty()) {
                details.add(
                        entity.name() + " declares a @Table unique constraint on column(s) "
                                + String.join(", ", tableUniqueColumns)
                                + " with no @NaturalId attribute; if this is a business key, consider"
                                + " org.hibernate.annotations.NaturalId.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }

    // Optional JPA type: compare by class name instead of hard-referencing a class that may be absent at runtime.
    @SuppressWarnings("java:S1872")
    private Set<String> tableUniqueConstraintColumns(Class<?> javaType) {
        Set<String> columns = new LinkedHashSet<>();
        Class<?> current = javaType;
        while (current != null && current != Object.class) {
            for (Annotation ann : current.getDeclaredAnnotations()) {
                if (!"jakarta.persistence.Table".equals(ann.annotationType().getName())) {
                    continue;
                }
                try {
                    Annotation[] constraints = (Annotation[])
                            ann.annotationType().getMethod("uniqueConstraints").invoke(ann);
                    for (Annotation constraint : constraints) {
                        Object names = constraint
                                .annotationType()
                                .getMethod("columnNames")
                                .invoke(constraint);
                        if (names instanceof String[] columnNames) {
                            for (String name : columnNames) {
                                if (name != null && !name.isBlank()) {
                                    columns.add(name.trim().toLowerCase(Locale.ROOT));
                                }
                            }
                        }
                    }
                } catch (ReflectiveOperationException ex) {
                    throw new IllegalStateException(ex);
                }
            }
            current = current.getSuperclass();
        }
        return columns;
    }
}

final class IdentityDisablesBatchingRule extends AbstractHibernateRule {

    IdentityDisablesBatchingRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-006",
                        "GenerationType.IDENTITY disables JDBC batch inserts",
                        HibernateCategory.IDENTIFIERS,
                        "HIGH",
                        "Detects entities using @GeneratedValue(strategy=IDENTITY) while hibernate.jdbc.batch_size is"
                                + " configured; Hibernate cannot batch inserts for IDENTITY-generated keys because it must"
                                + " read each generated key back immediately.",
                        "Switch IDENTITY identifiers to SEQUENCE with a pooled allocationSize so Hibernate can batch"
                                + " inserts, or drop the JDBC batch size expectation for these entities.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#batch-session-batch"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        Integer batchSize = context.firstIntegerProperty(
                "spring.jpa.properties.hibernate.jdbc.batch_size", "hibernate.jdbc.batch_size");
        if (batchSize == null || batchSize <= 1) {
            return skipped(
                    "hibernate.jdbc.batch_size is not configured with a positive value, so there is no insert batching"
                            + " for IDENTITY generation to disable.");
        }
        List<Map.Entry<HibernateEntityModel, HibernateAttributeModel>> identityAttributes = new ArrayList<>();
        context.evidence().markApplicable(false);
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::hasGeneratedValue)) {
                Annotation generatedValue = attribute.generatedValueAnnotation();
                if (generatedValue != null
                        && "IDENTITY".equals(attribute.annotationValueName(generatedValue, "strategy"))) {
                    identityAttributes.add(Map.entry(entity, attribute));
                }
            }
        }
        if (identityAttributes.isEmpty()) {
            return pass();
        }
        if (!HibernateRuleModelSupport.supportsSequences(context)) {
            context.evidence().markApplicable(false);
            return skipped(
                    "The persistence unit's dialect does not support sequences, so GenerationType.IDENTITY is native.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (Map.Entry<HibernateEntityModel, HibernateAttributeModel> entry : identityAttributes) {
            HibernateEntityModel entity = entry.getKey();
            HibernateAttributeModel attribute = entry.getValue();
            details.add(
                    attribute.description()
                            + " uses GenerationType.IDENTITY, so Hibernate cannot batch its inserts despite"
                            + " hibernate.jdbc.batch_size="
                            + batchSize + ".",
                    HibernateLocations.of(attribute),
                    HibernateIdentities.of(context, entity, attribute));
        }
        return violation(context, details);
    }
}

final class CompositeIdentifierContractRule extends AbstractHibernateRule {

    private static final String EMBEDDED_ID = "jakarta.persistence.EmbeddedId";
    private static final String ID_CLASS = "jakarta.persistence.IdClass";

    CompositeIdentifierContractRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ID-007",
                        "Composite identifier classes must satisfy the JPA contract",
                        HibernateCategory.IDENTIFIERS,
                        "HIGH",
                        "Checks Persistence 3.2 composite-key constructor and equality-method structure. Records are"
                                + " supported and Serializable is not a blanket requirement. Equality contents are not"
                                + " inspected.",
                        "For non-record composite keys, provide the required public/protected no-arg constructor and"
                                + " paired equality methods. Review equality contents separately.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-composite"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        Set<Class<?>> checked = new HashSet<>();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (attribute.annotation(EMBEDDED_ID) != null) {
                    context.evidence().markApplicable(true);
                    checkCompositeIdClass(
                            attribute.rawType(),
                            attribute.description() + " (@EmbeddedId)",
                            HibernateIdentities.idClass(context, attribute.rawType()),
                            checked,
                            details);
                }
            }
            Class<?> idClass = idClassValue(entity.annotationInHierarchy(ID_CLASS));
            if (idClass != null) {
                context.evidence().markApplicable(true);
                checkCompositeIdClass(
                        idClass,
                        entity.name() + " (@IdClass)",
                        HibernateIdentities.idClass(context, idClass),
                        checked,
                        details);
            }
        }
        return violation(context, details);
    }

    private static void checkCompositeIdClass(
            Class<?> idClass, String description, String identity, Set<Class<?>> checked, AdvisorFindings details) {
        if (idClass == null || !checked.add(idClass)) {
            return;
        }
        List<String> problems = new ArrayList<>();
        if (!idClass.isRecord() && !hasPublicOrProtectedNoArgConstructor(idClass)) {
            problems.add("no public/protected no-arg ctor");
        }
        if (!overrides(idClass, "equals", Object.class)) {
            problems.add("no equals() override");
        }
        if (!overrides(idClass, "hashCode")) {
            problems.add("no hashCode() override");
        }
        if (!problems.isEmpty()) {
            // Simple name only: the entity description already gives full package context, and this keeps
            // the (truncation-bounded) detail message well within HibernateRuleSupport.detail()'s budget.
            details.add(
                    description + ": id class " + idClass.getSimpleName() + " is " + String.join(", ", problems) + ".",
                    null,
                    identity);
        }
    }

    private static boolean hasPublicOrProtectedNoArgConstructor(Class<?> type) {
        try {
            Constructor<?> constructor = type.getDeclaredConstructor();
            int modifiers = constructor.getModifiers();
            return Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers);
        } catch (NoSuchMethodException ex) {
            return false;
        }
    }

    private static boolean overrides(Class<?> type, String name, Class<?>... parameterTypes) {
        try {
            return type.getMethod(name, parameterTypes).getDeclaringClass() != Object.class;
        } catch (NoSuchMethodException ex) {
            return false;
        }
    }

    private static Class<?> idClassValue(Annotation annotation) {
        if (annotation == null) {
            return null;
        }
        try {
            Object value = annotation.annotationType().getMethod("value").invoke(annotation);
            return value instanceof Class<?> classValue ? classValue : null;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Composite identifier metadata is unavailable.", ex);
        }
    }
}

final class UnidirectionalOneToManyJoinColumnRule extends AbstractHibernateRule {

    UnidirectionalOneToManyJoinColumnRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-020",
                "Review writable unidirectional one-to-many join-column DML",
                HibernateCategory.MAPPING,
                "MEDIUM",
                "Reviews writable unidirectional one-to-many join columns for mapping-dependent extra DML. Composite"
                        + " join columns are exempt only when every column is read-only.",
                "Inspect actual DML before changing relationship ownership. Consider a bidirectional association when"
                        + " it fits the domain; composite join columns are exempt only when every column is"
                        + " insertable=false and updatable=false.",
                "https://vladmihalcea.com/the-best-way-to-map-a-onetomany-relationship-with-jpa-and-hibernate/"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), HibernateAttributeModel::isOneToMany)) {
                Annotation oneToMany = attribute.oneToManyAnnotation();
                if (!attribute.isOneToMany() || oneToMany == null) {
                    continue;
                }
                String mappedBy = attribute.annotationStringValue(oneToMany, "mappedBy");
                if (mappedBy != null && !mappedBy.isBlank()) {
                    continue;
                }
                if (!attribute.hasJoinColumn() || isReadOnlyJoinColumn(attribute)) {
                    continue;
                }
                details.add(
                        attribute.description()
                                + " is a writable unidirectional @OneToMany with join columns; inspect possible extra"
                                + " UPDATE statements for the effective mapping.",
                        HibernateLocations.of(attribute),
                        HibernateIdentities.of(context, entity, attribute));
            }
        }
        return violation(context, details);
    }

    private boolean isReadOnlyJoinColumn(HibernateAttributeModel attribute) {
        Annotation joinColumn = attribute.joinColumnAnnotation();
        if (joinColumn == null) {
            Annotation columns = attribute.annotation("jakarta.persistence.JoinColumns");
            if (columns == null) return false;
            try {
                Annotation[] members = (Annotation[])
                        columns.annotationType().getMethod("value").invoke(columns);
                if (members.length == 0) return false;
                for (Annotation member : members) {
                    if (!Boolean.FALSE.equals(attribute.annotationBooleanValue(member, "insertable"))
                            || !Boolean.FALSE.equals(attribute.annotationBooleanValue(member, "updatable")))
                        return false;
                }
                return true;
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("Composite join-column metadata is unavailable.", ex);
            }
        }
        Boolean insertable = attribute.annotationBooleanValue(joinColumn, "insertable");
        Boolean updatable = attribute.annotationBooleanValue(joinColumn, "updatable");
        return Boolean.FALSE.equals(insertable) && Boolean.FALSE.equals(updatable);
    }
}

final class MultipleCollectionJoinFetchRule extends AbstractHibernateRule {

    MultipleCollectionJoinFetchRule() {
        super(new HibernateRuleDefinition(
                "HIB-QUERY-007",
                "Queries should not JOIN FETCH more than one collection",
                HibernateCategory.QUERY,
                "MEDIUM",
                "Reviews eligible JPQL queries fetching multiple direct-root collections. Parallel fetching can"
                        + " multiply rows; Java List declarations do not prove effective bag classification or a"
                        + " guaranteed exception.",
                "Consider fetching one collection at a time or bounded secondary loading. Entity graphs are not a"
                        + " universal remedy and changing collection semantics solely to avoid a warning is"
                        + " inappropriate.",
                "https://vladmihalcea.com/hibernate-multiplebagfetchexception/"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings bagDetails = new AdvisorFindings();
        AdvisorFindings collectionDetails = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (method.nativeQuery() || method.query() == null) {
                    continue;
                }
                if (HibernateQueryShape.irrelevantToMultipleCollectionFetch(context, method)
                        || HibernateQueryShape.verifiedFetchFreeSelect(context, method)) {
                    continue;
                }
                HibernateEntityModel domainEntity = HibernateQueryShape.entityRoot(context, method);
                if (domainEntity == null) continue;
                Map<String, Boolean> collectionIsBag = new LinkedHashMap<>();
                for (HibernateAttributeModel attribute : domainEntity.collectionAttributes()) {
                    collectionIsBag.put(attribute.name(), attribute.isBagAttribute());
                }
                String rootAlias = HibernateRuleModelSupport.rootAlias(method.query());
                if (rootAlias == null) {
                    continue;
                }
                if (!collectionIsBag.isEmpty()) context.evidence().markApplicable(true);
                Set<String> fetchedCollections = new LinkedHashSet<>();
                int bagCount = 0;
                for (String path : HibernateRuleModelSupport.joinFetchPaths(method.query())) {
                    String attributeName = HibernateRuleModelSupport.directAttribute(rootAlias, path);
                    if (attributeName == null || !collectionIsBag.containsKey(attributeName)) {
                        continue;
                    }
                    if (fetchedCollections.add(attributeName)
                            && Boolean.TRUE.equals(collectionIsBag.get(attributeName))) {
                        bagCount++;
                    }
                }
                if (fetchedCollections.size() < 2) {
                    continue;
                }
                String joined = String.join(", ", fetchedCollections);
                if (bagCount >= 2) {
                    bagDetails.add(
                            method.description() + " JOIN FETCHes multiple bag collections (" + joined
                                    + "); effective bag classification is unobserved, and parallel fetching may"
                                    + " multiply rows.",
                            null,
                            HibernateIdentities.of(context, repository, method));
                } else {
                    collectionDetails.add(
                            method.description() + " JOIN FETCHes multiple collections (" + joined
                                    + "), which may multiply result rows.",
                            null,
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        if (!bagDetails.isEmpty()) {
            AdvisorFindings all = new AdvisorFindings();
            bagDetails.list().forEach(finding -> all.add(finding.text(), finding.location(), finding.identity()));
            collectionDetails
                    .list()
                    .forEach(finding -> all.add(finding.text(), finding.location(), finding.identity()));
            return violation(context, all);
        }
        return violation(context, collectionDetails);
    }
}

final class FilteredCollectionJoinFetchRule extends AbstractHibernateRule {

    FilteredCollectionJoinFetchRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-010",
                        "Review filtered collection fetch joins",
                        HibernateCategory.QUERY,
                        "MEDIUM",
                        "A restricting fetched-alias predicate may initialize an incomplete managed collection."
                                + " This depends on the data and existing persistence-context state, not just the query.",
                        "For a filtered view, prefer a DTO or separate child query. When filtering roots, use a separate"
                                + " non-fetching predicate and fetch the complete collection. Do not treat filtered contents"
                                + " as the full association when making subsequent changes.",
                        "https://docs.jboss.org/hibernate/orm/7.4/querylanguage/html_single/Hibernate_Query_Language.html#association-fetching"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) return skipped("No repository metadata was detected.");
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : repository.methods()) {
                if (HibernateQueryShape.filtersFetchedCollection(context, method)) {
                    details.add(
                            method.description() + " restricts a fetched collection alias and may initialize an"
                                    + " incomplete managed collection; review assumptions before subsequent changes.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }
}

final class TemporalVersionRule extends AbstractHibernateRule {

    TemporalVersionRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-ENTITY-010",
                        "Prefer a numeric @Version over a timestamp",
                        HibernateCategory.ENTITY_DESIGN,
                        "INFO",
                        "Detects @Version attributes typed as a date or time on mutable entities. Hibernate documents"
                                + " timestamps as a less reliable optimistic-locking mechanism than version numbers: updates"
                                + " within the clock or column precision can produce the same value.",
                        "Prefer an Integer or Long version and keep a separate audit timestamp when the modification time is"
                                + " needed. Timestamp versions remain supported; keep one when its precision and clock source"
                                + " are deliberate.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#locking-optimistic-timestamp"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(
                context.entities(), candidate -> candidate.hasVersionAttribute() && !candidate.isImmutable())) {
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (attribute.hasVersion() && isTemporal(attribute.rawType())) {
                    details.add(
                            attribute.description() + " is a "
                                    + attribute.rawType().getSimpleName()
                                    + " @Version; timestamps are a less reliable optimistic lock than a numeric"
                                    + " version.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private static boolean isTemporal(Class<?> type) {
        return type != null
                && (java.util.Date.class.isAssignableFrom(type)
                        || java.util.Calendar.class.isAssignableFrom(type)
                        || java.time.temporal.Temporal.class.isAssignableFrom(type));
    }
}

final class EmbeddableSetEqualityRule extends AbstractHibernateRule {

    EmbeddableSetEqualityRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-023",
                        "Set element collections of embeddables need equals and hashCode",
                        HibernateCategory.MAPPING,
                        "MEDIUM",
                        "Detects @ElementCollection Set attributes whose @Embeddable element class does not override both"
                                + " equals and hashCode. Hibernate compares a Set collection against a snapshot of copied"
                                + " elements, so identity equality makes the collection look changed: it deletes and"
                                + " re-inserts every row when the owner is flushed, and Set.remove of an equal value never"
                                + " matches.",
                        "Implement equals and hashCode over the embeddable's value state, or use a record. Sorted sets compare"
                                + " through their comparator and are not reported.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#embeddable-collections"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.entities()) {
            for (HibernateAttributeModel attribute :
                    context.targets(entity.attributes(), EmbeddableSetEqualityRule::isUnsortedElementSet)) {
                if (attribute.annotation("org.hibernate.annotations.Immutable") != null
                        || attribute.annotation("org.hibernate.annotations.CollectionType") != null) {
                    continue;
                }
                Class<?> element = elementType(attribute);
                if (element == null) {
                    context.missingEvidence(HibernateEvidenceGap.ENTITY_METADATA, attribute.description());
                    continue;
                }
                if (!isAnnotated(element, "jakarta.persistence.Embeddable")
                        || element.isRecord()
                        || isAnnotated(element, "org.hibernate.annotations.Immutable")) {
                    continue;
                }
                boolean equals = overrides(element, "equals", Object.class);
                boolean hashCode = overrides(element, "hashCode");
                if (!equals || !hashCode) {
                    details.add(
                            attribute.description() + " is a Set of @Embeddable " + element.getSimpleName()
                                    + ", which does not override "
                                    + (equals ? "hashCode" : hashCode ? "equals" : "equals and hashCode")
                                    + "; Hibernate rewrites the whole collection table when the owner is flushed.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }

    private static boolean isUnsortedElementSet(HibernateAttributeModel attribute) {
        Class<?> type = attribute.rawType();
        return attribute.isElementCollection()
                && type != null
                && java.util.Set.class.isAssignableFrom(type)
                && !java.util.SortedSet.class.isAssignableFrom(type);
    }

    static Class<?> elementType(HibernateAttributeModel attribute) {
        if (attribute.genericType() instanceof java.lang.reflect.ParameterizedType parameterized
                && parameterized.getActualTypeArguments().length == 1
                && parameterized.getActualTypeArguments()[0] instanceof Class<?> element) {
            return element;
        }
        Annotation collection = attribute.elementCollectionAnnotation();
        try {
            Object target = collection == null
                    ? null
                    : collection.annotationType().getMethod("targetClass").invoke(collection);
            return target instanceof Class<?> type && type != void.class ? type : null;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return null;
        }
    }

    private static boolean isAnnotated(Class<?> type, String annotationName) {
        for (Annotation annotation : type.getAnnotations()) {
            if (annotation.annotationType().getName().equals(annotationName)) return true;
        }
        return false;
    }

    private static boolean overrides(Class<?> type, String name, Class<?>... parameters) {
        try {
            return type.getMethod(name, parameters).getDeclaringClass() != Object.class;
        } catch (NoSuchMethodException ex) {
            return false;
        }
    }
}

final class PostgresLobRule extends AbstractHibernateRule {

    private static final Set<Integer> LOB_TYPE_CODES =
            Set.of(java.sql.Types.BLOB, java.sql.Types.CLOB, java.sql.Types.NCLOB);

    PostgresLobRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-024",
                "@Lob on PostgreSQL stores values as large objects",
                HibernateCategory.MAPPING,
                "LOW",
                "Detects @Lob String, char[] and byte[] attributes in persistence units whose observed dialect is"
                        + " PostgreSQL. Hibernate maps them to oid large objects with LOB binding: deleting or updating"
                        + " the row leaves the old large object behind, and a text or bytea column written by a"
                        + " migration does not match that binding. JDBC Blob/Clob locators are not reported.",
                "Remove @Lob unless large-object storage is intended: map long text with"
                        + " @JdbcTypeCode(SqlTypes.LONG32VARCHAR) (text) and binary data as a plain byte[] (bytea)."
                        + " Keep @Lob only for deliberate large-object storage, with lo_manage or vacuumlo cleanup.",
                "https://www.postgresql.org/docs/current/lo.html"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        List<HibernateAttributeModel> candidates = context.targets(
                context.entities().stream()
                        .flatMap(entity -> entity.attributes().stream())
                        .toList(),
                PostgresLobRule::isMaterializedLob);
        if (candidates.isEmpty()) {
            return pass();
        }
        if (!context.observed()) {
            return skipped("The persistence unit's dialect is not observed.");
        }
        if (!context.required(context.factorySettings().postgresql(), HibernateEvidenceGap.FACTORY_SETTING)) {
            return skipped("The persistence unit does not use PostgreSQL.");
        }
        Map<HibernateAttributeModel, HibernateEntityModel> owners =
                HibernateRuleModelSupport.attributeOwners(context.entities());
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateAttributeModel attribute : candidates) {
            Boolean lob = bindsAsLob(attribute);
            if (lob == null) {
                context.missingEvidence(HibernateEvidenceGap.ENTITY_METADATA, attribute.description());
            } else if (lob) {
                details.add(
                        attribute.description() + " is @Lob on PostgreSQL, so Hibernate stores it as an oid large"
                                + " object instead of text or bytea.",
                        HibernateLocations.of(attribute),
                        HibernateIdentities.of(context, owners.get(attribute), attribute));
            }
        }
        return violation(context, details);
    }

    /** Whether HIB-MAP-024 can report this attribute in a PostgreSQL unit, so other LOB advice defers to it. */
    static boolean reports(HibernateAttributeModel attribute) {
        return isMaterializedLob(attribute) && Boolean.TRUE.equals(bindsAsLob(attribute));
    }

    private static boolean isMaterializedLob(HibernateAttributeModel attribute) {
        Class<?> type = attribute.rawType();
        return attribute.isLob()
                && (type == String.class
                        || type == char[].class
                        || type == Character[].class
                        || type == byte[].class
                        || type == Byte[].class);
    }

    /** True for default LOB binding, false for an explicit non-LOB JDBC type code, null for unresolved overrides. */
    private static Boolean bindsAsLob(HibernateAttributeModel attribute) {
        Annotation typeCode = attribute.annotation("org.hibernate.annotations.JdbcTypeCode");
        if (typeCode != null) {
            Integer code = attribute.annotationIntValue(typeCode, "value");
            return code == null ? null : LOB_TYPE_CODES.contains(code);
        }
        Annotation convert = attribute.annotation("jakarta.persistence.Convert");
        boolean converted =
                convert != null && !Boolean.TRUE.equals(attribute.annotationBooleanValue(convert, "disableConversion"));
        if (converted
                || attribute.annotation("org.hibernate.annotations.JdbcType") != null
                || attribute.annotation("org.hibernate.annotations.Type") != null) {
            return null;
        }
        return true;
    }
}

final class MismatchedAccessPlacementRule extends AbstractHibernateRule {

    private static final String ACCESS = "jakarta.persistence.Access";
    private static final String ENTITY = "jakarta.persistence.Entity";
    private static final String MAPPED_SUPERCLASS = "jakarta.persistence.MappedSuperclass";
    private static final String EMBEDDABLE = "jakarta.persistence.Embeddable";
    private static final String EMBEDDED = "jakarta.persistence.Embedded";
    private static final String EMBEDDED_ID = "jakarta.persistence.EmbeddedId";
    private static final String ELEMENT_COLLECTION = "jakarta.persistence.ElementCollection";
    private static final String ID = "jakarta.persistence.Id";

    private static final Set<String> ATTRIBUTE_MAPPING_ANNOTATIONS = Set.of(
            "jakarta.persistence.Column",
            "org.hibernate.annotations.Formula",
            "jakarta.persistence.Enumerated",
            "jakarta.persistence.Lob",
            "jakarta.persistence.Temporal",
            "jakarta.persistence.Transient",
            "jakarta.persistence.Convert",
            "jakarta.persistence.Converts",
            "org.hibernate.annotations.JdbcTypeCode",
            "jakarta.persistence.JoinColumn",
            "jakarta.persistence.JoinColumns",
            "jakarta.persistence.JoinTable",
            "jakarta.persistence.OneToOne",
            "jakarta.persistence.ManyToOne",
            "jakarta.persistence.OneToMany",
            "jakarta.persistence.ManyToMany",
            "jakarta.persistence.ElementCollection",
            "jakarta.persistence.Embedded",
            "jakarta.persistence.Version",
            "org.hibernate.annotations.NaturalId");

    MismatchedAccessPlacementRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-025",
                "JPA mapping annotations should match the class access type",
                HibernateCategory.MAPPING,
                "HIGH",
                "Detects attribute-mapping annotations placed on getter methods when the class uses AccessType.FIELD,"
                        + " or on backing fields when the class uses AccessType.PROPERTY, without an explicit @Access"
                        + " override.",
                "Move the mapping annotations to match the class's access type (field vs getter), or annotate the"
                        + " member with @Access(AccessType.FIELD) or @Access(AccessType.PROPERTY) when mixed access is"
                        + " intentional.",
                "https://jakarta.ee/specifications/persistence/3.2/jakarta-persistence-spec-3.2.html#a119"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity :
                context.targets(context.entities(), candidate -> candidate.javaType() != null)) {
            Class<?> entityType = entity.javaType();
            if (entityType == null) {
                continue;
            }
            String defaultAccess = resolveHierarchyDefaultAccessType(entityType);
            Set<Class<?>> visited = new HashSet<>();
            Set<String> inspectedPrefixes = new HashSet<>();
            visited.add(entityType);
            inspectHierarchy(context, entity, entityType, "", defaultAccess, visited, inspectedPrefixes, 0, details);
        }
        return violation(context, details);
    }

    private static void inspectHierarchy(
            HibernateContext context,
            HibernateEntityModel entity,
            Class<?> rootType,
            String prefix,
            String fallbackAccess,
            Set<Class<?>> visited,
            Set<String> inspectedPrefixes,
            int depth,
            AdvisorFindings details) {
        for (Class<?> current = rootType;
                current != null && current != Object.class;
                current = current.getSuperclass()) {
            if (!isManagedClass(current) || current.isRecord() || isFrameworkClass(current)) {
                continue;
            }
            String classAccess = explicitAccessType(current.getDeclaredAnnotations());
            String effectiveAccess = classAccess != null
                    ? classAccess
                    : fallbackAccess != null ? fallbackAccess : inferClassAccessFromMappings(current);
            if ("FIELD".equals(effectiveAccess)) {
                for (java.lang.reflect.Method method : current.getDeclaredMethods()) {
                    if (!isGetterMethod(method)) {
                        continue;
                    }
                    if ("PROPERTY".equals(explicitAccessType(method.getDeclaredAnnotations()))
                            || "PROPERTY".equals(counterpartFieldAccessType(current, method))) {
                        continue;
                    }
                    List<String> matched = allowlistedAnnotationNames(
                            method.getDeclaredAnnotations(), counterpartField(current, method));
                    if (!matched.isEmpty()) {
                        String memberName = method.getName() + "()";
                        String qualified = prefix.isEmpty() ? memberName : prefix + "." + memberName;
                        details.add(
                                entity.name() + "#" + qualified + " places " + String.join(", ", matched)
                                        + " on a getter while " + current.getSimpleName()
                                        + " uses AccessType.FIELD, so Hibernate ignores the annotation(s).",
                                HibernateLocations.of(current, method.getName(), false),
                                HibernateIdentities.of(context, entity, "member=" + qualified));
                    }
                }
            } else if ("PROPERTY".equals(effectiveAccess)) {
                for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    if ("FIELD".equals(explicitAccessType(field.getDeclaredAnnotations()))
                            || "FIELD".equals(counterpartGetterAccessType(current, field))) {
                        continue;
                    }
                    List<String> matched = allowlistedAnnotationNames(
                            field.getDeclaredAnnotations(), counterpartGetter(current, field));
                    if (!matched.isEmpty()) {
                        String qualified = prefix.isEmpty() ? field.getName() : prefix + "." + field.getName();
                        details.add(
                                entity.name() + "#" + qualified + " places " + String.join(", ", matched)
                                        + " on a field while " + current.getSimpleName()
                                        + " uses AccessType.PROPERTY, so Hibernate ignores the annotation(s).",
                                HibernateLocations.of(current, field.getName(), true),
                                HibernateIdentities.of(context, entity, "member=" + qualified));
                    }
                }
            }
            if (depth + 1 < HibernateEntityModel.MAX_EMBEDDED_DEPTH && effectiveAccess != null) {
                inspectEmbeddedMembers(
                        context,
                        entity,
                        current,
                        prefix,
                        effectiveAccess,
                        visited,
                        inspectedPrefixes,
                        depth + 1,
                        details);
            }
        }
    }

    private static void inspectEmbeddedMembers(
            HibernateContext context,
            HibernateEntityModel entity,
            Class<?> declaringClass,
            String prefix,
            String enclosingAccess,
            Set<Class<?>> visited,
            Set<String> inspectedPrefixes,
            int nextDepth,
            AdvisorFindings details) {
        for (java.lang.reflect.Field field : declaringClass.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())
                    || field.isSynthetic()
                    || hasAnnotation(field.getDeclaredAnnotations(), "jakarta.persistence.Transient")) {
                continue;
            }
            String memberAccess = explicitAccessType(field.getDeclaredAnnotations());
            boolean persistentField = "FIELD".equals(memberAccess)
                    || ("FIELD".equals(enclosingAccess)
                            && !"PROPERTY".equals(memberAccess)
                            && !"PROPERTY".equals(counterpartGetterAccessType(declaringClass, field)));
            if (!persistentField) {
                continue;
            }
            Class<?> embeddedType =
                    resolveEmbeddedType(field.getType(), field.getGenericType(), field.getDeclaredAnnotations());
            String childPrefix = prefix.isEmpty() ? field.getName() : prefix + "." + field.getName();
            if (embeddedType != null && inspectedPrefixes.add(childPrefix) && visited.add(embeddedType)) {
                try {
                    inspectHierarchy(
                            context,
                            entity,
                            embeddedType,
                            childPrefix,
                            memberAccess != null ? memberAccess : enclosingAccess,
                            visited,
                            inspectedPrefixes,
                            nextDepth,
                            details);
                } finally {
                    visited.remove(embeddedType);
                }
            }
        }
        for (java.lang.reflect.Method method : declaringClass.getDeclaredMethods()) {
            if (!isGetterMethod(method)
                    || hasAnnotation(method.getDeclaredAnnotations(), "jakarta.persistence.Transient")) {
                continue;
            }
            String memberAccess = explicitAccessType(method.getDeclaredAnnotations());
            boolean persistentGetter = "PROPERTY".equals(memberAccess)
                    || ("PROPERTY".equals(enclosingAccess)
                            && !"FIELD".equals(memberAccess)
                            && !"FIELD".equals(counterpartFieldAccessType(declaringClass, method)));
            if (!persistentGetter) {
                continue;
            }
            Class<?> embeddedType = resolveEmbeddedType(
                    method.getReturnType(), method.getGenericReturnType(), method.getDeclaredAnnotations());
            String prop = HibernateAttributeModel.propertyNameFromMethodName(method.getName());
            String childPrefix = prefix.isEmpty() ? prop : prefix + "." + prop;
            if (embeddedType != null && inspectedPrefixes.add(childPrefix) && visited.add(embeddedType)) {
                try {
                    inspectHierarchy(
                            context,
                            entity,
                            embeddedType,
                            childPrefix,
                            memberAccess != null ? memberAccess : enclosingAccess,
                            visited,
                            inspectedPrefixes,
                            nextDepth,
                            details);
                } finally {
                    visited.remove(embeddedType);
                }
            }
        }
    }

    private static Class<?> resolveEmbeddedType(
            Class<?> rawType, java.lang.reflect.Type genericType, Annotation[] annotations) {
        if (rawType == null) {
            return null;
        }
        if (hasAnnotation(annotations, ELEMENT_COLLECTION)) {
            if (genericType instanceof java.lang.reflect.ParameterizedType parameterized
                    && parameterized.getActualTypeArguments().length > 0) {
                java.lang.reflect.Type[] args = parameterized.getActualTypeArguments();
                if (args[args.length - 1] instanceof Class<?> element
                        && hasAnnotation(element.getAnnotations(), EMBEDDABLE)) {
                    return element;
                }
            }
            return null;
        }
        if (hasAnnotation(annotations, EMBEDDED)
                || hasAnnotation(annotations, EMBEDDED_ID)
                || hasAnnotation(rawType.getAnnotations(), EMBEDDABLE)) {
            return hasAnnotation(rawType.getAnnotations(), EMBEDDABLE) ? rawType : null;
        }
        return null;
    }

    private static String resolveHierarchyDefaultAccessType(Class<?> entityType) {
        boolean fieldId = false;
        boolean propertyId = false;
        for (Class<?> current = entityType;
                current != null && current != Object.class;
                current = current.getSuperclass()) {
            if (explicitAccessType(current.getDeclaredAnnotations()) != null) {
                continue;
            }
            for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())
                        && explicitAccessType(field.getDeclaredAnnotations()) == null
                        && hasIdAnnotation(field.getDeclaredAnnotations())) {
                    fieldId = true;
                }
            }
            for (java.lang.reflect.Method method : current.getDeclaredMethods()) {
                if (isGetterMethod(method)
                        && explicitAccessType(method.getDeclaredAnnotations()) == null
                        && hasIdAnnotation(method.getDeclaredAnnotations())) {
                    propertyId = true;
                }
            }
        }
        if (fieldId && !propertyId) {
            return "FIELD";
        }
        if (propertyId && !fieldId) {
            return "PROPERTY";
        }
        return null;
    }

    private static String inferClassAccessFromMappings(Class<?> type) {
        boolean hasFieldMapping = false;
        boolean hasMethodMapping = false;
        for (java.lang.reflect.Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                    && explicitAccessType(field.getDeclaredAnnotations()) == null
                    && (hasIdAnnotation(field.getDeclaredAnnotations())
                            || hasNonTransientAllowlistedAnnotation(field.getDeclaredAnnotations()))) {
                hasFieldMapping = true;
            }
        }
        for (java.lang.reflect.Method method : type.getDeclaredMethods()) {
            if (isGetterMethod(method)
                    && explicitAccessType(method.getDeclaredAnnotations()) == null
                    && (hasIdAnnotation(method.getDeclaredAnnotations())
                            || hasNonTransientAllowlistedAnnotation(method.getDeclaredAnnotations()))) {
                hasMethodMapping = true;
            }
        }
        if (hasFieldMapping && !hasMethodMapping) {
            return "FIELD";
        }
        if (hasMethodMapping && !hasFieldMapping) {
            return "PROPERTY";
        }
        return null;
    }

    private static boolean hasNonTransientAllowlistedAnnotation(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            String name = annotation.annotationType().getName();
            if (!"jakarta.persistence.Transient".equals(name) && ATTRIBUTE_MAPPING_ANNOTATIONS.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isGetterMethod(java.lang.reflect.Method method) {
        if (Modifier.isStatic(method.getModifiers())
                || method.isSynthetic()
                || method.isBridge()
                || method.getParameterCount() != 0
                || method.getReturnType() == Void.TYPE) {
            return false;
        }
        String name = method.getName();
        if (name.startsWith("get") && name.length() > 3 && Character.isUpperCase(name.charAt(3))) {
            return true;
        }
        return name.startsWith("is")
                && name.length() > 2
                && Character.isUpperCase(name.charAt(2))
                && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class);
    }

    private static boolean isFrameworkClass(Class<?> type) {
        String name = type.getName();
        return name.startsWith("org.springframework.")
                || name.startsWith("org.hibernate.")
                || name.startsWith("io.quarkus.");
    }

    private static java.lang.reflect.Field counterpartField(Class<?> declaringClass, java.lang.reflect.Method getter) {
        String property = HibernateAttributeModel.propertyNameFromMethodName(getter.getName());
        for (String candidate : List.of(property, getter.getName())) {
            try {
                java.lang.reflect.Field field = declaringClass.getDeclaredField(candidate);
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    return field;
                }
            } catch (NoSuchFieldException ex) {
                // Try next field name candidate.
            }
        }
        return null;
    }

    private static java.lang.reflect.Method counterpartGetter(Class<?> declaringClass, java.lang.reflect.Field field) {
        String name = field.getName();
        if (name.isEmpty()) {
            return null;
        }
        String capitalized = Character.toUpperCase(name.charAt(0)) + name.substring(1);
        for (String candidate : List.of("get" + capitalized, "is" + capitalized, name)) {
            try {
                java.lang.reflect.Method getter = declaringClass.getDeclaredMethod(candidate);
                if (isGetterMethod(getter)) {
                    return getter;
                }
            } catch (NoSuchMethodException ex) {
                // Try next accessor convention.
            }
        }
        return null;
    }

    private static String counterpartFieldAccessType(Class<?> declaringClass, java.lang.reflect.Method getter) {
        java.lang.reflect.Field field = counterpartField(declaringClass, getter);
        return field == null ? null : explicitAccessType(field.getDeclaredAnnotations());
    }

    private static String counterpartGetterAccessType(Class<?> declaringClass, java.lang.reflect.Field field) {
        java.lang.reflect.Method getter = counterpartGetter(declaringClass, field);
        return getter == null ? null : explicitAccessType(getter.getDeclaredAnnotations());
    }

    private static boolean isManagedClass(Class<?> type) {
        Annotation[] annotations = type.getDeclaredAnnotations();
        return hasAnnotation(annotations, ENTITY)
                || hasAnnotation(annotations, MAPPED_SUPERCLASS)
                || hasAnnotation(annotations, EMBEDDABLE);
    }

    private static boolean hasIdAnnotation(Annotation[] annotations) {
        return hasAnnotation(annotations, ID) || hasAnnotation(annotations, EMBEDDED_ID);
    }

    private static boolean hasAnnotation(Annotation[] annotations, String typeName) {
        for (Annotation annotation : annotations) {
            if (typeName.equals(annotation.annotationType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static String explicitAccessType(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            if (ACCESS.equals(annotation.annotationType().getName())) {
                try {
                    Object value =
                            annotation.annotationType().getMethod("value").invoke(annotation);
                    if (value instanceof Enum<?> enumValue) {
                        return enumValue.name();
                    }
                } catch (ReflectiveOperationException | RuntimeException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    private static List<String> allowlistedAnnotationNames(
            Annotation[] annotations, java.lang.reflect.AnnotatedElement counterpart) {
        Annotation[] counterpartAnnotations =
                counterpart == null ? new Annotation[0] : counterpart.getDeclaredAnnotations();
        List<String> matched = new ArrayList<>();
        for (Annotation annotation : annotations) {
            String typeName = annotation.annotationType().getName();
            if (!ATTRIBUTE_MAPPING_ANNOTATIONS.contains(typeName)) {
                continue;
            }
            if (hasAnnotation(counterpartAnnotations, typeName)) {
                continue;
            }
            if ("jakarta.persistence.Transient".equals(typeName)) {
                // @Transient on a computed helper getter (no backing field in FIELD access) or an unexposed helper
                // field (no getter in PROPERTY access) does not leave a persistent attribute mapped by mistake.
                if (counterpart == null || hasAnnotation(counterpartAnnotations, "jakarta.persistence.Transient")) {
                    continue;
                }
            }
            matched.add("@" + annotation.annotationType().getSimpleName());
        }
        return matched;
    }
}

final class DeprecatedGenericGeneratorRule extends AbstractHibernateRule {

    private static final String GENERIC_GENERATOR = "org.hibernate.annotations.GenericGenerator";
    private static final String GENERIC_GENERATORS = "org.hibernate.annotations.GenericGenerators";

    DeprecatedGenericGeneratorRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-MAP-027",
                        "Deprecated @GenericGenerator should be replaced",
                        HibernateCategory.MAPPING,
                        "LOW",
                        "Detects deprecated generator declarations in Hibernate ORM 6.5 through 7.x."
                                + " Hibernate ORM 8 reworked @GenericGenerator and reversed its deprecation.",
                        "Replace @GenericGenerator with a meta-annotated @IdGeneratorType annotation, @UuidGenerator, or"
                                + " standard JPA @SequenceGenerator / @TableGenerator.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#identifiers-generators"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        HibernateRuntimeVersion version = context.hibernateVersion();
        if (version.major() == null || version.major() == 6 && version.minor() == null) {
            context.missingEvidence(HibernateEvidenceGap.HIBERNATE_VERSION);
            return skipped("Hibernate version is unavailable or incomplete; generator deprecation cannot be assessed.");
        }
        if (version.major() >= 8 || !version.isAtLeastMajorMinor(6, 5)) {
            return skipped("This generator-deprecation advisory applies only to Hibernate ORM 6.5 through 7.x.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            if (entity.annotationInHierarchy(GENERIC_GENERATOR) != null
                    || entity.annotationInHierarchy(GENERIC_GENERATORS) != null) {
                details.add(
                        entity.name()
                                + " declares deprecated @GenericGenerator; prefer @IdGeneratorType, @UuidGenerator,"
                                + " or @SequenceGenerator.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (attribute.annotation(GENERIC_GENERATOR) != null
                        || attribute.annotation(GENERIC_GENERATORS) != null) {
                    details.add(
                            attribute.description()
                                    + " declares deprecated @GenericGenerator; prefer @IdGeneratorType,"
                                    + " @UuidGenerator, or @SequenceGenerator.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class DeprecatedCascadeRule extends AbstractHibernateRule {

    private static final String HIBERNATE_CASCADE = "org.hibernate.annotations.Cascade";

    DeprecatedCascadeRule() {
        super(new HibernateRuleDefinition(
                "HIB-MAP-028",
                "Deprecated @Cascade annotation should be replaced",
                HibernateCategory.MAPPING,
                "LOW",
                "Detects Hibernate's @org.hibernate.annotations.Cascade annotation, which is deprecated for removal"
                        + " since Hibernate ORM 7.0.",
                "Replace @org.hibernate.annotations.Cascade with standard JPA cascade = CascadeType.* on the"
                        + " association annotation (@OneToMany, @ManyToOne, @OneToOne, @ManyToMany), or"
                        + " @OnDelete(action = OnDeleteAction.CASCADE) for database-level foreign-key cascade.",
                "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#pc-cascade"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(context.entities())) {
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (attribute.annotation(HIBERNATE_CASCADE) != null) {
                    details.add(
                            attribute.description()
                                    + " declares deprecated @org.hibernate.annotations.Cascade; prefer standard JPA"
                                    + " cascade = CascadeType.* or @OnDelete.",
                            HibernateLocations.of(attribute),
                            HibernateIdentities.of(context, entity, attribute));
                }
            }
        }
        return violation(context, details);
    }
}

final class KotlinDataClassEntityRule extends AbstractHibernateRule {

    KotlinDataClassEntityRule() {
        super(new HibernateRuleDefinition(
                "HIB-ENTITY-011",
                "Kotlin entities should not be declared as data class",
                HibernateCategory.ENTITY_DESIGN,
                "HIGH",
                "Detects Kotlin @Entity classes declared as data class. Compiler-generated equals, hashCode,"
                        + " toString, and copy methods include primary-constructor properties, breaking JPA Set"
                        + " semantics across persist() and triggering unintended lazy loading.",
                "Declare the @Entity as a regular class (or open class) and implement equals, hashCode, and"
                        + " toString explicitly over stable identifier state without traversing lazy associations.",
                "https://kotlinlang.org/docs/no-arg-plugin.html#jpa-support"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : context.targets(
                context.entities(), candidate -> KotlinReflection.isKotlinClass(candidate.javaType()))) {
            if (KotlinReflection.isDataClass(entity.javaType())) {
                details.add(
                        entity.name()
                                + " is declared as a Kotlin data class; generated equals, hashCode, toString, and"
                                + " copy methods break JPA identity and lazy-loading semantics.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }
}

final class PanacheEntityIdShadowingRule extends AbstractHibernateRule {

    private static final Set<String> PANACHE_ENTITY_CLASSES = Set.of(
            "io.quarkus.hibernate.orm.panache.PanacheEntity",
            "io.quarkus.hibernate.reactive.panache.PanacheEntity",
            "io.quarkus.hibernate.orm.panache.kotlin.PanacheEntity",
            "io.quarkus.hibernate.reactive.panache.kotlin.PanacheEntity");
    private static final String ID = "jakarta.persistence.Id";
    private static final String EMBEDDED_ID = "jakarta.persistence.EmbeddedId";

    PanacheEntityIdShadowingRule() {
        super(new HibernateRuleDefinition(
                "HIB-ENTITY-012",
                "PanacheEntity subclasses should not shadow id or declare custom identifiers",
                HibernateCategory.ENTITY_DESIGN,
                "HIGH",
                "Detects Quarkus PanacheEntity subclasses that declare their own id field or a custom @Id /"
                        + " @EmbeddedId attribute, conflicting with the id field inherited from PanacheEntity.",
                "Extend PanacheEntityBase instead of PanacheEntity when declaring a custom identifier or id field,"
                        + " or remove the duplicate id declaration to use PanacheEntity's default Long id.",
                "https://quarkus.io/guides/hibernate-orm-panache#custom-ids"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity :
                context.targets(context.entities(), PanacheEntityIdShadowingRule::isPanacheEntitySubclass)) {
            Set<String> conflictingMembers = findConflictingIdMembers(entity);
            if (!conflictingMembers.isEmpty()) {
                details.add(
                        entity.name() + " extends PanacheEntity and declares custom identifier member(s) ("
                                + String.join(", ", conflictingMembers)
                                + "), shadowing PanacheEntity.id; extend PanacheEntityBase instead.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }

    private static boolean isPanacheEntitySubclass(HibernateEntityModel entity) {
        if (findPanacheEntitySuperclass(entity.javaType()) != null) {
            return true;
        }
        return entity.attributes().stream()
                .anyMatch(attribute -> PANACHE_ENTITY_CLASSES.contains(attribute.entityName()));
    }

    private static Class<?> findPanacheEntitySuperclass(Class<?> type) {
        if (type == null) {
            return null;
        }
        for (Class<?> current = type.getSuperclass();
                current != null && current != Object.class;
                current = current.getSuperclass()) {
            if (PANACHE_ENTITY_CLASSES.contains(current.getName())) {
                return current;
            }
        }
        return null;
    }

    private static Set<String> findConflictingIdMembers(HibernateEntityModel entity) {
        Set<String> members = new LinkedHashSet<>();
        Class<?> panacheSuper = findPanacheEntitySuperclass(entity.javaType());
        if (panacheSuper != null) {
            for (Class<?> current = entity.javaType();
                    current != null && current != panacheSuper && current != Object.class;
                    current = current.getSuperclass()) {
                for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                        continue;
                    }
                    if ("id".equals(field.getName()) || hasIdOrEmbeddedId(field.getDeclaredAnnotations())) {
                        members.add(field.getName());
                    }
                }
                for (java.lang.reflect.Method method : current.getDeclaredMethods()) {
                    if (Modifier.isStatic(method.getModifiers())
                            || method.isSynthetic()
                            || method.isBridge()
                            || method.getParameterCount() != 0
                            || method.getReturnType() == Void.TYPE) {
                        continue;
                    }
                    if (hasIdOrEmbeddedId(method.getDeclaredAnnotations())) {
                        members.add(method.getName() + "()");
                    }
                }
            }
        }
        for (HibernateAttributeModel attribute : entity.attributes()) {
            if (PANACHE_ENTITY_CLASSES.contains(attribute.entityName())) {
                continue;
            }
            if ("id".equals(attribute.propertyName())
                    || attribute.hasId()
                    || attribute.annotation(EMBEDDED_ID) != null) {
                members.add(attribute.name());
            }
        }
        return members;
    }

    private static boolean hasIdOrEmbeddedId(Annotation[] annotations) {
        for (Annotation annotation : annotations) {
            String typeName = annotation.annotationType().getName();
            if (ID.equals(typeName) || EMBEDDED_ID.equals(typeName)) {
                return true;
            }
        }
        return false;
    }
}

final class MultipleLazyLobSameGroupRule extends AbstractHibernateRule {

    private static final String LAZY_GROUP = "org.hibernate.annotations.LazyGroup";
    private static final String DEFAULT_GROUP = "DEFAULT";

    MultipleLazyLobSameGroupRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-FETCH-009",
                        "Multiple lazy @Lob attributes should use distinct @LazyGroup names",
                        HibernateCategory.FETCHING,
                        "LOW",
                        "Detects bytecode-enhanced entities with two or more @Lob @Basic(fetch = FetchType.LAZY) attributes"
                                + " sharing the same @LazyGroup (default \"DEFAULT\"), so accessing one lazy @Lob initializes"
                                + " all of them in a single SELECT.",
                        "Assign distinct @LazyGroup names to independent lazy @Lob attributes on bytecode-enhanced entities"
                                + " so accessing one large payload does not materialize the others.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#BytecodeEnhancement-lazy-loading"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity :
                context.targets(context.entities(), MultipleLazyLobSameGroupRule::hasMultipleLazyLobs)) {
            if (!context.isHibernateEnhancementEnabled(entity)) {
                continue;
            }
            Map<String, List<String>> groups = new LinkedHashMap<>();
            for (HibernateAttributeModel attribute : entity.attributes()) {
                if (!isLazyLob(attribute)) {
                    continue;
                }
                Annotation lazyGroup = attribute.annotation(LAZY_GROUP);
                String group = lazyGroup == null ? null : attribute.annotationStringValue(lazyGroup, "value");
                String effectiveGroup = group == null || group.isBlank() ? DEFAULT_GROUP : group;
                groups.computeIfAbsent(effectiveGroup, ignored -> new ArrayList<>())
                        .add(attribute.name());
            }
            for (Map.Entry<String, List<String>> entry : groups.entrySet()) {
                if (entry.getValue().size() >= 2) {
                    details.add(
                            entity.name() + " declares multiple lazy @Lob attributes ("
                                    + String.join(", ", entry.getValue()) + ") in @LazyGroup \"" + entry.getKey()
                                    + "\", so accessing one loads all of them.",
                            HibernateLocations.of(entity),
                            HibernateIdentities.of(context, entity, "group=" + entry.getKey()));
                }
            }
        }
        return violation(context, details);
    }

    private static boolean hasMultipleLazyLobs(HibernateEntityModel entity) {
        int count = 0;
        for (HibernateAttributeModel attribute : entity.attributes()) {
            if (isLazyLob(attribute) && ++count >= 2) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLazyLob(HibernateAttributeModel attribute) {
        Class<?> type = attribute.rawType();
        boolean locator = type != null
                && (java.sql.Blob.class.isAssignableFrom(type) || java.sql.Clob.class.isAssignableFrom(type));
        return attribute.isLob() && attribute.hasBasicLazy() && !attribute.isTransient() && !locator;
    }
}

final class OpenProjectionValueRule extends AbstractHibernateRule {

    private static final String SPRING_VALUE = "org.springframework.beans.factory.annotation.Value";

    OpenProjectionValueRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-QUERY-009",
                        "Spring Data interface projections should avoid @Value SpEL",
                        HibernateCategory.QUERY,
                        "MEDIUM",
                        "Detects Spring Data repository methods returning an interface projection with"
                                + " @org.springframework.beans.factory.annotation.Value, which turns the projection into an"
                                + " open projection and forces Spring Data JPA to fetch the full root entity.",
                        "Replace @Value SpEL on projection interface getters with closed projection accessors and compute"
                                + " derived values in Java default interface methods.",
                        "https://docs.spring.io/spring-data/jpa/reference/repositories/projections.html#projections.interfaces.open"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.repositories().isEmpty()) {
            return skipped("No repository metadata was detected.");
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateRepositoryModel repository : context.repositories()) {
            for (HibernateRepositoryMethodModel method : context.targets(
                    repository.methods(),
                    candidate -> !candidate.modifying()
                            && !candidate.nativeQuery()
                            && (!candidate.hasQuery()
                                    || HibernateRuleModelSupport.selectsWholeRootEntity(candidate.query()))
                            && (!context.observed() || candidate.evidence().verifiedQueryMethod())
                            && isProjectionInterface(projectionType(candidate), candidate, repository))) {
                Class<?> projection = projectionType(method);
                List<String> openMethods = findValueAnnotatedMethods(projection);
                if (!openMethods.isEmpty()) {
                    details.add(
                            method.description() + " returns open projection " + projection.getSimpleName()
                                    + " (@Value on " + String.join(", ", openMethods)
                                    + "), forcing Spring Data JPA to fetch the full entity.",
                            HibernateLocations.of(method),
                            HibernateIdentities.of(context, repository, method));
                }
            }
        }
        return violation(context, details);
    }

    private static Class<?> projectionType(HibernateRepositoryMethodModel method) {
        Class<?> element = method.evidence().returnElementType();
        return element != null ? element : method.returnType();
    }

    private static boolean isProjectionInterface(
            Class<?> type, HibernateRepositoryMethodModel method, HibernateRepositoryModel repository) {
        if (type == null || !type.isInterface()) {
            return false;
        }
        if (type.equals(method.domainType()) || type.equals(repository.domainType())) {
            return false;
        }
        String name = type.getName();
        return !name.startsWith("java.")
                && !name.startsWith("javax.")
                && !name.startsWith("jakarta.")
                && !name.startsWith("org.springframework.")
                && !name.startsWith("kotlin.");
    }

    private static List<String> findValueAnnotatedMethods(Class<?> projectionInterface) {
        if (projectionInterface == null) {
            return List.of();
        }
        Set<String> openMethods = new LinkedHashSet<>();
        Set<Class<?>> visited = new HashSet<>();
        collectValueAnnotatedMethods(projectionInterface, visited, openMethods);
        return List.copyOf(openMethods);
    }

    private static void collectValueAnnotatedMethods(Class<?> iface, Set<Class<?>> visited, Set<String> openMethods) {
        if (iface == null || !visited.add(iface)) {
            return;
        }
        for (java.lang.reflect.Method method : iface.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers())
                    || method.isSynthetic()
                    || method.isBridge()
                    || method.getParameterCount() != 0
                    || method.getReturnType() == Void.TYPE) {
                continue;
            }
            for (Annotation annotation : method.getDeclaredAnnotations()) {
                if (SPRING_VALUE.equals(annotation.annotationType().getName())) {
                    openMethods.add(method.getName() + "()");
                    break;
                }
            }
        }
        for (Class<?> superIface : iface.getInterfaces()) {
            collectValueAnnotatedMethods(superIface, visited, openMethods);
        }
    }
}

final class NaturalIdCacheWithoutEntityCacheRule extends AbstractHibernateRule {

    private static final String NATURAL_ID_CACHE = "org.hibernate.annotations.NaturalIdCache";
    private static final String CACHEABLE = "jakarta.persistence.Cacheable";

    NaturalIdCacheWithoutEntityCacheRule() {
        super(
                new HibernateRuleDefinition(
                        "HIB-CACHE-004",
                        "@NaturalIdCache entities should also enable entity second-level caching",
                        HibernateCategory.CACHING,
                        "MEDIUM",
                        "Detects entities annotated with @NaturalIdCache that do not declare entity second-level caching"
                                + " (@jakarta.persistence.Cacheable or @org.hibernate.annotations.Cache) in a cache-enabled"
                                + " persistence unit.",
                        "Add @Cacheable or @org.hibernate.annotations.Cache alongside @NaturalIdCache so resolving a cached"
                                + " natural ID does not still hit the database to load the entity state.",
                        "https://docs.hibernate.org/orm/current/userguide/html_single/Hibernate_User_Guide.html#caching-natural-id"));
    }

    @Override
    HibernateRuleResultDto evaluateRule(HibernateContext context) {
        if (context.observed() && Boolean.FALSE.equals(context.factorySettings().secondLevelCache())) {
            return skipped("Unit second-level cache is disabled.");
        }
        if (!context.observed()
                && context.isPropertyFalse(
                        "spring.jpa.properties.hibernate.cache.use_second_level_cache",
                        "hibernate.cache.use_second_level_cache")) {
            return skipped("Unit second-level cache is disabled.");
        }
        List<HibernateEntityModel> candidates = context.targets(
                context.entities(), candidate -> candidate.annotationInHierarchy(NATURAL_ID_CACHE) != null);
        if (candidates.isEmpty()) {
            return pass();
        }
        if (context.observed()) {
            context.required(context.factorySettings().secondLevelCache(), HibernateEvidenceGap.FACTORY_SETTING);
        }
        AdvisorFindings details = new AdvisorFindings();
        for (HibernateEntityModel entity : candidates) {
            if (!isEntitySecondLevelCached(entity)) {
                details.add(
                        entity.name()
                                + " declares @NaturalIdCache without entity second-level caching (@Cacheable or"
                                + " @Cache), so natural-id lookups still query the database to load the entity.",
                        HibernateLocations.of(entity),
                        HibernateIdentities.of(context, entity));
            }
        }
        return violation(context, details);
    }

    private static boolean isEntitySecondLevelCached(HibernateEntityModel entity) {
        String usage = entity.hibernateCacheUsageName();
        if (usage != null && !"NONE".equals(usage)) {
            return true;
        }
        if (entity.hibernateCacheAnnotation() != null && usage == null) {
            return true;
        }
        Annotation cacheable = entity.annotationInHierarchy(CACHEABLE);
        if (cacheable != null) {
            Boolean value = entity.annotationBooleanValue(cacheable, "value");
            return value == null || value;
        }
        return false;
    }
}
