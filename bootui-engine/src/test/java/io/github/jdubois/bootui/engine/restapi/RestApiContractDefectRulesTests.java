package io.github.jdubois.bootui.engine.restapi;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.AnnotationVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassReader;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassWriter;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.FieldVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.MethodVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Opcodes;
import io.github.jdubois.bootui.core.dto.RestApiRuleResultDto;
import io.github.jdubois.bootui.engine.restapi.RestApiScanner.SpringWebStack;
import io.github.jdubois.bootui.engine.restapi.jaxrs.quarkusstatus.QuarkusStatusResource;
import io.github.jdubois.bootui.engine.restapi.kotlinfixtures.KotlinOrderDto;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Positive, negative and edge cases for the request/response contract defects added by the REST API advisor audit
 * (RAPI-VALID-006, RAPI-VER-007, RAPI-RESP-010, RAPI-RESP-011) and the fixes that accompany them.
 */
class RestApiContractDefectRulesTests {

    // --- RAPI-VALID-006 ------------------------------------------------------------------------------------------

    @Test
    void severalRequestBodiesAreReportedOnceAndSingleOrFormBindingsPass() {
        RestApiRuleResultDto result = new SingleRequestBodyRule().evaluate(context(TwoBodies.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations()).singleElement().asString().contains("#transfer");
    }

    @Test
    void severalRequestBodiesRuleIsNotEvaluatedOnJaxRs() {
        assertThat(new SingleRequestBodyRule()
                        .evaluate(context(QuarkusStatusResource.class))
                        .status())
                .isEqualTo(RestApiRuleSupport.SKIPPED);
    }

    // --- RAPI-VER-007 --------------------------------------------------------------------------------------------

    @Test
    void classLevelConsumesOnBodylessHandlersIsReportedOncePerController() {
        RestApiRuleResultDto result =
                new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(ClassLevelConsumes.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("ClassLevelConsumes", "2 bodyless handler(s)", "#list", "#remove")
                .doesNotContain("#create", "#replace");
    }

    @Test
    void methodLevelConsumesOnGetIsReportedPerHandler() {
        RestApiRuleResultDto result =
                new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(MethodLevelConsumes.class));

        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations()).singleElement().asString().contains("#search");
    }

    @Test
    void bodylessConsumesThatAcceptMissingContentTypeOrHaveAlternativesPass() {
        assertThat(new BodylessHandlersDoNotRequireContentTypeRule()
                        .evaluate(context(TolerantConsumes.class))
                        .status())
                .isEqualTo(RestApiRuleSupport.PASS);
        assertThat(new BodylessHandlersDoNotRequireContentTypeRule()
                        .evaluate(context(ContentTypeDispatch.class))
                        .status())
                .isEqualTo(RestApiRuleSupport.PASS);
    }

    @Test
    void dispatchOnlyProtectsThePathsThatCanActuallyAcceptAMissingContentType() {
        RestApiRuleResultDto result =
                new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(PartialContentTypeDispatch.class));

        assertThat(result.violationCount()).isEqualTo(2);
        assertThat(result.sampleViolations()).anyMatch(text -> text.contains("#json [GET /strict]"));
        assertThat(result.sampleViolations()).anyMatch(text -> text.contains("#xml"));
        assertThat(result.sampleViolations()).noneMatch(text -> text.contains("/open"));
    }

    @Test
    void onlyAnExplicitlyOptionalRequestBodyWaivesARestrictiveConsumesCondition() {
        var result = new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(BodyDispatch.class));

        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("#list [GET /required, GET /stream]")
                .doesNotContain("/optional");
    }

    @Test
    void implicitHeadAndAnyMethodFallbacksDoNotHideUnrelatedDeleteMappings() {
        var result = new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(MethodDispatch.class));

        assertThat(result.sampleViolations()).singleElement().asString().contains("#delete [DELETE /reports]");
    }

    @Test
    void unchangedMultiRouteFindingsKeepTheirTextForCliBaselines() {
        var result = new BodylessHandlersDoNotRequireContentTypeRule().evaluate(context(MultiRouteConsumes.class));

        assertThat(result.sampleViolations()).singleElement().asString().contains("#read [GET /primary, /alias]");
    }

    // --- RAPI-RESP-010 -------------------------------------------------------------------------------------------

    @Test
    void responseStatusReasonOnBodyHandlersIsReportedOnSpringMvc() {
        RestApiContext context = context(SpringWebStack.SERVLET, ReasonController.class);
        RestApiRuleResultDto result = new ResponseStatusReasonOnBodyHandlersRule().evaluate(context);

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations())
                .hasSize(3)
                .anyMatch(detail -> detail.contains("#created"))
                .anyMatch(detail -> detail.contains("#envelope"))
                .anyMatch(detail -> detail.contains("#onFailure"))
                .noneMatch(detail -> detail.contains("#deleted") || detail.contains("#plain"));
        // The reason already discards the ResponseEntity, so the overlap prompt does not report it twice.
        assertThat(new ResponseStatusIgnoredWithResponseEntityRule()
                        .evaluate(context(SpringWebStack.SERVLET, ReasonController.class))
                        .sampleViolations())
                .noneMatch(detail -> detail.contains("#envelope"));
    }

    @Test
    void responseStatusReasonIsSkippedOnWebFluxAndUnknownStacks() {
        RestApiContext reactive = context(SpringWebStack.REACTIVE, ReasonController.class);
        assertThat(new ResponseStatusReasonOnBodyHandlersRule()
                        .evaluate(reactive)
                        .status())
                .isEqualTo(RestApiRuleSupport.SKIPPED);
        assertThat(reactive.evidence().requiredUnknown()).isFalse();
        assertThat(new ResponseStatusIgnoredWithResponseEntityRule()
                        .evaluate(context(SpringWebStack.REACTIVE, ReasonController.class))
                        .sampleViolations())
                .anyMatch(detail -> detail.contains("#envelope"));

        RestApiContext unknown = context(ReasonController.class);
        assertThat(new ResponseStatusReasonOnBodyHandlersRule()
                        .evaluate(unknown)
                        .status())
                .isEqualTo(RestApiRuleSupport.SKIPPED);
        assertThat(unknown.evidence().requiredUnknown()).isTrue();
    }

    // --- RAPI-RESP-011 -------------------------------------------------------------------------------------------

    @Test
    void optionalReadsAreReportedUnlessTheApplicationOwnsTheStatus() {
        RestApiRuleResultDto result = new OptionalReadsMapAbsenceRule().evaluate(context(OptionalReads.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.sampleViolations())
                .hasSize(2)
                .anyMatch(detail -> detail.contains("#find"))
                .anyMatch(detail -> detail.contains("#findAsync"))
                .noneMatch(detail -> detail.contains("#findEntity") || detail.contains("#save"));
    }

    // --- Fixes ---------------------------------------------------------------------------------------------------

    @Test
    void quarkusResponseStatusAndHeadersAreReadLikeSpringDeclarations() {
        RestApiContext context = context(QuarkusStatusResource.class);

        RestApiRuleResultDto creation = new CreationReturns201Rule().evaluate(context);
        assertThat(creation.sampleViolations()).singleElement().asString().contains("#addGizmo");

        assertThat(context.handlers())
                .filteredOn(handler -> handler.methodName().equals("createLocatedGizmo"))
                .singleElement()
                .satisfies(handler ->
                        assertThat(handler.declaresResponseHeader("Location")).isTrue());

        RestApiRuleResultDto retryAfter = new RetryAfterOnThrottlingResponsesRule().evaluate(context);
        assertThat(retryAfter.sampleViolations())
                .singleElement()
                .asString()
                .contains("#throttled", "TOO_MANY_REQUESTS");
    }

    @Test
    void aLeadingV3SegmentIsAVersionNotDocumentation() {
        RestApiRuleResultDto result = new ApiIsVersionedRule().evaluate(context(V3Api.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("1 of 2 API handler(s)", "#unversioned")
                .doesNotContain("#docs");
    }

    @Test
    void bytecodeParameterNamesAreUsedWhenPathVariableAndRequestParamOmitExplicitNames() {
        RestApiContext context = context(BytecodeNamedBindingsController.class);

        RestApiRuleResultDto pathVariables = new PathVariablesAreBoundRule().evaluate(context);
        assertThat(pathVariables.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(pathVariables.sampleViolations())
                .singleElement()
                .asString()
                .contains("#mismatchedPathVar", "[id]")
                .doesNotContain("#matchedPathVar");

        RestApiRuleResultDto pagination = new CollectionReadsArePaginatedRule().evaluate(context);
        assertThat(pagination.status()).isEqualTo(RestApiRuleSupport.PASS);

        RestApiRuleResultDto vocabulary = new ConsistentPaginationVocabularyRule().evaluate(context);
        assertThat(vocabulary.status()).isEqualTo(RestApiRuleSupport.PASS);
    }

    @Test
    void unwrapsPagedModelWindowHateoasAndUpperBoundedWildcards() {
        RestApiContext context = context(ModernSpringEnvelopesController.class, WildcardEntityDto.class);

        RestApiRuleResultDto untypedEnvelope = new NoUntypedResponseEntityRule().evaluate(context);
        assertThat(untypedEnvelope.status()).isEqualTo(RestApiRuleSupport.PASS);

        RestApiRuleResultDto entities = new NoEntitiesInResponsesRule().evaluate(context);
        assertThat(entities.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(entities.sampleViolations())
                .hasSize(3)
                .anyMatch(detail -> detail.contains("#pagedModelOfEntities"))
                .anyMatch(detail -> detail.contains("#windowOfEntities"))
                .anyMatch(detail -> detail.contains("#wildcardListOfEntities"));

        RestApiRuleResultDto pagination = new CollectionReadsArePaginatedRule().evaluate(context);
        assertThat(pagination.status()).isEqualTo(RestApiRuleSupport.PASS);

        RestApiRuleResultDto returnPaged = new ReturnPagedTypeRule().evaluate(context);
        assertThat(returnPaged.status()).isEqualTo(RestApiRuleSupport.PASS);
    }

    @Test
    void htmlViewControllersAreExcludedFromRestNamingVersioningAndOpenApiRules() {
        var model = RestApiHandlerModelBuilder.build(
                new ClassFileImporter().importClasses(HtmlViewController.class, CleanVersionedRestController.class));
        RestApiContext context = new RestApiContext(
                List.of(HtmlViewController.class.getPackageName()),
                model.controllers(),
                model.handlers(),
                model.exceptionHandlers(),
                true,
                false,
                model.hasExceptionHandling(),
                model.responseStatusExceptionClasses(),
                model.thrownExceptions(),
                model.framework());

        assertThat(new StateChangingHandlersNotOnGetRule().evaluate(context).status())
                .isEqualTo(RestApiRuleSupport.PASS);
        assertThat(new ResourcePathsAreNounsRule().evaluate(context).status()).isEqualTo(RestApiRuleSupport.PASS);
        assertThat(new PathSegmentsAreKebabCaseRule().evaluate(context).status())
                .isEqualTo(RestApiRuleSupport.PASS);
        assertThat(new ApiIsVersionedRule().evaluate(context).status()).isEqualTo(RestApiRuleSupport.PASS);
        assertThat(new MixedVersioningStrategiesRule().evaluate(context).status())
                .isEqualTo(RestApiRuleSupport.PASS);
    }

    @Test
    void duplicateRouteRuleNormalizesPathVariableNamesAndMediaTypes() {
        RestApiRuleResultDto result =
                new NoDuplicateRouteMappingsRule().evaluate(context(NormalizedDuplicateRoutesController.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .anyMatch(detail ->
                        detail.contains("/users/{*}") && detail.contains("#byId") && detail.contains("#byUserId"))
                .anyMatch(detail ->
                        detail.contains("/items") && detail.contains("#itemsLower") && detail.contains("#itemsUpper"))
                .noneMatch(detail -> detail.contains("#versionedOne") || detail.contains("#versionedTwo"));
    }

    @Test
    void stateChangingGetRuleDoesNotFlagPostPutOrPatchDomainNounPrefixes() {
        RestApiRuleResultDto result =
                new StateChangingHandlersNotOnGetRule().evaluate(context(DomainNounGetController.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.PASS);
    }

    @Test
    void optionalPrimitiveRuleFlagsRequestHeaderAndCookieValueButPreservesBooleanExemption() {
        RestApiRuleResultDto result =
                new OptionalPrimitiveRequestParamRule().evaluate(context(OptionalHeaderAndCookieController.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .hasSize(2)
                .anyMatch(detail -> detail.contains("#optionalHeaderInt"))
                .anyMatch(detail -> detail.contains("#optionalCookieLong"))
                .noneMatch(detail -> detail.contains("#optionalHeaderBoolean")
                        || detail.contains("#optionalCookieBoolean")
                        || detail.contains("#defaultedHeaderInt"));
    }

    @Test
    void declaredExceptionsRuleRecognizesFrameworkMappedExceptionSubclasses() {
        RestApiContext context = context(
                FrameworkExceptionSubclassController.class,
                CustomErrorResponseException.class,
                CustomResponseStatusException.class,
                CustomWebApplicationException.class,
                UnhandledDomainException.class,
                ReasonController.class);

        RestApiRuleResultDto result = new DeclaredExceptionsHaveHandlersRule().evaluate(context);
        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("UnhandledDomainException")
                .doesNotContain(
                        "CustomErrorResponseException",
                        "CustomResponseStatusException",
                        "CustomWebApplicationException");
    }

    // --- RAPI-MAP-012 --------------------------------------------------------------------------------------------

    @Test
    void unannotatedSpringScalarParametersMatchingPathTokensAreReported() {
        RestApiRuleResultDto result =
                new UnannotatedPathVariableParameterRule().evaluate(context(UnannotatedPathVarController.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations())
                .hasSize(4)
                .anyMatch(detail -> detail.contains("#getOrder") && detail.contains("[id]"))
                .anyMatch(detail -> detail.contains("#getByUuid") && detail.contains("[orderId]"))
                .anyMatch(detail -> detail.contains("#getOptionalId") && detail.contains("[id]"))
                .anyMatch(detail -> detail.contains("#getOpenApiDocumentedId") && detail.contains("[id]"))
                .noneMatch(detail -> detail.contains("#boundOrder")
                        || detail.contains("#explicitQuery")
                        || detail.contains("#modelAttributeComplex")
                        || detail.contains("#zoneIdContext")
                        || detail.contains("#clockContext"));
    }

    @Test
    void unannotatedScalarPathParameterRuleIsSkippedOnJaxRs() {
        assertThat(new UnannotatedPathVariableParameterRule()
                        .evaluate(context(QuarkusStatusResource.class))
                        .status())
                .isEqualTo(RestApiRuleSupport.SKIPPED);
    }

    // --- RAPI-MAP-013 --------------------------------------------------------------------------------------------

    @Test
    void classLevelRequestMappingMethodCombiningWithDifferentMethodVerbIsReported() {
        RestApiRuleResultDto result = new ConflictingClassAndMethodHttpMethodsRule()
                .evaluate(
                        context(ConflictingClassMethodMappingController.class, HeadClassMethodMappingController.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations())
                .hasSize(1)
                .singleElement()
                .asString()
                .contains("ConflictingClassMethodMappingController#createOrder")
                .contains("[GET]")
                .doesNotContain("#getOrder", "#inheritedVerb", "HeadClassMethodMappingController");
    }

    // --- RAPI-VALID-007 ------------------------------------------------------------------------------------------

    @Test
    void missingValidCascadeOnConstrainedNestedDtoFieldsIsReported() {
        RestApiContext context = context(
                NestedValidationController.class,
                BrokenOrderRequest.class,
                ValidOrderRequest.class,
                ConstrainedAddressDto.class,
                ConstrainedLineItemDto.class,
                UnconstrainedMetadataDto.class,
                IntermediateCustomerDto.class,
                CyclicNodeDto.class);
        RestApiRuleResultDto result = new NestedDtoValidationCascadeRule().evaluate(context);

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations())
                .hasSize(1)
                .singleElement()
                .asString()
                .contains("#createBroken")
                .contains("BrokenOrderRequest.shippingAddress")
                .contains("BrokenOrderRequest.items")
                .contains("BrokenOrderRequest.keyOnlyMap")
                .doesNotContain("BrokenOrderRequest.customer")
                .doesNotContain("metadata", "cycle", "#createValid");
    }

    // --- RAPI-VER-008 --------------------------------------------------------------------------------------------

    @Test
    void multipartAndFormHandlersRestrictingConsumesToJsonAreReported() {
        RestApiRuleResultDto result = new MultipartAndFormConsumesCompatibilityRule()
                .evaluate(context(MultipartConsumesController.class, JaxRsFormConsumesResource.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.sampleViolations())
                .hasSize(4)
                .anyMatch(detail -> detail.contains("MultipartConsumesController#uploadPart"))
                .anyMatch(detail -> detail.contains("MultipartConsumesController#uploadFile"))
                .anyMatch(detail -> detail.contains("MultipartConsumesController#uploadFileMapWithApplicationStar"))
                .anyMatch(detail -> detail.contains("JaxRsFormConsumesResource#submitForm"))
                .noneMatch(detail -> detail.contains("#uploadMultipartAllowed")
                        || detail.contains("#jsonOnlyEndpoint")
                        || detail.contains("#submitFormUrlEncoded"));
    }

    // --- RAPI-PAGE-004 -------------------------------------------------------------------------------------------

    @Test
    void directSpringDataPageReturnIsReportedUnlessViaDtoIsConfigured() {
        RestApiRuleResultDto withoutViaDto =
                new AvoidDirectSpringDataPageSerializationRule().evaluate(context(DirectPageController.class));

        assertThat(withoutViaDto.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(withoutViaDto.severity()).isEqualTo("LOW");
        assertThat(withoutViaDto.sampleViolations())
                .hasSize(1)
                .singleElement()
                .asString()
                .contains("#listPage")
                .doesNotContain("#listPagedModel", "#listSlice");

        RestApiRuleResultDto withViaDto = new AvoidDirectSpringDataPageSerializationRule()
                .evaluate(context(DirectPageController.class, ViaDtoWebConfig.class));
        assertThat(withViaDto.status()).isEqualTo(RestApiRuleSupport.PASS);

        RestApiContext withEnvViaDto = context(DirectPageController.class);
        withEnvViaDto.evidence().springDataPageViaDtoConfigured(true);
        assertThat(new AvoidDirectSpringDataPageSerializationRule()
                        .evaluate(withEnvViaDto)
                        .status())
                .isEqualTo(RestApiRuleSupport.PASS);
    }

    // --- HttpStatusNames 422 & RAPI-ERR-003 / RAPI-VER-001 / RAPI-VER-004 ----------------------------------------

    @Test
    void httpStatusNamesMaps422ToRfc9110UnprocessableContent() {
        assertThat(HttpStatusNames.name(422)).isEqualTo("UNPROCESSABLE_CONTENT");
        RestApiContext context = context(QuarkusUnprocessableResource.class);
        assertThat(context.handlers())
                .singleElement()
                .satisfies(handler -> assertThat(handler.responseStatusValue()).isEqualTo("UNPROCESSABLE_CONTENT"));
    }

    @Test
    void problemDetailRuleCoversJaxRsStructuredErrorBodiesAndSkipsHttpProblemProblemMediaAndRawResponse() {
        RestApiContext context = context(JaxRsExceptionMappersFixture.class, JaxRsRawResponseExceptionMapper.class);
        RestApiRuleResultDto result = new PreferProblemDetailRule().evaluate(context);

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("INFO");
        assertThat(result.sampleViolations())
                .hasSize(2)
                .anyMatch(detail -> detail.contains("#structuredErrorDto"))
                .anyMatch(detail -> detail.contains("#structuredRestResponse"))
                .noneMatch(detail -> detail.contains("#httpProblemMapper")
                        || detail.contains("#problemMediaTypeMapper")
                        || detail.contains("#voidMapper")
                        || detail.contains("#rawStringMapper")
                        || detail.contains("#toResponse"));
    }

    @Test
    void patchRuleFlagsOnlyUntypedOrRawPayloadsWithoutConcreteConsumes() {
        RestApiRuleResultDto result = new PatchUsesPatchMediaTypeRule().evaluate(context(PatchPayloadShapes.class));

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("INFO");
        assertThat(result.sampleViolations())
                .hasSize(4)
                .anyMatch(detail -> detail.contains("#rawStringPatch"))
                .anyMatch(detail -> detail.contains("#rawBytesPatch"))
                .anyMatch(detail -> detail.contains("#untypedMapPatch"))
                .anyMatch(detail -> detail.contains("#untypedObjectPatch"))
                .noneMatch(detail -> detail.contains("#bodylessPatch")
                        || detail.contains("#typedDtoPatch")
                        || detail.contains("#mergePatch")
                        || detail.contains("#jaxRsTypedPatch"));
    }

    // --- RFC 10008 HTTP QUERY (RAPI-MAP-014 & RAPI-RESP-005) -----------------------------------------------------

    @Test
    void rfc10008QueryHandlersRequireRequestBodyAndFlagDefaultVoidSpringQuery() {
        RestApiContext springContext = context(SpringQueryController.class);

        RestApiRuleResultDto mapResult = new QueryHandlersDeclareRequestBodyRule().evaluate(springContext);
        assertThat(mapResult.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(mapResult.severity()).isEqualTo("MEDIUM");
        assertThat(mapResult.sampleViolations())
                .hasSize(1)
                .singleElement()
                .asString()
                .contains("#bodylessQuery")
                .doesNotContain("#validQuery", "#entityQuery", "#voidQueryWithBody");

        RestApiRuleResultDto respResult = new VoidReadEndpointsReturnContentRule().evaluate(springContext);
        assertThat(respResult.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(respResult.severity()).isEqualTo("LOW");
        assertThat(respResult.sampleViolations())
                .hasSize(1)
                .singleElement()
                .asString()
                .contains("#voidQueryWithBody")
                .contains("QUERY declares no body");

        RestApiContext jaxRsContext = context(JaxRsQueryResource.class);
        RestApiRuleResultDto jaxRsMap = new QueryHandlersDeclareRequestBodyRule().evaluate(jaxRsContext);
        assertThat(jaxRsMap.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(jaxRsMap.sampleViolations())
                .singleElement()
                .asString()
                .contains("#jaxRsBodylessQuery")
                .doesNotContain("#jaxRsValidQuery", "#jaxRsVoidQuery");
        // JAX-RS void defaults to 204 No Content rather than Spring's 200 OK.
        assertThat(new VoidReadEndpointsReturnContentRule()
                        .evaluate(jaxRsContext)
                        .status())
                .isEqualTo(RestApiRuleSupport.PASS);
    }

    // --- RAPI-PAGE-005 -------------------------------------------------------------------------------------------

    @Test
    void rawPageSizeParametersWithoutUpperBoundAreReportedOnSpringAndJaxRs() {
        RestApiContext context = context(PageSizeBoundsController.class, JaxRsPageSizeBoundsResource.class);
        RestApiRuleResultDto result = new BoundedPageSizeParameterRule().evaluate(context);

        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("LOW");
        assertThat(result.sampleViolations())
                .hasSize(5)
                .anyMatch(detail -> detail.contains("#unboundedSize") && detail.contains("[size]"))
                .anyMatch(detail -> detail.contains("#unboundedPageSize") && detail.contains("[pageSize]"))
                .anyMatch(detail -> detail.contains("#unboundedQueryLimit") && detail.contains("[limit]"))
                .anyMatch(detail -> detail.contains("#jaxRsUnboundedSize") && detail.contains("[size]"))
                .anyMatch(detail -> detail.contains("#quarkusRestQueryUnboundedLimit") && detail.contains("[limit]"))
                .noneMatch(detail -> detail.contains("#boundedWithMax")
                        || detail.contains("#boundedWithDecimalMax")
                        || detail.contains("#boundedOptionalMax")
                        || detail.contains("#boundedMetaComposed")
                        || detail.contains("#springDataPageable")
                        || detail.contains("#singleItemWithLimitParam"));
    }

    // --- RAPI-VALID-008 ------------------------------------------------------------------------------------------

    @Test
    void kotlinRequestDtoParamOnlyConstraintsAreReportedWithoutRequiringClassLevelValidated(@TempDir Path tempDir)
            throws IOException {
        // 1. Real kotlinc-compiled KotlinOrderDto (@field:NotBlank) passes RAPI-VALID-008.
        RestApiContext fieldAnnotated = context(FieldTargetedKotlinDtoController.class, KotlinOrderDto.class);
        assertThat(new KotlinConstructorParameterConstraintTargetRule()
                        .evaluate(fieldAnnotated)
                        .status())
                .isEqualTo(RestApiRuleSupport.PASS);

        // 2. Transform real kotlinc KotlinOrderDto bytecode to mirror Kotlin's @param:NotBlank (parameter-only),
        //    @get:NotBlank (getter-targeted), and -Xannotation-default-target=param-property (param + field) forms.
        byte[] templateBytes;
        try (InputStream in = Objects.requireNonNull(KotlinOrderDto.class.getResourceAsStream(
                "/" + KotlinOrderDto.class.getName().replace('.', '/') + ".class"))) {
            templateBytes = in.readAllBytes();
        }
        String pkg = getClass().getPackageName();
        String internalPkg = pkg.replace('.', '/');
        writeClass(
                tempDir,
                internalPkg + "/ParamOnlyKotlinDto.class",
                retargetKotlinOrderDtoConstraint(
                        templateBytes, internalPkg + "/ParamOnlyKotlinDto", true, false, false));
        writeClass(
                tempDir,
                internalPkg + "/GetterTargetedKotlinDto.class",
                retargetKotlinOrderDtoConstraint(
                        templateBytes, internalPkg + "/GetterTargetedKotlinDto", true, false, true));
        writeClass(
                tempDir,
                internalPkg + "/ParamPropertyKotlinDto.class",
                retargetKotlinOrderDtoConstraint(
                        templateBytes, internalPkg + "/ParamPropertyKotlinDto", true, true, false));
        writeKotlinDtoController(tempDir, internalPkg);

        var imported = new ClassFileImporter().importPath(tempDir);
        var model = RestApiHandlerModelBuilder.build(imported);
        RestApiContext kotlinContext = new RestApiContext(
                List.of(pkg),
                model.controllers(),
                model.handlers(),
                model.exceptionHandlers(),
                false,
                false,
                model.hasExceptionHandling(),
                model.responseStatusExceptionClasses(),
                model.thrownExceptions(),
                model.framework());

        RestApiRuleResultDto result = new KotlinConstructorParameterConstraintTargetRule().evaluate(kotlinContext);
        assertThat(result.status()).isEqualTo(RestApiRuleSupport.VIOLATION);
        assertThat(result.severity()).isEqualTo("HIGH");
        assertThat(result.violationCount()).isEqualTo(1);
        assertThat(result.sampleViolations())
                .singleElement()
                .asString()
                .contains("GeneratedKotlinDtoController#createParamOnly")
                .contains("ParamOnlyKotlinDto.customer (@NotBlank)")
                .doesNotContain("#createGetterTargeted", "#createParamProperty", "#createUnvalidated");
    }

    private static RestApiContext context(Class<?>... types) {
        return context(SpringWebStack.UNKNOWN, types);
    }

    private static RestApiContext context(SpringWebStack stack, Class<?>... types) {
        var model = RestApiHandlerModelBuilder.build(new ClassFileImporter().importClasses(types));
        RestApiContext context = new RestApiContext(
                List.of(types[0].getPackageName()),
                model.controllers(),
                model.handlers(),
                model.exceptionHandlers(),
                false,
                false,
                model.hasExceptionHandling(),
                model.responseStatusExceptionClasses(),
                model.thrownExceptions(),
                model.framework());
        context.evidence().springWebStack(stack);
        return context;
    }

    record Payload(String value) {}

    @RestController
    static class TwoBodies {
        @PostMapping("/transfers")
        String transfer(@RequestBody Payload from, @RequestBody Payload to) {
            return "";
        }

        @PostMapping("/single")
        String single(@RequestBody Payload payload) {
            return "";
        }

        @PostMapping(value = "/form", consumes = "application/x-www-form-urlencoded")
        String form(@RequestBody Map<String, String> first, @RequestBody Map<String, String> second) {
            return "";
        }
    }

    @RestController
    @RequestMapping(value = "/orders", consumes = "application/json")
    static class ClassLevelConsumes {
        @GetMapping
        List<Payload> list() {
            return List.of();
        }

        @DeleteMapping("/{id}")
        void remove() {}

        @PostMapping
        Payload create(@RequestBody Payload payload) {
            return payload;
        }

        @PutMapping("/{id}")
        Payload replace(@RequestBody Payload payload) {
            return payload;
        }
    }

    @RestController
    static class MethodLevelConsumes {
        @GetMapping(value = "/search", consumes = "application/json")
        List<Payload> search() {
            return List.of();
        }

        @GetMapping(value = "/optional-body", consumes = "application/json")
        List<Payload> optionalBody(@RequestBody(required = false) Payload filter) {
            return List.of();
        }
    }

    @RestController
    static class TolerantConsumes {
        @GetMapping(value = "/any", consumes = "*/*")
        String any() {
            return "";
        }

        @GetMapping(
                value = "/application",
                consumes = {"application/json", "application/*"})
        String application() {
            return "";
        }

        @GetMapping(value = "/negated", consumes = "!text/plain")
        String negated() {
            return "";
        }

        @GetMapping(value = "/raw", consumes = "application/json")
        String raw(InputStream body) {
            return "";
        }

        @GetMapping(value = "/entity", consumes = "application/json")
        String entity(HttpEntity<String> body) {
            return "";
        }
    }

    @RestController
    static class ContentTypeDispatch {
        @GetMapping(value = "/reports", consumes = "application/json")
        String json() {
            return "";
        }

        @GetMapping("/reports")
        String plain() {
            return "";
        }
    }

    @RestController
    static class PartialContentTypeDispatch {
        @GetMapping(
                value = {"/strict", "/open"},
                consumes = "application/json")
        String json() {
            return "";
        }

        @GetMapping(value = "/strict", consumes = "application/xml")
        String xml() {
            return "";
        }

        @GetMapping("/open")
        String fallback() {
            return "";
        }
    }

    @RestController
    static class BodyDispatch {
        @GetMapping(
                path = {"/required", "/stream", "/optional"},
                consumes = "application/json",
                produces = "application/json")
        String list() {
            return "[]";
        }

        @GetMapping(path = "/required", consumes = "application/json", produces = "text/plain")
        String required(@RequestBody String body) {
            return body;
        }

        @GetMapping(path = "/stream", consumes = "application/xml")
        String stream(InputStream body) {
            return "";
        }

        @GetMapping(path = "/optional", consumes = "application/json", produces = "text/plain")
        String optional(@RequestBody(required = false) String body) {
            return "ok";
        }
    }

    @RestController
    static class MethodDispatch {
        @RequestMapping(
                path = "/reports",
                method = org.springframework.web.bind.annotation.RequestMethod.HEAD,
                consumes = "application/json")
        void head() {}

        @GetMapping("/reports")
        String read() {
            return "";
        }

        @DeleteMapping(
                path = {"/reports", "/any"},
                consumes = "application/json")
        void delete() {}

        @RequestMapping("/any")
        void any() {}
    }

    @RestController
    static class MultiRouteConsumes {
        @GetMapping(
                path = {"/primary", "/alias"},
                consumes = "application/json")
        String read() {
            return "";
        }
    }

    @RestController
    static class ReasonController {
        @PostMapping("/created")
        @ResponseStatus(code = HttpStatus.CREATED, reason = "Created")
        Payload created() {
            return new Payload("x");
        }

        @GetMapping("/envelope")
        @ResponseStatus(code = HttpStatus.OK, reason = "Fine")
        ResponseEntity<Payload> envelope() {
            return ResponseEntity.ok(new Payload("x"));
        }

        @DeleteMapping("/deleted")
        @ResponseStatus(code = HttpStatus.NO_CONTENT, reason = "Deleted")
        void deleted() {}

        @GetMapping("/plain")
        @ResponseStatus(HttpStatus.ACCEPTED)
        Payload plain() {
            return new Payload("x");
        }

        @ExceptionHandler(IllegalStateException.class)
        @ResponseStatus(code = HttpStatus.CONFLICT, reason = "Conflict")
        ProblemDetail onFailure() {
            return ProblemDetail.forStatus(HttpStatus.CONFLICT);
        }
    }

    @RestController
    static class OptionalReads {
        @GetMapping("/items/{id}")
        Optional<Payload> find() {
            return Optional.empty();
        }

        @GetMapping("/async/{id}")
        CompletableFuture<Optional<Payload>> findAsync() {
            return CompletableFuture.completedFuture(Optional.empty());
        }

        @GetMapping("/entities/{id}")
        ResponseEntity<Optional<Payload>> findEntity() {
            return ResponseEntity.ok(Optional.empty());
        }

        @PostMapping("/items")
        Optional<Payload> save() {
            return Optional.empty();
        }

        @GetMapping("/reactive/{id}")
        Mono<Payload> reactive() {
            return Mono.empty();
        }
    }

    @RestController
    static class V3Api {
        @GetMapping("/v3/orders")
        String versioned() {
            return "";
        }

        @GetMapping("/orders")
        String unversioned() {
            return "";
        }

        @GetMapping("/v3/api-docs")
        String docs() {
            return "";
        }
    }

    @RestController
    static class BytecodeNamedBindingsController {
        @GetMapping("/users/{userId}")
        Payload mismatchedPathVar(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }

        @GetMapping("/users/{id}")
        Payload matchedPathVar(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }

        @GetMapping("/users")
        List<Payload> paginatedByMethodParams(
                @org.springframework.web.bind.annotation.RequestParam int page,
                @org.springframework.web.bind.annotation.RequestParam int size) {
            return List.of();
        }

        @GetMapping("/users/recent")
        List<Payload> standaloneLimit(@org.springframework.web.bind.annotation.RequestParam int limit) {
            return List.of();
        }
    }

    @jakarta.persistence.Entity
    static class WildcardEntityDto {
        public String id;
    }

    @RestController
    static class ModernSpringEnvelopesController {
        @GetMapping("/bounded-wildcard")
        ResponseEntity<? extends Payload> boundedWildcard() {
            return ResponseEntity.ok(new Payload("ok"));
        }

        @GetMapping("/paged-model-dto")
        org.springframework.data.web.PagedModel<Payload> pagedModelOfDtos(
                org.springframework.data.domain.Pageable pageable) {
            return null;
        }

        @GetMapping("/paged-model-entity")
        org.springframework.data.web.PagedModel<WildcardEntityDto> pagedModelOfEntities(
                org.springframework.data.domain.Pageable pageable) {
            return null;
        }

        @GetMapping("/window-entity")
        org.springframework.data.domain.Window<WildcardEntityDto> windowOfEntities(
                org.springframework.data.domain.ScrollPosition position, org.springframework.data.domain.Limit limit) {
            return null;
        }

        @GetMapping("/scroll-list")
        List<Payload> scrollList(
                org.springframework.data.domain.ScrollPosition position, org.springframework.data.domain.Limit limit) {
            return List.of();
        }

        @GetMapping("/wildcard-entities")
        List<? extends WildcardEntityDto> wildcardListOfEntities(
                @org.springframework.web.bind.annotation.RequestParam int page,
                @org.springframework.web.bind.annotation.RequestParam int size) {
            return List.of();
        }
    }

    @org.springframework.stereotype.Controller
    static class HtmlViewController {
        @GetMapping("/users/createUser")
        String createUserForm() {
            return "users/create";
        }

        @GetMapping("/user_list")
        List<String> modelAttributes() {
            return List.of();
        }
    }

    @RestController
    @io.swagger.v3.oas.annotations.tags.Tag(name = "orders")
    static class CleanVersionedRestController {
        @GetMapping("/v1/orders/{id}")
        @io.swagger.v3.oas.annotations.Operation(summary = "Get order")
        Payload getOrder(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }
    }

    @RestController
    static class NormalizedDuplicateRoutesController {
        @GetMapping("/users/{id}")
        Payload byId(@org.springframework.web.bind.annotation.PathVariable("id") String id) {
            return new Payload(id);
        }

        @GetMapping("/users/{userId}")
        Payload byUserId(@org.springframework.web.bind.annotation.PathVariable("userId") String userId) {
            return new Payload(userId);
        }

        @GetMapping(
                value = {"/items", "/items-alt"},
                produces = "application/json")
        Payload itemsLower() {
            return new Payload("1");
        }

        @GetMapping(value = "/items", produces = "APPLICATION/JSON;charset=UTF-8")
        Payload itemsUpper() {
            return new Payload("2");
        }

        @GetMapping(
                value = {"/versioned", "/versioned-alt"},
                produces = "application/json;version=1")
        Payload versionedOne() {
            return new Payload("v1");
        }

        @GetMapping(value = "/versioned", produces = "application/json;version=2")
        Payload versionedTwo() {
            return new Payload("v2");
        }
    }

    @RestController
    static class DomainNounGetController {
        @GetMapping("/posts/{id}/comments")
        List<Payload> postComments(
                @org.springframework.web.bind.annotation.PathVariable String id,
                org.springframework.data.domain.Pageable pageable) {
            return List.of();
        }

        @GetMapping("/releases/{id}/patch-notes")
        Payload patchNotes(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }

        @GetMapping("/options/{id}")
        Payload putOptions(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }
    }

    @RestController
    static class OptionalHeaderAndCookieController {
        @GetMapping("/header-int")
        Payload optionalHeaderInt(
                @org.springframework.web.bind.annotation.RequestHeader(required = false) int version) {
            return new Payload(String.valueOf(version));
        }

        @GetMapping("/cookie-long")
        Payload optionalCookieLong(
                @org.springframework.web.bind.annotation.CookieValue(required = false) long sessionId) {
            return new Payload(String.valueOf(sessionId));
        }

        @GetMapping("/header-bool")
        Payload optionalHeaderBoolean(
                @org.springframework.web.bind.annotation.RequestHeader(required = false) boolean debug) {
            return new Payload(String.valueOf(debug));
        }

        @GetMapping("/cookie-bool")
        Payload optionalCookieBoolean(
                @org.springframework.web.bind.annotation.CookieValue(required = false) boolean consent) {
            return new Payload(String.valueOf(consent));
        }

        @GetMapping("/header-default")
        Payload defaultedHeaderInt(
                @org.springframework.web.bind.annotation.RequestHeader(required = false, defaultValue = "1")
                        int version) {
            return new Payload(String.valueOf(version));
        }
    }

    static class CustomErrorResponseException extends org.springframework.web.ErrorResponseException {
        CustomErrorResponseException() {
            super(HttpStatus.NOT_FOUND);
        }
    }

    static class CustomResponseStatusException extends org.springframework.web.server.ResponseStatusException {
        CustomResponseStatusException() {
            super(HttpStatus.BAD_REQUEST);
        }
    }

    static class CustomWebApplicationException extends jakarta.ws.rs.WebApplicationException {}

    static class UnhandledDomainException extends RuntimeException {}

    @RestController
    static class FrameworkExceptionSubclassController {
        @GetMapping("/error-response-ex")
        Payload throwsErrorResponse() throws CustomErrorResponseException {
            return new Payload("ok");
        }

        @GetMapping("/response-status-ex")
        Payload throwsResponseStatus() throws CustomResponseStatusException {
            return new Payload("ok");
        }

        @GetMapping("/jaxrs-web-ex")
        Payload throwsWebApp() throws CustomWebApplicationException {
            return new Payload("ok");
        }

        @GetMapping("/unhandled-ex")
        Payload throwsUnhandled() throws UnhandledDomainException {
            return new Payload("ok");
        }
    }

    record ComplexFilter(String id, String status) {}

    @RestController
    static class UnannotatedPathVarController {
        @GetMapping("/orders/{id}")
        Payload getOrder(Long id) {
            return new Payload(String.valueOf(id));
        }

        @GetMapping("/orders/uuid/{orderId}")
        Payload getByUuid(java.util.UUID orderId) {
            return new Payload(orderId.toString());
        }

        @GetMapping("/orders/bound/{id}")
        Payload boundOrder(@org.springframework.web.bind.annotation.PathVariable Long id) {
            return new Payload(String.valueOf(id));
        }

        @GetMapping("/orders/query/{id}")
        Payload explicitQuery(
                @org.springframework.web.bind.annotation.PathVariable("id") Long pathId,
                @org.springframework.web.bind.annotation.RequestParam Long id) {
            return new Payload(pathId + ":" + id);
        }

        @GetMapping("/orders/model/{filter}")
        Payload modelAttributeComplex(ComplexFilter filter) {
            return new Payload(filter.id());
        }

        @GetMapping("/orders/zone/{zoneId}")
        Payload zoneIdContext(java.time.ZoneId zoneId) {
            return new Payload(zoneId.getId());
        }

        @GetMapping("/orders/clock/{clock}")
        Payload clockContext(java.time.Clock clock) {
            return new Payload(clock.toString());
        }

        @GetMapping("/orders/opt/{id}")
        Payload getOptionalId(Optional<Long> id) {
            return new Payload(id.map(String::valueOf).orElse(""));
        }

        @GetMapping("/orders/openapi/{id}")
        Payload getOpenApiDocumentedId(@io.swagger.v3.oas.annotations.Parameter(description = "Order id") Long id) {
            return new Payload(String.valueOf(id));
        }
    }

    @RestController
    @RequestMapping(path = "/orders", method = org.springframework.web.bind.annotation.RequestMethod.GET)
    static class ConflictingClassMethodMappingController {
        @GetMapping("/{id}")
        Payload getOrder(@org.springframework.web.bind.annotation.PathVariable String id) {
            return new Payload(id);
        }

        @PostMapping
        Payload createOrder(@RequestBody Payload payload) {
            return payload;
        }

        @RequestMapping("/inherited")
        Payload inheritedVerb() {
            return new Payload("ok");
        }
    }

    @RestController
    @RequestMapping(path = "/orders-head", method = org.springframework.web.bind.annotation.RequestMethod.HEAD)
    static class HeadClassMethodMappingController {
        @GetMapping
        Payload getCoversImplicitHead() {
            return new Payload("ok");
        }
    }

    record ConstrainedAddressDto(
            @jakarta.validation.constraints.NotBlank String street) {}

    record ConstrainedLineItemDto(
            @jakarta.validation.constraints.NotNull String sku) {}

    record UnconstrainedMetadataDto(String source) {}

    record IntermediateCustomerDto(ConstrainedAddressDto address) {}

    record CyclicNodeDto(String name, CyclicNodeDto parent) {}

    record BrokenOrderRequest(
            @jakarta.validation.constraints.NotBlank String customerId,
            ConstrainedAddressDto shippingAddress,
            List<ConstrainedLineItemDto> items,
            Map<@jakarta.validation.Valid ConstrainedAddressDto, ConstrainedLineItemDto> keyOnlyMap,
            IntermediateCustomerDto customer,
            UnconstrainedMetadataDto metadata,
            CyclicNodeDto cycle) {}

    record ValidOrderRequest(
            @jakarta.validation.constraints.NotBlank String customerId,
            @jakarta.validation.Valid ConstrainedAddressDto shippingAddress,
            List<@jakarta.validation.Valid ConstrainedLineItemDto> items,
            Map<@jakarta.validation.Valid ConstrainedAddressDto, @jakarta.validation.Valid ConstrainedLineItemDto>
                    bothValidMap,
            UnconstrainedMetadataDto metadata,
            CyclicNodeDto cycle) {}

    @RestController
    static class NestedValidationController {
        @PostMapping("/orders/broken")
        Payload createBroken(@jakarta.validation.Valid @RequestBody BrokenOrderRequest request) {
            return new Payload(request.customerId());
        }

        @PostMapping("/orders/valid")
        Payload createValid(@jakarta.validation.Valid @RequestBody ValidOrderRequest request) {
            return new Payload(request.customerId());
        }
    }

    @RestController
    @RequestMapping(path = "/uploads", consumes = "application/json")
    static class MultipartConsumesController {
        @PostMapping("/part")
        Payload uploadPart(@org.springframework.web.bind.annotation.RequestPart("file") byte[] file) {
            return new Payload(String.valueOf(file.length));
        }

        @PostMapping("/file")
        Payload uploadFile(org.springframework.web.multipart.MultipartFile file) {
            return new Payload(file.getName());
        }

        @PostMapping(path = "/file-map", consumes = "application/*")
        Payload uploadFileMapWithApplicationStar(
                @org.springframework.web.bind.annotation.RequestParam
                        Map<String, org.springframework.web.multipart.MultipartFile> files) {
            return new Payload(String.valueOf(files.size()));
        }

        @PostMapping(path = "/multipart-ok", consumes = "multipart/form-data")
        Payload uploadMultipartAllowed(@org.springframework.web.bind.annotation.RequestPart("file") byte[] file) {
            return new Payload(String.valueOf(file.length));
        }

        @PostMapping("/json-only")
        Payload jsonOnlyEndpoint(@RequestBody Payload payload) {
            return payload;
        }
    }

    @jakarta.ws.rs.Path("/forms")
    @jakarta.ws.rs.Consumes("application/json")
    static class JaxRsFormConsumesResource {
        @jakarta.ws.rs.POST
        @jakarta.ws.rs.Path("/broken")
        public String submitForm(@jakarta.ws.rs.FormParam("name") String name) {
            return name;
        }

        @jakarta.ws.rs.POST
        @jakarta.ws.rs.Path("/valid")
        @jakarta.ws.rs.Consumes("application/x-www-form-urlencoded")
        public String submitFormUrlEncoded(@jakarta.ws.rs.FormParam("name") String name) {
            return name;
        }
    }

    @RestController
    static class DirectPageController {
        @GetMapping("/page")
        org.springframework.data.domain.Page<Payload> listPage(org.springframework.data.domain.Pageable pageable) {
            return org.springframework.data.domain.Page.empty(pageable);
        }

        @GetMapping("/paged-model")
        org.springframework.data.web.PagedModel<Payload> listPagedModel(
                org.springframework.data.domain.Pageable pageable) {
            return null;
        }

        @GetMapping("/slice")
        org.springframework.data.domain.Slice<Payload> listSlice(org.springframework.data.domain.Pageable pageable) {
            return org.springframework.data.domain.Page.empty(pageable);
        }
    }

    @org.springframework.data.web.config.EnableSpringDataWebSupport(
            pageSerializationMode =
                    org.springframework.data.web.config.EnableSpringDataWebSupport.PageSerializationMode.VIA_DTO)
    static class ViaDtoWebConfig {}

    @jakarta.ws.rs.Path("/unprocessable")
    static class QuarkusUnprocessableResource {
        @jakarta.ws.rs.POST
        @org.jboss.resteasy.reactive.ResponseStatus(422)
        public Payload reject(@RequestBody Payload payload) {
            return payload;
        }
    }

    record HttpProblem(int status, String title) {}

    static class JaxRsExceptionMappersFixture {
        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(IllegalArgumentException.class)
        public Payload structuredErrorDto(IllegalArgumentException ex) {
            return new Payload(ex.getMessage());
        }

        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(IllegalStateException.class)
        public org.jboss.resteasy.reactive.RestResponse<Payload> structuredRestResponse(IllegalStateException ex) {
            return null;
        }

        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(UnsupportedOperationException.class)
        public HttpProblem httpProblemMapper(UnsupportedOperationException ex) {
            return new HttpProblem(501, ex.getMessage());
        }

        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(SecurityException.class)
        @jakarta.ws.rs.Produces("application/problem+json")
        public Payload problemMediaTypeMapper(SecurityException ex) {
            return new Payload(ex.getMessage());
        }

        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(NullPointerException.class)
        public void voidMapper(NullPointerException ex) {}

        @org.jboss.resteasy.reactive.server.ServerExceptionMapper(IndexOutOfBoundsException.class)
        public String rawStringMapper(IndexOutOfBoundsException ex) {
            return ex.getMessage();
        }
    }

    @jakarta.ws.rs.ext.Provider
    static class JaxRsRawResponseExceptionMapper implements jakarta.ws.rs.ext.ExceptionMapper<RuntimeException> {
        @Override
        public jakarta.ws.rs.core.Response toResponse(RuntimeException exception) {
            return jakarta.ws.rs.core.Response.serverError().build();
        }
    }

    @RestController
    static class PatchPayloadShapes {
        @org.springframework.web.bind.annotation.PatchMapping("/raw-string")
        Payload rawStringPatch(@RequestBody String patch) {
            return new Payload(patch);
        }

        @org.springframework.web.bind.annotation.PatchMapping("/raw-bytes")
        Payload rawBytesPatch(@RequestBody byte[] patch) {
            return new Payload(String.valueOf(patch.length));
        }

        @org.springframework.web.bind.annotation.PatchMapping("/untyped-map")
        Payload untypedMapPatch(@RequestBody Map<String, Object> patch) {
            return new Payload(patch.toString());
        }

        @org.springframework.web.bind.annotation.PatchMapping("/untyped-object")
        Payload untypedObjectPatch(@RequestBody Object patch) {
            return new Payload(String.valueOf(patch));
        }

        @org.springframework.web.bind.annotation.PatchMapping("/bodyless")
        void bodylessPatch() {}

        @org.springframework.web.bind.annotation.PatchMapping("/typed-dto")
        Payload typedDtoPatch(@RequestBody Payload patch) {
            return patch;
        }

        @org.springframework.web.bind.annotation.PatchMapping(
                value = "/merge",
                consumes = "application/merge-patch+json")
        Payload mergePatch(@RequestBody String patch) {
            return new Payload(patch);
        }
    }

    @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @jakarta.ws.rs.HttpMethod("QUERY")
    @interface JaxRsQuery {}

    @RestController
    static class SpringQueryController {
        @RequestMapping(
                path = "/orders/query-empty",
                method = org.springframework.web.bind.annotation.RequestMethod.QUERY)
        List<Payload> bodylessQuery(@org.springframework.web.bind.annotation.RequestParam String q) {
            return List.of(new Payload(q));
        }

        @RequestMapping(
                path = "/orders/query-valid",
                method = org.springframework.web.bind.annotation.RequestMethod.QUERY)
        List<Payload> validQuery(@RequestBody Payload filter, org.springframework.data.domain.Pageable pageable) {
            return List.of(filter);
        }

        @RequestMapping(
                path = "/orders/query-entity",
                method = org.springframework.web.bind.annotation.RequestMethod.QUERY)
        Payload entityQuery(HttpEntity<Payload> entity) {
            return entity.getBody();
        }

        @RequestMapping(
                path = "/orders/query-void",
                method = org.springframework.web.bind.annotation.RequestMethod.QUERY)
        void voidQueryWithBody(@RequestBody Payload filter) {}
    }

    @jakarta.ws.rs.Path("/jaxrs-queries")
    static class JaxRsQueryResource {
        @JaxRsQuery
        @jakarta.ws.rs.Path("/empty")
        public Payload jaxRsBodylessQuery(@jakarta.ws.rs.QueryParam("q") String q) {
            return new Payload(q);
        }

        @JaxRsQuery
        @jakarta.ws.rs.Path("/valid")
        public Payload jaxRsValidQuery(Payload filter) {
            return filter;
        }

        @JaxRsQuery
        @jakarta.ws.rs.Path("/void")
        public void jaxRsVoidQuery(Payload filter) {}
    }

    @java.lang.annotation.Target(java.lang.annotation.ElementType.PARAMETER)
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    @jakarta.validation.constraints.Max(100)
    @interface MaxHundred {}

    @RestController
    static class PageSizeBoundsController {
        @GetMapping("/items/unbounded-size")
        List<Payload> unboundedSize(
                @org.springframework.web.bind.annotation.RequestParam int page,
                @org.springframework.web.bind.annotation.RequestParam int size) {
            return List.of();
        }

        @GetMapping("/items/unbounded-page-size")
        List<Payload> unboundedPageSize(@org.springframework.web.bind.annotation.RequestParam Integer pageSize) {
            return List.of();
        }

        @RequestMapping(
                path = "/items/query-unbounded-limit",
                method = org.springframework.web.bind.annotation.RequestMethod.QUERY)
        List<Payload> unboundedQueryLimit(
                @RequestBody Payload filter, @org.springframework.web.bind.annotation.RequestParam int limit) {
            return List.of(filter);
        }

        @GetMapping("/items/bounded-max")
        List<Payload> boundedWithMax(
                @jakarta.validation.constraints.Max(100) @org.springframework.web.bind.annotation.RequestParam
                        int size) {
            return List.of();
        }

        @GetMapping("/items/bounded-decimal-max")
        List<Payload> boundedWithDecimalMax(
                @jakarta.validation.constraints.DecimalMax("50") @org.springframework.web.bind.annotation.RequestParam
                        int limit) {
            return List.of();
        }

        @GetMapping("/items/bounded-optional")
        List<Payload> boundedOptionalMax(
                @org.springframework.web.bind.annotation.RequestParam
                        Optional<@jakarta.validation.constraints.Max(100) Integer> size) {
            return List.of();
        }

        @GetMapping("/items/bounded-meta")
        List<Payload> boundedMetaComposed(@MaxHundred @org.springframework.web.bind.annotation.RequestParam int size) {
            return List.of();
        }

        @GetMapping("/items/pageable")
        org.springframework.data.web.PagedModel<Payload> springDataPageable(
                org.springframework.data.domain.Pageable pageable) {
            return null;
        }

        @GetMapping("/items/single")
        Payload singleItemWithLimitParam(@org.springframework.web.bind.annotation.RequestParam int limit) {
            return new Payload(String.valueOf(limit));
        }
    }

    @jakarta.ws.rs.Path("/jaxrs-items")
    static class JaxRsPageSizeBoundsResource {
        @jakarta.ws.rs.GET
        @jakarta.ws.rs.Path("/query-param")
        public List<Payload> jaxRsUnboundedSize(@jakarta.ws.rs.QueryParam("size") int size) {
            return List.of();
        }

        @jakarta.ws.rs.GET
        @jakarta.ws.rs.Path("/rest-query")
        public List<Payload> quarkusRestQueryUnboundedLimit(@org.jboss.resteasy.reactive.RestQuery int limit) {
            return List.of();
        }
    }

    @RestController
    static class FieldTargetedKotlinDtoController {
        @PostMapping("/kotlin-orders")
        Payload create(@jakarta.validation.Valid @RequestBody KotlinOrderDto dto) {
            return new Payload(dto.getCustomer());
        }
    }

    private static void writeClass(Path root, String relativePath, byte[] bytes) throws IOException {
        Path target = root.resolve(relativePath);
        Files.createDirectories(target.getParent());
        Files.write(target, bytes);
    }

    private static byte[] retargetKotlinOrderDtoConstraint(
            byte[] templateBytes,
            String targetInternalName,
            boolean onConstructorParam,
            boolean onField,
            boolean onGetter) {
        String sourceInternalName = KotlinOrderDto.class.getName().replace('.', '/');
        String notBlankDesc = "Ljakarta/validation/constraints/NotBlank;";
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(templateBytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9, writer) {
                            @Override
                            public void visit(
                                    int version,
                                    int access,
                                    String name,
                                    String signature,
                                    String superName,
                                    String[] interfaces) {
                                super.visit(version, access, targetInternalName, signature, superName, interfaces);
                            }

                            @Override
                            public FieldVisitor visitField(
                                    int access, String name, String descriptor, String signature, Object value) {
                                FieldVisitor fv = super.visitField(access, name, descriptor, signature, value);
                                return new FieldVisitor(Opcodes.ASM9, fv) {
                                    @Override
                                    public AnnotationVisitor visitAnnotation(String desc, boolean visible) {
                                        if (notBlankDesc.equals(desc) && !onField) {
                                            return null;
                                        }
                                        return super.visitAnnotation(desc, visible);
                                    }
                                };
                            }

                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String descriptor, String signature, String[] exceptions) {
                                String remappedDesc = descriptor.replace(sourceInternalName, targetInternalName);
                                String remappedSig = signature == null
                                        ? null
                                        : signature.replace(sourceInternalName, targetInternalName);
                                MethodVisitor mv =
                                        super.visitMethod(access, name, remappedDesc, remappedSig, exceptions);
                                return new MethodVisitor(Opcodes.ASM9, mv) {
                                    @Override
                                    public void visitCode() {
                                        if ("<init>".equals(name)
                                                && "(JLjava/lang/String;)V".equals(descriptor)
                                                && onConstructorParam) {
                                            super.visitAnnotableParameterCount(2, true);
                                            AnnotationVisitor av =
                                                    super.visitParameterAnnotation(1, notBlankDesc, true);
                                            if (av != null) {
                                                av.visitEnd();
                                            }
                                        }
                                        if ("getCustomer".equals(name) && onGetter) {
                                            AnnotationVisitor av = super.visitAnnotation(notBlankDesc, true);
                                            if (av != null) {
                                                av.visitEnd();
                                            }
                                        }
                                        super.visitCode();
                                    }

                                    @Override
                                    public void visitTypeInsn(int opcode, String type) {
                                        super.visitTypeInsn(
                                                opcode, sourceInternalName.equals(type) ? targetInternalName : type);
                                    }

                                    @Override
                                    public void visitFieldInsn(
                                            int opcode, String owner, String fieldName, String fieldDesc) {
                                        super.visitFieldInsn(
                                                opcode,
                                                sourceInternalName.equals(owner) ? targetInternalName : owner,
                                                fieldName,
                                                fieldDesc.replace(sourceInternalName, targetInternalName));
                                    }

                                    @Override
                                    public void visitMethodInsn(
                                            int opcode,
                                            String owner,
                                            String methodName,
                                            String methodDesc,
                                            boolean isInterface) {
                                        super.visitMethodInsn(
                                                opcode,
                                                sourceInternalName.equals(owner) ? targetInternalName : owner,
                                                methodName,
                                                methodDesc.replace(sourceInternalName, targetInternalName),
                                                isInterface);
                                    }

                                    @Override
                                    public void visitLocalVariable(
                                            String localName,
                                            String localDesc,
                                            String localSig,
                                            com.tngtech.archunit.thirdparty.org.objectweb.asm.Label start,
                                            com.tngtech.archunit.thirdparty.org.objectweb.asm.Label end,
                                            int index) {
                                        super.visitLocalVariable(
                                                localName,
                                                localDesc.replace(sourceInternalName, targetInternalName),
                                                localSig,
                                                start,
                                                end,
                                                index);
                                    }
                                };
                            }
                        },
                        0);
        return writer.toByteArray();
    }

    private static void writeKotlinDtoController(Path tempDir, String internalPkg) throws IOException {
        String controllerInternal = internalPkg + "/GeneratedKotlinDtoController";
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, controllerInternal, null, "java/lang/Object", null);
        cw.visitAnnotation("Lorg/springframework/web/bind/annotation/RestController;", true)
                .visitEnd();

        MethodVisitor init = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(Opcodes.RETURN);
        init.visitMaxs(1, 1);
        init.visitEnd();

        addPostDtoEndpoint(cw, "createParamOnly", "/param-only", "L" + internalPkg + "/ParamOnlyKotlinDto;", true);
        addPostDtoEndpoint(
                cw, "createGetterTargeted", "/getter-targeted", "L" + internalPkg + "/GetterTargetedKotlinDto;", true);
        addPostDtoEndpoint(
                cw, "createParamProperty", "/param-property", "L" + internalPkg + "/ParamPropertyKotlinDto;", true);
        addPostDtoEndpoint(cw, "createUnvalidated", "/unvalidated", "L" + internalPkg + "/ParamOnlyKotlinDto;", false);

        cw.visitEnd();
        writeClass(tempDir, controllerInternal + ".class", cw.toByteArray());
    }

    private static void addPostDtoEndpoint(
            ClassWriter cw, String methodName, String path, String dtoDescriptor, boolean validAnnotated) {
        MethodVisitor mv =
                cw.visitMethod(Opcodes.ACC_PUBLIC, methodName, "(" + dtoDescriptor + ")Ljava/lang/String;", null, null);
        AnnotationVisitor post = mv.visitAnnotation("Lorg/springframework/web/bind/annotation/PostMapping;", true);
        AnnotationVisitor values = post.visitArray("value");
        values.visit(null, path);
        values.visitEnd();
        post.visitEnd();
        mv.visitAnnotableParameterCount(1, true);
        mv.visitParameterAnnotation(0, "Lorg/springframework/web/bind/annotation/RequestBody;", true)
                .visitEnd();
        if (validAnnotated) {
            mv.visitParameterAnnotation(0, "Ljakarta/validation/Valid;", true).visitEnd();
        }
        mv.visitCode();
        mv.visitLdcInsn("ok");
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(1, 2);
        mv.visitEnd();
    }
}
