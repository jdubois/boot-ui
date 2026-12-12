package io.github.jdubois.bootui.engine.restapi;

import java.util.List;

/**
 * Bounded, read-only snapshot of the host application's web layer, derived once per scan from the
 * imported {@link com.tngtech.archunit.core.domain.JavaClasses}. Rules operate on these records
 * instead of re-walking ArchUnit, so a single rule can never trip over an unresolvable class.
 */
final class RestApiModel {

    private RestApiModel() {}

    /** Which web framework a controller/resource was modelled from; drives per-framework rule applicability. */
    enum Framework {
        SPRING,
        JAX_RS
    }

    enum ValidationConstraints {
        PRESENT,
        ABSENT,
        UNKNOWN;

        ValidationConstraints combine(ValidationConstraints other) {
            if (this == PRESENT || other == PRESENT) {
                return PRESENT;
            }
            return this == UNKNOWN || other == UNKNOWN ? UNKNOWN : ABSENT;
        }
    }

    /** Well-known annotation / type names matched by string so BootUI need not depend on them. */
    static final class Types {
        private Types() {}

        static final String CONTROLLER = "org.springframework.stereotype.Controller";
        static final String REST_CONTROLLER = "org.springframework.web.bind.annotation.RestController";
        static final String REQUEST_MAPPING = "org.springframework.web.bind.annotation.RequestMapping";
        static final String GET_MAPPING = "org.springframework.web.bind.annotation.GetMapping";
        static final String POST_MAPPING = "org.springframework.web.bind.annotation.PostMapping";
        static final String PUT_MAPPING = "org.springframework.web.bind.annotation.PutMapping";
        static final String DELETE_MAPPING = "org.springframework.web.bind.annotation.DeleteMapping";
        static final String PATCH_MAPPING = "org.springframework.web.bind.annotation.PatchMapping";

        static final String REQUEST_BODY = "org.springframework.web.bind.annotation.RequestBody";
        static final String REQUEST_PARAM = "org.springframework.web.bind.annotation.RequestParam";
        static final String PATH_VARIABLE = "org.springframework.web.bind.annotation.PathVariable";
        static final String RESPONSE_STATUS = "org.springframework.web.bind.annotation.ResponseStatus";
        static final String RESPONSE_BODY = "org.springframework.web.bind.annotation.ResponseBody";
        static final String EXCEPTION_HANDLER = "org.springframework.web.bind.annotation.ExceptionHandler";
        static final String CONTROLLER_ADVICE = "org.springframework.web.bind.annotation.ControllerAdvice";
        static final String REST_CONTROLLER_ADVICE = "org.springframework.web.bind.annotation.RestControllerAdvice";
        static final String RESPONSE_ENTITY_EXCEPTION_HANDLER =
                "org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler";
        static final String REACTIVE_RESPONSE_ENTITY_EXCEPTION_HANDLER =
                "org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler";
        static final String HTTP_SERVLET_RESPONSE = "jakarta.servlet.http.HttpServletResponse";
        static final String REACTIVE_SERVER_HTTP_RESPONSE =
                "org.springframework.http.server.reactive.ServerHttpResponse";
        static final String SERVER_WEB_EXCHANGE = "org.springframework.web.server.ServerWebExchange";
        static final String REQUEST_HEADER = "org.springframework.web.bind.annotation.RequestHeader";
        static final String COOKIE_VALUE = "org.springframework.web.bind.annotation.CookieValue";
        static final String REQUEST_PART = "org.springframework.web.bind.annotation.RequestPart";
        static final String MODEL_ATTRIBUTE = "org.springframework.web.bind.annotation.ModelAttribute";
        static final String REQUEST_ENTITY = "org.springframework.http.RequestEntity";
        static final String ENABLE_SPRING_DATA_WEB_SUPPORT =
                "org.springframework.data.web.config.EnableSpringDataWebSupport";

        static final String DEPRECATED = "java.lang.Deprecated";

        static final String VALID = "jakarta.validation.Valid";
        static final String VALIDATED = "org.springframework.validation.annotation.Validated";
        static final String CONSTRAINT_PACKAGE = "jakarta.validation.constraints.";

        static final String ENTITY = "jakarta.persistence.Entity";

        static final String RESPONSE_ENTITY = "org.springframework.http.ResponseEntity";
        static final String HTTP_ENTITY = "org.springframework.http.HttpEntity";
        static final String PROBLEM_DETAIL = "org.springframework.http.ProblemDetail";
        static final String ERROR_RESPONSE = "org.springframework.web.ErrorResponse";
        static final String ERROR_RESPONSE_EXCEPTION = "org.springframework.web.ErrorResponseException";
        static final String RESPONSE_STATUS_EXCEPTION = "org.springframework.web.server.ResponseStatusException";

        static final String MULTI_VALUE_MAP = "org.springframework.util.MultiValueMap";
        static final String DATE = "java.util.Date";
        static final String CALENDAR = "java.util.Calendar";

        static final String OPTIONAL = "java.util.Optional";
        static final String PAGEABLE = "org.springframework.data.domain.Pageable";
        static final String PAGE = "org.springframework.data.domain.Page";
        static final String SLICE = "org.springframework.data.domain.Slice";
        static final String PAGED_MODEL = "org.springframework.data.web.PagedModel";
        static final String WINDOW = "org.springframework.data.domain.Window";
        static final String SCROLL_POSITION = "org.springframework.data.domain.ScrollPosition";
        static final String LIMIT = "org.springframework.data.domain.Limit";
        static final String HATEOAS_PAGED_MODEL = "org.springframework.hateoas.PagedModel";
        static final String HATEOAS_COLLECTION_MODEL = "org.springframework.hateoas.CollectionModel";
        static final String HATEOAS_ENTITY_MODEL = "org.springframework.hateoas.EntityModel";
        static final String PANACHE_PAGE = "io.quarkus.panache.common.Page";

        static final String OPERATION = "io.swagger.v3.oas.annotations.Operation";
        static final String TAG = "io.swagger.v3.oas.annotations.tags.Tag";
        static final String HIDDEN = "io.swagger.v3.oas.annotations.Hidden";

        // --- MicroProfile OpenAPI (org.eclipse.microprofile.openapi) — SmallRye OpenAPI (Quarkus'
        // quarkus-smallrye-openapi) recognises both these annotations AND the Swagger ones above; a Quarkus
        // app that idiomatically uses only the MicroProfile-native annotations must be recognised too. See
        // https://quarkus.io/guides/openapi-swaggerui and
        // https://download.eclipse.org/microprofile/microprofile-open-api-3.1.1/apidocs/org/eclipse/microprofile/openapi/annotations/Operation.html
        // Note: MicroProfile OpenAPI has no standalone @Hidden annotation (unlike Swagger) — it only exposes
        // an @Operation(hidden = true) attribute, which operationHidden(...) already covers for both families.
        static final String MP_OPERATION = "org.eclipse.microprofile.openapi.annotations.Operation";
        static final String MP_TAG = "org.eclipse.microprofile.openapi.annotations.tags.Tag";

        // --- JAX-RS (jakarta.ws.rs) — recognised so the advisor models Quarkus / JAX-RS resources too ---
        static final String JAXRS_PATH = "jakarta.ws.rs.Path";
        static final String JAXRS_HTTP_METHOD = "jakarta.ws.rs.HttpMethod";
        static final String JAXRS_PATH_PARAM = "jakarta.ws.rs.PathParam";
        static final String JAXRS_QUERY_PARAM = "jakarta.ws.rs.QueryParam";
        static final String JAXRS_HEADER_PARAM = "jakarta.ws.rs.HeaderParam";
        static final String JAXRS_COOKIE_PARAM = "jakarta.ws.rs.CookieParam";
        static final String JAXRS_MATRIX_PARAM = "jakarta.ws.rs.MatrixParam";
        static final String JAXRS_FORM_PARAM = "jakarta.ws.rs.FormParam";
        static final String JAXRS_BEAN_PARAM = "jakarta.ws.rs.BeanParam";
        static final String JAXRS_CONTEXT = "jakarta.ws.rs.core.Context";
        static final String JAXRS_SUSPENDED = "jakarta.ws.rs.container.Suspended";
        static final String JAXRS_WEB_APPLICATION_EXCEPTION = "jakarta.ws.rs.WebApplicationException";
        static final String JAXRS_PRODUCES = "jakarta.ws.rs.Produces";
        static final String JAXRS_CONSUMES = "jakarta.ws.rs.Consumes";
        static final String JAXRS_PROVIDER = "jakarta.ws.rs.ext.Provider";
        static final String JAXRS_EXCEPTION_MAPPER = "jakarta.ws.rs.ext.ExceptionMapper";
        static final String JAXRS_RESPONSE = "jakarta.ws.rs.core.Response";
        static final String QUARKUS_REST_RESPONSE = "org.jboss.resteasy.reactive.RestResponse";
        // RESTEasy Reactive's simpler, @Provider-free exception-mapper style (no ExceptionMapper<X>
        // interface to implement): https://quarkus.io/guides/rest#exception-mapping
        static final String SERVER_EXCEPTION_MAPPER = "org.jboss.resteasy.reactive.server.ServerExceptionMapper";
        // Quarkus REST's declarative status and headers for resource methods that do not return Response or
        // RestResponse: https://quarkus.io/guides/rest#setting-other-response-properties
        static final String QUARKUS_RESPONSE_STATUS = "org.jboss.resteasy.reactive.ResponseStatus";
        static final String QUARKUS_RESPONSE_HEADER = "org.jboss.resteasy.reactive.ResponseHeader";
        static final String QUARKUS_RESPONSE_HEADERS = "org.jboss.resteasy.reactive.ResponseHeader$List";
        static final String REGISTER_REST_CLIENT = "org.eclipse.microprofile.rest.client.inject.RegisterRestClient";

        // --- RESTEasy Reactive (quarkus-rest) parameter annotations: still mark a param as bound, so the
        // remaining unannotated parameter is correctly identified as the request entity body. ---
        static final String REST_PATH = "org.jboss.resteasy.reactive.RestPath";
        static final String REST_QUERY = "org.jboss.resteasy.reactive.RestQuery";
        static final String REST_HEADER = "org.jboss.resteasy.reactive.RestHeader";
        static final String REST_FORM = "org.jboss.resteasy.reactive.RestForm";
        static final String REST_COOKIE = "org.jboss.resteasy.reactive.RestCookie";
        static final String REST_MATRIX = "org.jboss.resteasy.reactive.RestMatrix";
        static final String MULTIPART_FORM = "org.jboss.resteasy.reactive.MultipartForm";
    }

    /**
     * A nested DTO field inside a cascade-validated request body payload whose field/element type declares
     * Jakarta Bean Validation constraints while the parent field (and type argument) omits {@code @Valid}.
     */
    record MissingNestedValidField(String fieldPath, String parentTypeName, String childTypeName) {}

    /**
     * A primary-constructor parameter on a Kotlin request-body DTO that carries a Jakarta Bean Validation
     * constraint (or {@code @Valid}) without the corresponding backing field or getter carrying it.
     */
    record KotlinParamOnlyConstraint(String propertyPath, String constraintSimpleName, String dtoTypeName) {}

    /**
     * A controller class (annotated {@code @Controller} or {@code @RestController}) or a JAX-RS resource.
     *
     * @param declaredOnInterface whether the mappings were declared on an interface rather than on a
     *     class. Spec-first code generators emit exactly that shape — openapi-generator's
     *     {@code kotlin-spring} {@code interfaceOnly} output annotates the generated {@code *Api}
     *     interface with {@code @RestController} — and an interface's mappings are inherited by every
     *     implementation, so rules that judge how an author laid mappings out must not judge them here.
     */
    record ControllerModel(
            String className,
            String simpleName,
            boolean restController,
            List<String> typeLevelPaths,
            boolean classValidated,
            boolean hasTag,
            boolean hidden,
            boolean declaredOnInterface,
            int handlerCount,
            Framework framework) {

        ControllerModel {
            typeLevelPaths = List.copyOf(typeLevelPaths);
        }

        boolean jaxRs() {
            return framework == Framework.JAX_RS;
        }
    }

    /**
     * One request-handling method on a controller, including inherited Spring mappings. Controller identity
     * belongs to the concrete inspected type; return/body facts come from the dispatched method, not a
     * bridge or an overridden mapping declaration.
     */
    record HandlerMethodModel(
            String controllerClassName,
            String controllerSimpleName,
            String methodName,
            boolean restController,
            boolean controllerValidated,
            List<String> httpMethods,
            boolean explicitHttpMethod,
            List<String> mappingPaths,
            List<String> effectivePaths,
            List<String> produces,
            List<String> consumes,
            String returnTypeName,
            String returnSimpleName,
            boolean returnsVoid,
            boolean returnsResponseEntity,
            boolean returnsCollection,
            boolean returnsPageOrSlice,
            String bodyTypeName,
            boolean bodyIsEntity,
            boolean bodyIsUntyped,
            boolean bodyIsScalar,
            boolean bodyIsRecord,
            boolean bodyHasLegacyDateField,
            boolean hasRequestBody,
            boolean requestBodyValidated,
            boolean requestBodyIsEntity,
            boolean hasConstrainedSimpleParam,
            boolean hasPageable,
            boolean hasUnboundedPrimitiveRequestParam,
            boolean hasUnboundedMapRequestParam,
            boolean hasExplicitPageParam,
            boolean hasResponseStatus,
            boolean methodHasResponseStatus,
            String responseStatusValue,
            boolean hasOperationAnnotation,
            boolean nameLooksStateChanging,
            boolean nameLooksLikeFindAll,
            boolean serializesBody,
            String mappingVersion,
            List<String> effectiveProduces,
            List<String> effectiveConsumes,
            List<String> params,
            List<String> headers,
            List<String> pathVariableNames,
            boolean requestBodyIsSimple,
            boolean hasTag,
            boolean hidden,
            boolean hasResponseParam,
            String paginationParamFamily,
            boolean isDeprecated,
            boolean operationMarkedDeprecated,
            Framework framework,
            List<String> versionBindings,
            boolean returnsBodyEnvelope,
            boolean returnsStream,
            List<String> declaredResponseHeaders,
            int requestBodyCount,
            boolean optionalRequestBody,
            boolean hasBodyAccessParam,
            String responseStatusReason,
            boolean returnsOptional,
            boolean consumesFromType,
            List<String> unannotatedSimpleParamNames,
            List<String> methodLevelHttpMethods,
            List<String> typeLevelHttpMethods,
            List<MissingNestedValidField> missingNestedValidFields,
            boolean hasMultipartOrFormParam,
            boolean returnsSpringDataPage,
            boolean springDataPageViaDtoConfigured,
            ValidationConstraints requestBodyConstraints,
            boolean requestBodyIsUntypedOrRaw,
            List<KotlinParamOnlyConstraint> kotlinParamOnlyConstraints,
            List<String> unboundedPageSizeParams) {

        HandlerMethodModel {
            declaredResponseHeaders = List.copyOf(declaredResponseHeaders);
            httpMethods = List.copyOf(httpMethods);
            mappingPaths = List.copyOf(mappingPaths);
            effectivePaths = List.copyOf(effectivePaths);
            produces = List.copyOf(produces);
            consumes = List.copyOf(consumes);
            effectiveProduces = List.copyOf(effectiveProduces);
            effectiveConsumes = List.copyOf(effectiveConsumes);
            params = List.copyOf(params);
            headers = List.copyOf(headers);
            pathVariableNames = List.copyOf(pathVariableNames);
            versionBindings = List.copyOf(versionBindings);
            unannotatedSimpleParamNames = List.copyOf(unannotatedSimpleParamNames);
            methodLevelHttpMethods = List.copyOf(methodLevelHttpMethods);
            typeLevelHttpMethods = List.copyOf(typeLevelHttpMethods);
            missingNestedValidFields = List.copyOf(missingNestedValidFields);
            kotlinParamOnlyConstraints = List.copyOf(kotlinParamOnlyConstraints);
            unboundedPageSizeParams = List.copyOf(unboundedPageSizeParams);
        }

        boolean jaxRs() {
            return framework == Framework.JAX_RS;
        }

        HandlerMethodModel withSpringDataPageViaDtoConfigured(boolean configured) {
            return new HandlerMethodModel(
                    controllerClassName,
                    controllerSimpleName,
                    methodName,
                    restController,
                    controllerValidated,
                    httpMethods,
                    explicitHttpMethod,
                    mappingPaths,
                    effectivePaths,
                    produces,
                    consumes,
                    returnTypeName,
                    returnSimpleName,
                    returnsVoid,
                    returnsResponseEntity,
                    returnsCollection,
                    returnsPageOrSlice,
                    bodyTypeName,
                    bodyIsEntity,
                    bodyIsUntyped,
                    bodyIsScalar,
                    bodyIsRecord,
                    bodyHasLegacyDateField,
                    hasRequestBody,
                    requestBodyValidated,
                    requestBodyIsEntity,
                    hasConstrainedSimpleParam,
                    hasPageable,
                    hasUnboundedPrimitiveRequestParam,
                    hasUnboundedMapRequestParam,
                    hasExplicitPageParam,
                    hasResponseStatus,
                    methodHasResponseStatus,
                    responseStatusValue,
                    hasOperationAnnotation,
                    nameLooksStateChanging,
                    nameLooksLikeFindAll,
                    serializesBody,
                    mappingVersion,
                    effectiveProduces,
                    effectiveConsumes,
                    params,
                    headers,
                    pathVariableNames,
                    requestBodyIsSimple,
                    hasTag,
                    hidden,
                    hasResponseParam,
                    paginationParamFamily,
                    isDeprecated,
                    operationMarkedDeprecated,
                    framework,
                    versionBindings,
                    returnsBodyEnvelope,
                    returnsStream,
                    declaredResponseHeaders,
                    requestBodyCount,
                    optionalRequestBody,
                    hasBodyAccessParam,
                    responseStatusReason,
                    returnsOptional,
                    consumesFromType,
                    unannotatedSimpleParamNames,
                    methodLevelHttpMethods,
                    typeLevelHttpMethods,
                    missingNestedValidFields,
                    hasMultipartOrFormParam,
                    returnsSpringDataPage,
                    configured,
                    requestBodyConstraints,
                    requestBodyIsUntypedOrRaw,
                    kotlinParamOnlyConstraints,
                    unboundedPageSizeParams);
        }

        /** Whether a response header (case-insensitive) is declared on the method, e.g. Quarkus {@code @ResponseHeader}. */
        boolean declaresResponseHeader(String name) {
            return declaredResponseHeaders.contains(name.toLowerCase(java.util.Locale.ROOT));
        }

        String describe() {
            String paths = effectivePaths.isEmpty() ? "(no path)" : String.join(", ", effectivePaths);
            String methods = httpMethods.isEmpty() ? "ANY" : String.join("/", httpMethods);
            return controllerSimpleName + "#" + methodName + " [" + methods + " " + paths + "]";
        }
    }

    /**
     * An {@code @ExceptionHandler} method (Spring) or JAX-RS exception mapper — either a classic
     * {@code @Provider ExceptionMapper<X>} implementation or a RESTEasy Reactive
     * {@code @ServerExceptionMapper} method — used by the ProblemDetail and error-status rules.
     */
    record ExceptionHandlerModel(
            String declaringClassName,
            String methodName,
            String bodyTypeName,
            boolean returnsProblemType,
            boolean returnsResponseEntity,
            boolean returnsVoid,
            boolean hasResponseStatus,
            String responseStatusValue,
            boolean catchesExceptionOrThrowable,
            boolean hasResponseParam,
            boolean rendersBody,
            List<String> handledExceptionTypes,
            List<String> produces,
            Framework framework,
            String responseStatusReason) {

        ExceptionHandlerModel {
            handledExceptionTypes = List.copyOf(handledExceptionTypes);
            produces = List.copyOf(produces);
        }

        boolean jaxRs() {
            return framework == Framework.JAX_RS;
        }
    }

    /**
     * One application exception type declared in an endpoint method's {@code throws} clause, together with
     * its resolved supertype chain. Captured because assignability can only be decided while the ArchUnit
     * class hierarchy is in hand; the rules then own the policy over these raw facts (RAPI-ERR-009).
     *
     * @param controllerSimpleName simple name of the declaring controller/resource
     * @param methodName the endpoint method that declares the exception
     * @param exceptionTypeName fully-qualified name of the declared exception type
     * @param exceptionSimpleName simple name of the declared exception type
     * @param exceptionSuperTypeNames fully-qualified ancestors, nearest first, excluding the type itself
     */
    record ThrownExceptionModel(
            String controllerSimpleName,
            String methodName,
            String exceptionTypeName,
            String exceptionSimpleName,
            List<String> exceptionSuperTypeNames) {

        ThrownExceptionModel {
            exceptionSuperTypeNames = List.copyOf(exceptionSuperTypeNames);
        }
    }
}
