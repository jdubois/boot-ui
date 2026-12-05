package io.github.jdubois.bootui.engine.restapi;

import java.util.List;
import java.util.Set;

/**
 * Fixed, reviewable registry of the curated REST API Advisor rules. Adding a rule means adding one
 * focused class plus an entry here; the panel never derives rules from project-specific input.
 */
final class RestApiRuleRegistry {

    /**
     * Rule IDs that were retired from the catalogue. They stay reserved so existing dismissals never silently apply
     * to a different check; see docs/REST-API-CHECKS.md.
     */
    static final Set<String> RETIRED_RULE_IDS = Set.of(
            "RAPI-MAP-004",
            "RAPI-MAP-008",
            "RAPI-NAME-002",
            "RAPI-NAME-004",
            "RAPI-RESP-004",
            "RAPI-RESP-008",
            "RAPI-VALID-005",
            "RAPI-DTO-004",
            "RAPI-VER-002",
            "RAPI-VER-005",
            "RAPI-ERR-002",
            "RAPI-ERR-011",
            "RAPI-DOC-001",
            "RAPI-DOC-002",
            "RAPI-DOC-003");

    private static final List<RestApiRule> ACTIVE_RULES = List.of(
            // Routing & HTTP method mapping
            new UseHttpMethodSpecificMappingsRule(),
            new NoDuplicateRouteMappingsRule(),
            new StateChangingHandlersNotOnGetRule(),
            new ConsistentPathStyleRule(),
            new PathVariablesAreBoundRule(),
            new NoRequestBodyOnBodylessMethodsRule(),
            new DuplicatePathVariableTokenRule(),
            new CatchAllPatternRule(),
            new DeepResourceNestingRule(),
            new UnannotatedPathVariableParameterRule(),
            new ConflictingClassAndMethodHttpMethodsRule(),
            new QueryHandlersDeclareRequestBodyRule(),
            // Naming & resource design
            new ResourcePathsAreNounsRule(),
            new PathSegmentsAreKebabCaseRule(),
            // Status codes & responses
            new CreationReturns201Rule(),
            new VoidDeleteReturns204Rule(),
            new NoUntypedResponseEntityRule(),
            new VoidReadEndpointsReturnContentRule(),
            new NoContentResponsesHaveNoBodyRule(),
            new ResponseStatusIgnoredWithResponseEntityRule(),
            new HeadHandlersDoNotReturnBodiesRule(),
            new ResponseStatusReasonOnBodyHandlersRule(),
            new OptionalReadsMapAbsenceRule(),
            // Input validation & binding
            new RequestBodyIsValidatedRule(),
            new NoMassAssignmentViaEntitiesRule(),
            new OptionalPrimitiveRequestParamRule(),
            new UnboundedMapRequestParamRule(),
            new SingleRequestBodyRule(),
            new NestedDtoValidationCascadeRule(),
            new KotlinConstructorParameterConstraintTargetRule(),
            // DTO & payload contracts
            new NoEntitiesInResponsesRule(),
            new NoUntypedResponseBodiesRule(),
            new LegacyDateInDtoRule(),
            // Pagination & collections
            new CollectionReadsArePaginatedRule(),
            new ReturnPagedTypeRule(),
            new ConsistentPaginationVocabularyRule(),
            new AvoidDirectSpringDataPageSerializationRule(),
            new BoundedPageSizeParameterRule(),
            // Versioning & content negotiation
            new ApiIsVersionedRule(),
            new NoWildcardMediaTypesRule(),
            new PatchUsesPatchMediaTypeRule(),
            new MixedVersioningStrategiesRule(),
            new BodylessHandlersDoNotRequireContentTypeRule(),
            new MultipartAndFormConsumesCompatibilityRule(),
            // Error handling & documentation
            new CentralizedExceptionHandlingRule(),
            new PreferProblemDetailRule(),
            new ExceptionHandlersSetErrorStatusRule(),
            new BroadExceptionHandlerRule(),
            new ResponseStatusOnExceptionRule(),
            new RetryAfterOnThrottlingResponsesRule(),
            new ExceptionHandlersDoNotReturnRawStringsRule(),
            new DeclaredExceptionsHaveHandlersRule(),
            new ConsistentErrorContractRule());

    private RestApiRuleRegistry() {}

    static List<RestApiRule> activeRules() {
        return ACTIVE_RULES;
    }
}
