package io.github.jdubois.bootui.engine.restapi;

import com.tngtech.archunit.core.domain.JavaAnnotation;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaEnumConstant;
import com.tngtech.archunit.core.domain.JavaField;
import com.tngtech.archunit.core.domain.JavaFieldAccess;
import com.tngtech.archunit.core.domain.JavaGenericArrayType;
import com.tngtech.archunit.core.domain.JavaMember;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.domain.JavaParameterizedType;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.core.domain.JavaTypeVariable;
import com.tngtech.archunit.core.domain.JavaWildcardType;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.AnnotationVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassReader;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.ClassVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Label;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.MethodVisitor;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Opcodes;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.Type;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.TypePath;
import com.tngtech.archunit.thirdparty.org.objectweb.asm.TypeReference;
import io.github.jdubois.bootui.core.dto.AdvisorViolationLocationDto;
import io.github.jdubois.bootui.engine.archunit.ArchUnitLocations;
import io.github.jdubois.bootui.engine.archunit.ClassFileFacts;
import io.github.jdubois.bootui.engine.archunit.KotlinBytecode;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.ControllerModel;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.ExceptionHandlerModel;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.HandlerMethodModel;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.KotlinParamOnlyConstraint;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.MissingNestedValidField;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.ThrownExceptionModel;
import io.github.jdubois.bootui.engine.restapi.RestApiModel.Types;
import java.io.IOException;
import java.net.URI;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Translates the imported {@link JavaClasses} into the bounded {@link HandlerMethodModel} /
 * {@link ControllerModel} snapshot the rules consume. Every per-class and per-method extraction is
 * isolated in a try/catch so a single unresolvable class or member degrades to "skip this element"
 * rather than aborting the whole scan.
 */
final class RestApiHandlerModelBuilder {

    private static final Set<String> WRAPPER_TYPES = Set.of(
            Types.RESPONSE_ENTITY,
            Types.HTTP_ENTITY,
            Types.OPTIONAL,
            Types.HATEOAS_ENTITY_MODEL,
            "java.util.concurrent.Callable",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.CompletionStage",
            "reactor.core.publisher.Mono",
            "org.springframework.web.context.request.async.DeferredResult",
            "org.springframework.web.context.request.async.WebAsyncTask",
            // Quarkus/SmallRye Mutiny's async wrapper: https://smallrye.io/smallrye-mutiny/latest/concepts/uni/
            "io.smallrye.mutiny.Uni",
            // Quarkus REST's typed, GraalVM-friendly analogue of ResponseEntity<T>. Plain
            // jakarta.ws.rs.core.Response is deliberately NOT added here: it is non-generic, so there is no
            // generic body type to unwrap (see https://quarkus.io/guides/rest#reactive).
            Types.QUARKUS_REST_RESPONSE,
            // Kotlin coroutines' deferred value, the coroutine analogue of CompletableFuture.
            "kotlinx.coroutines.Deferred");

    private static final Set<String> COLLECTION_TYPES = Set.of(
            "java.util.List",
            "java.util.Collection",
            "java.util.Set",
            "java.lang.Iterable",
            "java.util.stream.Stream",
            "reactor.core.publisher.Flux",
            // Quarkus/SmallRye Mutiny's async stream type: https://smallrye.io/smallrye-mutiny/latest/concepts/multi/
            "io.smallrye.mutiny.Multi",
            // Kotlin coroutines' cold stream, which Spring adapts exactly like a Flux.
            "kotlinx.coroutines.flow.Flow",
            Types.HATEOAS_COLLECTION_MODEL);

    private static final Set<String> PAGED_TYPES =
            Set.of(Types.PAGE, Types.SLICE, Types.PAGED_MODEL, Types.WINDOW, Types.HATEOAS_PAGED_MODEL);

    private static final Set<String> PAGINATION_INPUT_TYPES =
            Set.of(Types.PAGEABLE, Types.SCROLL_POSITION, Types.LIMIT, Types.PANACHE_PAGE);

    private static final Set<String> UNTYPED_TYPES = Set.of(
            "java.lang.Object",
            "java.util.Map",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "com.fasterxml.jackson.databind.JsonNode",
            "com.fasterxml.jackson.databind.node.ObjectNode",
            // Spring Boot 4 ships Jackson 3 under the new tools.jackson.* package/artifact; Quarkus still ships
            // Jackson 2 (com.fasterxml.jackson.*, above). See the Jackson 3 migration guide:
            // https://github.com/FasterXML/jackson/blob/main/jackson3/MIGRATING_TO_JACKSON_3.md
            "tools.jackson.databind.JsonNode",
            "tools.jackson.databind.node.ObjectNode");

    private static final Set<String> STREAM_TYPES = Set.of(
            "java.util.stream.Stream", "reactor.core.publisher.Flux",
            "io.smallrye.mutiny.Multi", "kotlinx.coroutines.flow.Flow");

    private static final Set<String> SCALAR_TYPES = Set.of(
            "java.lang.String",
            "java.lang.CharSequence",
            "java.lang.Number",
            "java.lang.Boolean",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Character");

    private static final Set<String> STATE_CHANGING_PREFIXES =
            Set.of("create", "update", "delete", "remove", "save", "add", "insert", "modify", "register", "edit");

    /** Request-body parameter types where bean validation is meaningless (so VALID-001 should skip). */
    private static final Set<String> SIMPLE_BODY_TYPES = Set.of(
            "java.lang.String",
            "java.lang.CharSequence",
            "java.util.UUID",
            "java.math.BigDecimal",
            "java.math.BigInteger",
            "java.net.URI",
            "org.springframework.core.io.Resource",
            "org.springframework.web.multipart.MultipartFile",
            "org.springframework.http.codec.multipart.FilePart",
            "org.jboss.resteasy.reactive.multipart.FileUpload",
            "jakarta.servlet.http.Part",
            "java.io.InputStream",
            "byte[]");

    /** Lower-cased query-parameter names that signal manual pagination (so PAGE-001 should pass). */
    private static final Set<String> PAGE_PARAM_NAMES =
            Set.of("page", "size", "limit", "offset", "pagenumber", "pagesize", "perpage", "cursor", "after", "before");

    // Pagination "family" sub-sets of PAGE_PARAM_NAMES, used to detect when an application mixes more than
    // one pagination vocabulary across its handlers (RAPI-PAGE-003), mirroring Zalando's/Microsoft's
    // pagination guidance that a single API should commit to one dialect.
    private static final Set<String> PAGE_SIZE_PARAM_NAMES =
            Set.of("page", "size", "pagenumber", "pagesize", "perpage");
    private static final Set<String> OFFSET_LIMIT_PARAM_NAMES = Set.of("offset");
    private static final Set<String> CURSOR_PARAM_NAMES = Set.of("cursor", "after", "before");

    /** Parameter annotations that bind a non-body source; any param carrying one is not the request entity. */
    private static final Set<String> JAXRS_BOUND_PARAM_ANNOTATIONS = Set.of(
            Types.JAXRS_PATH_PARAM,
            Types.JAXRS_QUERY_PARAM,
            Types.JAXRS_HEADER_PARAM,
            Types.JAXRS_COOKIE_PARAM,
            Types.JAXRS_MATRIX_PARAM,
            Types.JAXRS_FORM_PARAM,
            Types.JAXRS_BEAN_PARAM,
            Types.JAXRS_CONTEXT,
            Types.JAXRS_SUSPENDED,
            Types.REST_PATH,
            Types.REST_QUERY,
            Types.REST_HEADER,
            Types.REST_FORM,
            Types.REST_COOKIE,
            Types.REST_MATRIX);

    /**
     * JAX-RS and Quarkus REST context/security types that are injected without an explicit {@code @Context}
     * annotation; parameters of these types are never request entity bodies.
     */
    private static final Set<String> JAXRS_CONTEXT_PARAMETER_TYPES = Set.of(
            "jakarta.ws.rs.core.UriInfo",
            "jakarta.ws.rs.core.HttpHeaders",
            "jakarta.ws.rs.core.Request",
            "jakarta.ws.rs.core.SecurityContext",
            "jakarta.ws.rs.core.Configuration",
            "jakarta.ws.rs.core.Application",
            "jakarta.ws.rs.container.ResourceContext",
            "jakarta.ws.rs.container.ResourceInfo",
            "jakarta.ws.rs.container.AsyncResponse",
            "jakarta.ws.rs.ext.Providers",
            "jakarta.ws.rs.sse.Sse",
            "jakarta.ws.rs.sse.SseEventSink",
            "org.jboss.resteasy.reactive.server.SimpleResourceInfo",
            "org.jboss.resteasy.reactive.server.spi.ResteasyReactiveResourceInfo",
            "org.jboss.resteasy.reactive.server.spi.ServerRequestContext",
            "org.jboss.resteasy.reactive.server.multipart.MultipartFormDataInput",
            "io.vertx.core.http.HttpServerRequest",
            "io.vertx.core.http.HttpServerResponse",
            "io.vertx.ext.web.RoutingContext",
            "io.quarkus.security.identity.SecurityIdentity",
            "java.security.Principal");

    private static final Set<String> RESPONSE_PARAMETER_TYPES = Set.of(
            Types.HTTP_SERVLET_RESPONSE,
            "jakarta.servlet.ServletResponse",
            "java.io.OutputStream",
            "java.io.Writer",
            Types.REACTIVE_SERVER_HTTP_RESPONSE,
            Types.SERVER_WEB_EXCHANGE,
            "io.vertx.core.http.HttpServerResponse",
            "io.vertx.ext.web.RoutingContext",
            "jakarta.ws.rs.sse.SseEventSink",
            "jakarta.ws.rs.container.AsyncResponse");

    /** Spring handler parameters that read the request body without {@code @RequestBody} (RAPI-VER-007). */
    private static final Set<String> BODY_ACCESS_PARAMETER_TYPES =
            Set.of(Types.HTTP_ENTITY, Types.REQUEST_ENTITY, "java.io.InputStream", "java.io.Reader");

    private static final Set<String> MULTIPART_PARAMETER_TYPES = Set.of(
            "org.springframework.web.multipart.MultipartFile",
            "org.springframework.web.multipart.MultipartHttpServletRequest",
            "org.springframework.web.multipart.MultipartRequest",
            "org.springframework.http.codec.multipart.FilePart",
            "org.springframework.http.codec.multipart.Part",
            "jakarta.servlet.http.Part",
            "org.jboss.resteasy.reactive.multipart.FileUpload",
            "org.jboss.resteasy.reactive.server.multipart.MultipartFormDataInput",
            "org.jboss.resteasy.reactive.server.multipart.FormValue");

    private static final Set<String> SIMPLE_PATH_SCALAR_TYPES = Set.of(
            "java.util.UUID",
            "java.math.BigDecimal",
            "java.math.BigInteger",
            "java.net.URI",
            "java.net.URL",
            "java.util.Date",
            "java.sql.Date",
            "java.sql.Time",
            "java.sql.Timestamp");

    private static final Set<String> NESTED_COLLECTION_TYPES = Set.of(
            "java.util.List",
            "java.util.Collection",
            "java.util.Set",
            "java.util.Queue",
            "java.util.Deque",
            "java.util.SequencedCollection",
            "java.util.SortedSet",
            "java.util.NavigableSet",
            "java.util.ArrayList",
            "java.util.LinkedList",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.TreeSet",
            "java.lang.Iterable",
            Types.OPTIONAL);

    private static final Set<String> NESTED_MAP_TYPES = Set.of(
            "java.util.Map",
            "java.util.SortedMap",
            "java.util.NavigableMap",
            "java.util.SequencedMap",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "java.util.concurrent.ConcurrentMap");

    private static final int MAX_NESTED_DTO_DEPTH = 3;
    private static final int MAX_CLASS_BYTES = 4 * 1024 * 1024;

    private static final Set<String> RAW_PAGE_SIZE_PARAM_NAMES =
            Set.of("size", "pagesize", "page_size", "page-size", "limit");

    private static final Set<String> SCALAR_NUMERIC_TYPES = Set.of(
            "byte",
            "short",
            "int",
            "long",
            "float",
            "double",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.math.BigInteger",
            "java.math.BigDecimal",
            "java.lang.Number",
            "java.util.OptionalInt",
            "java.util.OptionalLong",
            "java.util.OptionalDouble");

    private static final Set<String> UPPER_BOUND_CONSTRAINT_TYPES = Set.of(
            "jakarta.validation.constraints.Max",
            "jakarta.validation.constraints.Max$List",
            "jakarta.validation.constraints.DecimalMax",
            "jakarta.validation.constraints.DecimalMax$List",
            "org.hibernate.validator.constraints.Range",
            "org.hibernate.validator.constraints.Range$List");

    private final List<ControllerModel> controllers = new ArrayList<>();
    private final List<HandlerMethodModel> handlers = new ArrayList<>();
    private final List<ExceptionHandlerModel> exceptionHandlers = new ArrayList<>();
    private final List<String> responseStatusExceptionClasses = new ArrayList<>();
    private final List<ThrownExceptionModel> thrownExceptions = new ArrayList<>();
    private final IdentityHashMap<Object, RestApiLocations.Element> locations = new IdentityHashMap<>();
    private final Map<String, Map<String, Set<String>>> typeAnnotationsCache = new HashMap<>();
    private final Map<String, Map<String, Set<String>>> parameterTypeAnnotationsCache = new HashMap<>();
    private final RequestPayloadConstraints requestPayloadConstraints;
    private boolean hasExceptionHandling;
    private boolean springDataPageViaDtoConfigured;
    private int springControllerCount;
    private int jaxRsResourceCount;
    private boolean incomplete;

    private RestApiHandlerModelBuilder(List<JavaClass> classes) {
        requestPayloadConstraints = new RequestPayloadConstraints(classes);
    }

    static RestApiHandlerModelBuilder build(JavaClasses classes) {
        List<JavaClass> imported = new ArrayList<>();
        for (JavaClass type : classes) {
            imported.add(type);
        }
        RestApiHandlerModelBuilder builder = new RestApiHandlerModelBuilder(imported);
        Set<String> implementedControllerInterfaces = new LinkedHashSet<>();
        for (JavaClass type : imported) {
            try {
                if (!type.isInterface() && !type.getModifiers().contains(JavaModifier.ABSTRACT) && isController(type)) {
                    implementedControllerInterfaces.addAll(SpringRequestMappings.implementedInterfaces(type));
                }
            } catch (RuntimeException | LinkageError ex) {
                builder.incomplete = true;
            }
        }
        for (JavaClass type : imported) {
            try {
                builder.inspect(type, implementedControllerInterfaces);
            } catch (RuntimeException | LinkageError ex) {
                builder.incomplete = true;
            }
        }
        if (builder.springDataPageViaDtoConfigured) {
            for (int i = 0; i < builder.handlers.size(); i++) {
                HandlerMethodModel handler = builder.handlers.get(i);
                if (!handler.springDataPageViaDtoConfigured()) {
                    HandlerMethodModel updated = handler.withSpringDataPageViaDtoConfigured(true);
                    RestApiLocations.Element loc = builder.locations.remove(handler);
                    if (loc != null) {
                        builder.locations.put(updated, loc);
                    }
                    builder.handlers.set(i, updated);
                }
            }
        }
        return builder;
    }

    List<ControllerModel> controllers() {
        return List.copyOf(controllers);
    }

    List<HandlerMethodModel> handlers() {
        return List.copyOf(handlers);
    }

    List<ExceptionHandlerModel> exceptionHandlers() {
        return List.copyOf(exceptionHandlers);
    }

    List<String> responseStatusExceptionClasses() {
        return List.copyOf(responseStatusExceptionClasses);
    }

    List<ThrownExceptionModel> thrownExceptions() {
        return List.copyOf(thrownExceptions);
    }

    boolean hasExceptionHandling() {
        return hasExceptionHandling;
    }

    /** Where each model instance was declared, from the same ArchUnit elements the model was derived from. */
    RestApiLocations locations() {
        return RestApiLocations.of(locations);
    }

    private <T> T located(T model, Object element) {
        AdvisorViolationLocationDto location = ArchUnitLocations.of(element);
        if (location != null) locations.put(model, new RestApiLocations.Element(location, identity(element)));
        return model;
    }

    private static String identity(Object element) {
        if (element instanceof JavaMember member) return member.getFullName();
        if (element instanceof JavaClass type) return type.getName();
        return null;
    }

    boolean incomplete() {
        return incomplete;
    }

    /**
     * The framework the modelled handlers were derived from: {@code JAX_RS} when the application's
     * resources are JAX-RS (and no Spring controllers were found), {@code SPRING} otherwise. Drives
     * which framework-specific rules apply versus skip honestly.
     */
    RestApiModel.Framework framework() {
        return jaxRsResourceCount > 0 && springControllerCount == 0
                ? RestApiModel.Framework.JAX_RS
                : RestApiModel.Framework.SPRING;
    }

    private void inspect(JavaClass type, Set<String> implementedControllerInterfaces) {
        scanResponseStatusException(type);
        scanSpringDataWebSupport(type);
        collectExceptionHandlers(type);
        collectJaxRsExceptionMapper(type);
        collectServerExceptionMapperMethods(type);
        if (isController(type)) {
            if (!implementedControllerInterfaces.contains(type.getName())) {
                inspectSpringController(type);
            }
        } else if (isJaxRsResource(type)) {
            inspectJaxRsResource(type);
        }
    }

    private void inspectSpringController(JavaClass type) {
        springControllerCount++;
        boolean restController = annotated(type, Types.REST_CONTROLLER) || metaAnnotated(type, Types.REST_CONTROLLER);
        boolean classValidated = annotated(type, Types.VALIDATED) || metaAnnotated(type, Types.VALIDATED);
        boolean hasTag = hasTagAnnotation(type);
        boolean hidden = hasHiddenAnnotation(type);
        boolean classResponseBody = annotated(type, Types.RESPONSE_BODY) || metaAnnotated(type, Types.RESPONSE_BODY);
        Optional<SpringRequestMappings.Mapping> typeLevelMapping = SpringRequestMappings.typeMapping(type);
        List<String> typeLevelPaths =
                typeLevelMapping.map(SpringRequestMappings.Mapping::paths).orElse(List.of());
        List<String> typeLevelProduces = typeLevelMapping
                .map(annotation -> annotation.strings("produces"))
                .orElse(List.of());
        List<String> typeLevelConsumes = typeLevelMapping
                .map(annotation -> annotation.strings("consumes"))
                .orElse(List.of());
        List<String> typeLevelParams =
                typeLevelMapping.map(annotation -> annotation.strings("params")).orElse(List.of());
        List<String> typeLevelHeaders = typeLevelMapping
                .map(annotation -> annotation.strings("headers"))
                .orElse(List.of());
        List<String> typeLevelMethods =
                typeLevelMapping.map(annotation -> annotation.strings("method")).orElse(List.of());
        String typeLevelVersion =
                typeLevelMapping.map(SpringRequestMappings.Mapping::version).orElse("");

        int handlerCount = 0;
        Map<String, Map<String, List<String>>> parameterNames = new java.util.HashMap<>();
        SpringRequestMappings.Discovery discovery = SpringRequestMappings.handlers(type);
        incomplete |= discovery.incomplete();
        for (SpringRequestMappings.Handler handler : discovery.handlers()) {
            JavaMethod method = handler.method();
            try {
                if (!method.getOwner().equals(type)
                        && (hasTypeVariable(declaredReturnType(method), 0)
                                || method.getParameters().stream()
                                        .anyMatch(parameter -> hasTypeVariable(parameter.getType(), 0)))) {
                    throw new IllegalStateException("Inherited Spring signature requires generic substitution");
                }
                List<String> methodParamNames = parameterNames
                        .computeIfAbsent(method.getOwner().getName(), name -> methodParameterNames(method.getOwner()))
                        .getOrDefault(method.getName() + method.getDescriptor(), List.of());
                HandlerMethodModel model = toHandler(
                        type,
                        handler,
                        methodParamNames,
                        restController,
                        classValidated,
                        classResponseBody,
                        hidden,
                        typeLevelPaths,
                        typeLevelProduces,
                        typeLevelConsumes,
                        typeLevelParams,
                        typeLevelHeaders,
                        typeLevelMethods,
                        typeLevelVersion);
                if (model != null) {
                    handlers.add(located(model, method));
                    handlerCount++;
                }
            } catch (RuntimeException | LinkageError ex) {
                incomplete = true;
            }
        }
        controllers.add(located(
                new ControllerModel(
                        type.getName(),
                        safeSimpleName(type),
                        restController,
                        typeLevelPaths,
                        classValidated,
                        hasTag,
                        hidden,
                        safeIsInterface(type),
                        handlerCount,
                        RestApiModel.Framework.SPRING),
                type));
    }

    /** A class is a JAX-RS resource when it carries {@code @Path} or any JAX-RS HTTP-method method. */
    private static boolean isJaxRsResource(JavaClass type) {
        if (annotated(type, Types.REGISTER_REST_CLIENT)) {
            return false;
        }
        if (annotated(type, Types.JAXRS_PATH)) {
            return true;
        }
        for (JavaMethod method : KotlinBytecode.declaredMethods(type)) {
            if (!jaxRsHttpMethods(method).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private void inspectJaxRsResource(JavaClass type) {
        jaxRsResourceCount++;
        boolean classValidated = annotated(type, Types.VALIDATED) || annotated(type, Types.VALID);
        boolean hasTag = hasTagAnnotation(type);
        boolean hidden = hasHiddenAnnotation(type);
        List<String> typeLevelPaths = mappingPaths(type, Types.JAXRS_PATH);
        List<String> typeLevelProduces = mappingAttribute(type, Types.JAXRS_PRODUCES, "value");
        List<String> typeLevelConsumes = mappingAttribute(type, Types.JAXRS_CONSUMES, "value");

        int handlerCount = 0;
        Map<String, List<String>> classParameterNames = methodParameterNames(type);
        for (JavaMethod method : KotlinBytecode.declaredMethods(type)) {
            try {
                List<String> methodParamNames =
                        classParameterNames.getOrDefault(method.getName() + method.getDescriptor(), List.of());
                HandlerMethodModel model = toJaxRsHandler(
                        type,
                        method,
                        methodParamNames,
                        classValidated,
                        hidden,
                        typeLevelPaths,
                        typeLevelProduces,
                        typeLevelConsumes);
                if (model != null) {
                    handlers.add(located(model, method));
                    handlerCount++;
                }
            } catch (RuntimeException | LinkageError ex) {
                incomplete = true;
            }
        }
        controllers.add(located(
                new ControllerModel(
                        type.getName(),
                        safeSimpleName(type),
                        true,
                        typeLevelPaths,
                        classValidated,
                        hasTag,
                        hidden,
                        safeIsInterface(type),
                        handlerCount,
                        RestApiModel.Framework.JAX_RS),
                type));
    }

    private HandlerMethodModel toJaxRsHandler(
            JavaClass type,
            JavaMethod method,
            List<String> methodParamNames,
            boolean classValidated,
            boolean classHidden,
            List<String> typeLevelPaths,
            List<String> typeLevelProduces,
            List<String> typeLevelConsumes) {

        Set<String> httpMethods = jaxRsHttpMethods(method);
        if (httpMethods.isEmpty()) {
            // A @Path-only method with no HTTP verb is a sub-resource locator, not a request handler.
            return null;
        }

        List<String> mappingPaths = method.isAnnotatedWith(Types.JAXRS_PATH)
                ? stringValues(method.getAnnotationOfType(Types.JAXRS_PATH), "value")
                : List.of();
        List<String> effectivePaths =
                annotated(type, Types.JAXRS_PATH) ? effectivePaths(typeLevelPaths, mappingPaths) : List.of();
        List<String> produces = methodStringAttr(method, Types.JAXRS_PRODUCES, "value");
        List<String> consumes = methodStringAttr(method, Types.JAXRS_CONSUMES, "value");
        List<String> effectiveProduces = produces.isEmpty() ? List.copyOf(typeLevelProduces) : dedupe(produces);
        List<String> effectiveConsumes = consumes.isEmpty() ? List.copyOf(typeLevelConsumes) : dedupe(consumes);

        JavaType returnType = declaredReturnType(method);
        JavaClass rawReturn = returnType.toErasure();
        String returnTypeName = rawReturn.getName();
        boolean returnsResponseEntity = hasStatusEnvelope(returnType);
        boolean returnsVoid = noBodyReturn(returnType, false);
        // Per the Jakarta REST spec, a void-returning resource method always answers 204 No Content —
        // unlike Spring MVC, which defaults an unannotated void handler to 200 OK. Modelling that as a
        // known response status keeps RAPI-RESP-002/RAPI-RESP-005 from flagging a JAX-RS void handler
        // for a "silently defaults to 200 OK" footgun that cannot actually happen on this framework.
        boolean hasImplicitNoContentStatus = returnsVoid && !returnsResponseEntity;
        // Quarkus REST's @ResponseStatus applies only when the method does not return Response/RestResponse.
        String declaredStatus = returnsResponseEntity ? "" : quarkusResponseStatus(method);
        String jaxRsStatusValue =
                !declaredStatus.isEmpty() ? declaredStatus : hasImplicitNoContentStatus ? "NO_CONTENT" : "";

        JavaType bodyType = unwrapWrappers(returnType);
        JavaClass bodyErasure = bodyType.toErasure();
        boolean returnsStream = STREAM_TYPES.contains(bodyErasure.getName());
        boolean returnsCollection = isCollection(bodyErasure);
        boolean returnsPageOrSlice = PAGED_TYPES.contains(bodyErasure.getName());
        if (returnsCollection) {
            JavaType element = elementType(bodyType);
            if (element != null) {
                bodyType = unwrapWrappers(element);
                bodyErasure = bodyType.toErasure();
            }
        } else if (returnsPageOrSlice) {
            JavaType element = firstTypeArgument(bodyType);
            if (element != null) {
                bodyType = unwrapWrappers(element);
                bodyErasure = bodyType.toErasure();
            }
        }
        String bodyTypeName = bodyErasure.getName();
        boolean bodyIsEntity = safeAnnotated(bodyErasure, Types.ENTITY);
        boolean bodyIsUntyped = UNTYPED_TYPES.contains(bodyTypeName);
        boolean bodyIsScalar = SCALAR_TYPES.contains(bodyTypeName) || isPrimitive(bodyErasure);
        boolean bodyIsRecord = safeIsRecord(bodyErasure);
        boolean bodyHasLegacyDateField = hasLegacyDateField(bodyErasure);

        boolean hasRequestBody = false;
        boolean requestBodyValidated = false;
        boolean requestBodyIsEntity = false;
        boolean requestBodyIsSimple = false;
        boolean requestBodyIsUntypedOrRaw = false;
        var requestBodyConstraints = RestApiModel.ValidationConstraints.ABSENT;
        boolean hasConstrainedSimpleParam = false;
        boolean hasPageable = false;
        boolean hasExplicitPageParam = false;
        List<String> pathVariableNames = new ArrayList<>();
        List<String> pageQueryParamNames = new ArrayList<>();
        List<String> versionBindings = new ArrayList<>();
        List<MissingNestedValidField> missingNestedValidFields = new ArrayList<>();
        List<KotlinParamOnlyConstraint> kotlinParamOnlyConstraints = new ArrayList<>();
        List<String> unboundedPageSizeParams = new ArrayList<>();
        boolean hasMultipartOrFormParam = false;
        Set<String> declaredPathTokens = declaredPathTokens(typeLevelPaths, mappingPaths, effectivePaths);
        Map<String, Set<String>> methodParamTypeAnns = methodParameterTypeAnnotations(type);

        for (JavaParameter parameter : KotlinBytecode.declaredParameters(method)) {
            String paramTypeName = parameter.getRawType().getName();
            String compiledName = compiledParameterName(parameter, methodParamNames);
            hasMultipartOrFormParam |= safeIsMultipartOrFormParameter(parameter);
            if (PAGINATION_INPUT_TYPES.contains(paramTypeName)) {
                hasExplicitPageParam = true;
            }
            if (Types.PAGEABLE.equals(paramTypeName) || Types.PANACHE_PAGE.equals(paramTypeName)) {
                hasPageable = true;
            }
            if (isJaxRsEntityParam(parameter, compiledName, declaredPathTokens)) {
                hasRequestBody = true;
                requestBodyIsUntypedOrRaw |= isUntypedOrRawPatchBody(parameter.getType());
                boolean cascadeValidated = hasCascadeValidation(parameter);
                requestBodyValidated |= cascadeValidated;
                JavaClass payload = requestPayload(parameter);
                requestBodyIsEntity |= safeAnnotated(payload, Types.ENTITY);
                requestBodyIsSimple |= isSimpleBodyType(payload);
                if (!cascadeValidated && !isSimpleBodyType(payload)) {
                    requestBodyConstraints = requestBodyConstraints.combine(requestPayloadConstraints.inspect(payload));
                }
                if (cascadeValidated) {
                    Set<String> paramOnlyValidProperties = new LinkedHashSet<>();
                    safeCollectKotlinParamOnlyConstraints(
                            payload, kotlinParamOnlyConstraints, paramOnlyValidProperties);
                    safeCollectMissingNestedValidFields(payload, missingNestedValidFields, paramOnlyValidProperties);
                }
            } else if (hasConstraintAnnotation(parameter)) {
                hasConstrainedSimpleParam = true;
            }
            String pathName = resolvedBindingName(parameter, Types.JAXRS_PATH_PARAM, methodParamNames);
            if (pathName == null) {
                pathName = resolvedBindingName(parameter, Types.REST_PATH, methodParamNames);
            }
            if (pathName == null
                    && !hasJaxRsBoundAnnotation(parameter)
                    && compiledName != null
                    && declaredPathTokens.contains(compiledName)) {
                pathName = compiledName;
            }
            if (pathName != null) {
                pathVariableNames.add(pathName);
            }
            String query = resolvedBindingName(parameter, Types.JAXRS_QUERY_PARAM, methodParamNames);
            if (query == null) {
                query = resolvedBindingName(parameter, Types.REST_QUERY, methodParamNames);
            }
            if (query != null) {
                pageQueryParamNames.add(query);
                String lowerQuery = query.toLowerCase(Locale.ROOT);
                if (PAGE_PARAM_NAMES.contains(lowerQuery)) {
                    hasExplicitPageParam = true;
                }
                if (RAW_PAGE_SIZE_PARAM_NAMES.contains(lowerQuery)
                        && isScalarNumericParameter(parameter)
                        && !hasUpperBoundConstraint(parameter, method, methodParamTypeAnns)) {
                    unboundedPageSizeParams.add(query);
                }
                if (RestApiRuleHelp.VERSION_PARAM_NAMES.contains(lowerQuery)) {
                    versionBindings.add("query:" + query);
                }
            }
            String header = explicitBindingName(parameter, Types.JAXRS_HEADER_PARAM);
            if (header == null) {
                header = explicitBindingName(parameter, Types.REST_HEADER);
            }
            if (header != null) {
                if (RestApiRuleHelp.VERSION_PARAM_NAMES.contains(header.toLowerCase(Locale.ROOT))) {
                    versionBindings.add("header:" + header);
                }
            }
        }

        boolean stateChanging = nameLooksStateChanging(method.getName());
        String lowerName = method.getName().toLowerCase(Locale.ROOT);
        boolean findAll = lowerName.startsWith("findall")
                || lowerName.startsWith("getall")
                || lowerName.startsWith("listall")
                || lowerName.equals("list")
                || lowerName.startsWith("fetchall")
                || lowerName.startsWith("readall");
        boolean hidden = classHidden || hasHiddenAnnotation(method) || operationHidden(method);
        collectThrownExceptions(type, method);
        boolean isDeprecated = type.isAnnotatedWith(Types.DEPRECATED) || method.isAnnotatedWith(Types.DEPRECATED);
        boolean operationMarkedDeprecated = operationMarkedDeprecated(method);
        String paginationParamFamily = paginationFamily(hasPageable, pageQueryParamNames);

        return new HandlerMethodModel(
                type.getName(),
                safeSimpleName(type),
                method.getName(),
                true,
                classValidated,
                List.copyOf(httpMethods),
                true,
                List.copyOf(mappingPaths),
                effectivePaths,
                dedupe(produces),
                dedupe(consumes),
                returnTypeName,
                simpleName(returnTypeName),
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
                false,
                false,
                hasExplicitPageParam,
                !jaxRsStatusValue.isEmpty(),
                !declaredStatus.isEmpty(),
                jaxRsStatusValue,
                hasOperationAnnotation(method),
                stateChanging,
                findAll,
                true,
                "",
                effectiveProduces,
                effectiveConsumes,
                List.of(),
                List.of(),
                List.copyOf(pathVariableNames),
                requestBodyIsSimple,
                hasTagAnnotation(method),
                hidden,
                hasResponseParameter(method),
                paginationParamFamily,
                isDeprecated,
                operationMarkedDeprecated,
                RestApiModel.Framework.JAX_RS,
                versionBindings,
                hasBodyEnvelope(returnType),
                returnsStream,
                returnsResponseEntity ? List.of() : quarkusResponseHeaders(method),
                hasRequestBody ? 1 : 0,
                false,
                hasMultipartOrFormParam,
                "",
                false,
                consumes.isEmpty() && !typeLevelConsumes.isEmpty(),
                List.of(),
                List.copyOf(httpMethods),
                List.of(),
                missingNestedValidFields,
                hasMultipartOrFormParam,
                false,
                springDataPageViaDtoConfigured,
                requestBodyConstraints,
                requestBodyIsUntypedOrRaw,
                kotlinParamOnlyConstraints,
                dedupe(unboundedPageSizeParams));
    }

    /**
     * A JAX-RS / Quarkus REST body parameter is one with neither a binding annotation, an injectable
     * framework context/security/response type, nor an unannotated Quarkus path-variable match.
     */
    private static boolean isJaxRsEntityParam(
            JavaParameter parameter, String compiledName, Set<String> declaredPathTokens) {
        if (hasJaxRsBoundAnnotation(parameter)) {
            return false;
        }
        String paramTypeName = parameter.getRawType().getName();
        if (JAXRS_CONTEXT_PARAMETER_TYPES.contains(paramTypeName)
                || RESPONSE_PARAMETER_TYPES.contains(paramTypeName)
                || PAGINATION_INPUT_TYPES.contains(paramTypeName)) {
            return false;
        }
        return compiledName == null || !declaredPathTokens.contains(compiledName);
    }

    private static boolean hasJaxRsBoundAnnotation(JavaParameter parameter) {
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            if (JAXRS_BOUND_PARAM_ANNOTATIONS.contains(annotation.getRawType().getName())) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> declaredPathTokens(
            List<String> typeLevelPaths, List<String> mappingPaths, List<String> effectivePaths) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String path : effectivePaths) {
            tokens.addAll(RestApiRuleHelp.pathVariableTokens(path));
        }
        for (String path : mappingPaths) {
            tokens.addAll(RestApiRuleHelp.pathVariableTokens(path));
        }
        for (String path : typeLevelPaths) {
            tokens.addAll(RestApiRuleHelp.pathVariableTokens(path));
        }
        return tokens;
    }

    /** Models a JAX-RS {@code @Provider ExceptionMapper<X>} implementation as a centralized exception handler. */
    private void collectJaxRsExceptionMapper(JavaClass type) {
        try {
            if (!type.isAnnotatedWith(Types.JAXRS_PROVIDER)) {
                return;
            }
            Optional<JavaType> mapperType = findMapperType(type, new LinkedHashSet<>(), 0);
            if (mapperType.isPresent()) {
                hasExceptionHandling = true;
                JavaType argument = firstTypeArgument(mapperType.get());
                List<String> exceptionTypes =
                        argument instanceof JavaClass exception ? List.of(exception.getName()) : List.of();
                addJaxRsExceptionMapperModel(type, findMethod(type, "toResponse", 1), exceptionTypes);
            }
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private static Optional<JavaType> findMapperType(JavaClass type, Set<String> visited, int depth) {
        if (!visited.add(type.getName())) {
            return Optional.empty();
        }
        if (depth >= 10) {
            throw new IllegalStateException("REST mapper hierarchy exceeds analysis bound");
        }
        for (JavaType iface : type.getInterfaces()) {
            if (Types.JAXRS_EXCEPTION_MAPPER.equals(iface.toErasure().getName())) {
                return Optional.of(iface);
            }
            Optional<JavaType> inherited = findMapperType(iface.toErasure(), visited, depth + 1);
            if (inherited.isPresent()) {
                return inherited;
            }
        }
        return type.getRawSuperclass().flatMap(superclass -> findMapperType(superclass, visited, depth + 1));
    }

    /**
     * Models a RESTEasy Reactive {@code @ServerExceptionMapper} method as a centralized exception handler.
     * This is the simpler, {@code @Provider}-free exception-mapper style that is the idiomatic default on
     * Quarkus (no {@code ExceptionMapper<X>} interface to implement); the method can live on any CDI bean,
     * not just a JAX-RS resource. See https://quarkus.io/guides/rest#exception-mapping
     */
    private void collectServerExceptionMapperMethods(JavaClass type) {
        for (JavaMethod method : KotlinBytecode.declaredMethods(type)) {
            try {
                if (!method.isAnnotatedWith(Types.SERVER_EXCEPTION_MAPPER)) {
                    continue;
                }
                hasExceptionHandling = true;
                List<String> exceptionTypes =
                        annotationClassNames(method.getAnnotationOfType(Types.SERVER_EXCEPTION_MAPPER), "value");
                if (exceptionTypes.isEmpty()) {
                    exceptionTypes = exceptionParameterTypes(method);
                }
                addJaxRsExceptionMapperModel(type, Optional.of(method), exceptionTypes);
            } catch (RuntimeException | LinkageError ex) {
                incomplete = true;
            }
        }
    }

    private static List<String> exceptionParameterTypes(JavaMethod method) {
        List<String> types = new ArrayList<>();
        for (JavaParameter parameter : KotlinBytecode.declaredParameters(method)) {
            JavaClass raw = parameter.getRawType();
            if ("java.lang.Throwable".equals(raw.getName()) || extendsClass(raw, "java.lang.Throwable")) {
                types.add(raw.getName());
            }
        }
        return dedupe(types);
    }

    private static Optional<JavaMethod> findMethod(JavaClass type, String name, int parameterCount) {
        JavaClass current = type;
        for (int depth = 0; depth < 10; depth++) {
            for (JavaMethod method : KotlinBytecode.declaredMethods(current)) {
                if (method.getName().equals(name)
                        && method.getRawParameterTypes().size() == parameterCount) {
                    return Optional.of(method);
                }
            }
            Optional<JavaClass> parent = current.getRawSuperclass();
            if (parent.isEmpty()) {
                return Optional.empty();
            }
            current = parent.get();
        }
        throw new IllegalStateException("REST mapper method hierarchy exceeds analysis bound");
    }

    private void addJaxRsExceptionMapperModel(
            JavaClass type, Optional<JavaMethod> methodOpt, List<String> exceptionTypes) {
        String methodName = methodOpt.map(JavaMethod::getName).orElse("toResponse");
        String bodyType = methodOpt
                .map(method -> resolveBodyTypeName(declaredReturnType(method)))
                .orElse(Types.JAXRS_RESPONSE);
        boolean returnsResponseEntity = methodOpt
                .map(method -> hasStatusEnvelope(declaredReturnType(method)))
                .orElse(true);
        boolean returnsVoid = methodOpt
                .map(method -> noBodyReturn(declaredReturnType(method), false))
                .orElse(false);
        boolean hasResponseParam =
                methodOpt.map(RestApiHandlerModelBuilder::hasResponseParameter).orElse(false);
        boolean returnsProblemType = methodOpt
                .map(method -> isProblemDetailType(
                        unwrapWrappers(declaredReturnType(method)).toErasure()))
                .orElse(false);
        boolean catchesExceptionOrThrowable = exceptionTypes.stream()
                .anyMatch(name -> "java.lang.Exception".equals(name) || "java.lang.Throwable".equals(name));
        exceptionHandlers.add(located(
                new ExceptionHandlerModel(
                        type.getName(),
                        methodName,
                        bodyType,
                        returnsProblemType,
                        returnsResponseEntity,
                        returnsVoid,
                        false,
                        "",
                        catchesExceptionOrThrowable,
                        hasResponseParam,
                        true,
                        exceptionTypes,
                        declaredProduces(type, methodOpt),
                        RestApiModel.Framework.JAX_RS,
                        ""),
                methodOpt.isPresent() ? methodOpt.get() : type));
    }

    private void collectExceptionHandlers(JavaClass type) {
        boolean isAdvice = annotated(type, Types.CONTROLLER_ADVICE)
                || annotated(type, Types.REST_CONTROLLER_ADVICE)
                || metaAnnotated(type, Types.CONTROLLER_ADVICE);
        boolean rendersBody = annotated(type, Types.REST_CONTROLLER)
                || metaAnnotated(type, Types.REST_CONTROLLER)
                || annotated(type, Types.REST_CONTROLLER_ADVICE)
                || metaAnnotated(type, Types.REST_CONTROLLER_ADVICE)
                || annotated(type, Types.RESPONSE_BODY)
                || metaAnnotated(type, Types.RESPONSE_BODY);
        boolean foundAdviceHandler = false;
        for (JavaMethod method : KotlinBytecode.declaredMethods(type)) {
            try {
                if (!method.isAnnotatedWith(Types.EXCEPTION_HANDLER)) {
                    continue;
                }
                JavaType returnType = declaredReturnType(method);
                String bodyType = resolveBodyTypeName(returnType);
                JavaClass bodyClass = unwrapWrappers(returnType).toErasure();
                boolean problemType = isProblemDetailType(bodyClass);
                boolean returnsResponseEntity = hasStatusEnvelope(returnType);
                boolean returnsVoid = noBodyReturn(returnType, true);
                boolean hasResponseStatus =
                        method.isAnnotatedWith(Types.RESPONSE_STATUS) || type.isAnnotatedWith(Types.RESPONSE_STATUS);
                String handlerResponseStatusValue = responseStatusValue(method, type);
                boolean catchesExceptionOrThrowable = catchesBroadException(method);
                boolean hasResponseParam = hasResponseParameter(method);
                boolean methodRendersBody =
                        rendersBody || method.isAnnotatedWith(Types.RESPONSE_BODY) || hasBodyEnvelope(returnType);
                exceptionHandlers.add(located(
                        new ExceptionHandlerModel(
                                type.getName(),
                                method.getName(),
                                bodyType,
                                problemType,
                                returnsResponseEntity,
                                returnsVoid,
                                hasResponseStatus,
                                handlerResponseStatusValue,
                                catchesExceptionOrThrowable,
                                hasResponseParam,
                                methodRendersBody,
                                springHandledExceptionTypes(method),
                                springDeclaredProduces(method, type),
                                RestApiModel.Framework.SPRING,
                                responseStatusReason(method, type)),
                        method));
                if (isAdvice) {
                    foundAdviceHandler = true;
                }
            } catch (RuntimeException | LinkageError ex) {
                incomplete = true;
            }
        }
        if (foundAdviceHandler
                || (isAdvice
                        && (extendsClass(type, Types.RESPONSE_ENTITY_EXCEPTION_HANDLER)
                                || extendsClass(type, Types.REACTIVE_RESPONSE_ENTITY_EXCEPTION_HANDLER)))) {
            hasExceptionHandling = true;
        }
    }

    private HandlerMethodModel toHandler(
            JavaClass type,
            SpringRequestMappings.Handler handler,
            List<String> methodParamNames,
            boolean restController,
            boolean classValidated,
            boolean classResponseBody,
            boolean classHidden,
            List<String> typeLevelPaths,
            List<String> typeLevelProduces,
            List<String> typeLevelConsumes,
            List<String> typeLevelParams,
            List<String> typeLevelHeaders,
            List<String> typeLevelMethods,
            String typeLevelVersion) {

        JavaMethod method = handler.method();
        SpringRequestMappings.Mapping mapping = handler.mapping();
        Set<String> httpMethods = new LinkedHashSet<>(mapping.strings("method"));
        List<String> mappingPaths = mapping.paths();
        List<String> produces = mapping.strings("produces");
        List<String> consumes = mapping.strings("consumes");

        List<String> methodLevelHttpMethods = List.copyOf(httpMethods);
        httpMethods.addAll(typeLevelMethods);

        boolean explicitHttpMethod = !httpMethods.isEmpty();
        List<String> effectivePaths = effectivePaths(typeLevelPaths, mappingPaths);

        JavaType returnType = declaredReturnType(method);
        JavaClass rawReturn = returnType.toErasure();
        String returnTypeName = rawReturn.getName();
        boolean returnsResponseEntity = hasStatusEnvelope(returnType);
        boolean returnsVoid = noBodyReturn(returnType, true);

        JavaType bodyType = unwrapWrappers(returnType);
        JavaClass bodyErasure = bodyType.toErasure();
        boolean returnsStream = STREAM_TYPES.contains(bodyErasure.getName());
        boolean returnsCollection = isCollection(bodyErasure);
        boolean returnsPageOrSlice = PAGED_TYPES.contains(bodyErasure.getName());
        boolean returnsSpringDataPage = Types.PAGE.equals(bodyErasure.getName())
                || "org.springframework.data.domain.PageImpl".equals(bodyErasure.getName());
        if (returnsCollection) {
            JavaType element = elementType(bodyType);
            if (element != null) {
                bodyType = unwrapWrappers(element);
                bodyErasure = bodyType.toErasure();
            }
        } else if (returnsPageOrSlice) {
            JavaType element = firstTypeArgument(bodyType);
            if (element != null) {
                bodyType = unwrapWrappers(element);
                bodyErasure = bodyType.toErasure();
            }
        }
        String bodyTypeName = bodyErasure.getName();
        boolean bodyIsEntity = safeAnnotated(bodyErasure, Types.ENTITY);
        boolean bodyIsUntyped = UNTYPED_TYPES.contains(bodyTypeName);
        boolean bodyIsScalar = SCALAR_TYPES.contains(bodyTypeName) || isPrimitive(bodyErasure);
        boolean bodyIsRecord = safeIsRecord(bodyErasure);
        boolean bodyHasLegacyDateField = hasLegacyDateField(bodyErasure);

        boolean hasRequestBody = false;
        boolean requestBodyValidated = false;
        boolean requestBodyIsEntity = false;
        boolean requestBodyIsSimple = false;
        boolean requestBodyIsUntypedOrRaw = false;
        var requestBodyConstraints = RestApiModel.ValidationConstraints.ABSENT;
        boolean hasConstrainedSimpleParam = false;
        boolean hasPageable = false;
        boolean hasUnboundedPrimitiveRequestParam = false;
        boolean hasUnboundedMapRequestParam = false;
        boolean hasExplicitPageParam = false;
        List<String> pathVariableNames = new ArrayList<>();
        Set<String> allBoundPathVarNames = new LinkedHashSet<>();
        boolean hasAggregatePathVariableMap = false;
        List<String> candidateUnannotatedSimpleParams = new ArrayList<>();
        List<String> pageQueryParamNames = new ArrayList<>();
        List<MissingNestedValidField> missingNestedValidFields = new ArrayList<>();
        List<KotlinParamOnlyConstraint> kotlinParamOnlyConstraints = new ArrayList<>();
        List<String> unboundedPageSizeParams = new ArrayList<>();

        int requestBodyCount = 0;
        boolean optionalRequestBody = false;
        boolean hasBodyAccessParam = false;
        boolean hasMultipartOrFormParam = false;
        List<JavaParameter> parameters = springParameters(handler);
        Map<String, Set<String>> ownerParamTypeAnns = methodParameterTypeAnnotations(method.getOwner());
        for (JavaParameter parameter : parameters) {
            String paramTypeName = parameter.getRawType().getName();
            boolean multipartOrForm = safeIsMultipartOrFormParameter(parameter);
            hasMultipartOrFormParam |= multipartOrForm;
            if (BODY_ACCESS_PARAMETER_TYPES.contains(paramTypeName)
                    || parameter.isAnnotatedWith(Types.REQUEST_PART)
                    || multipartOrForm) {
                hasBodyAccessParam = true;
            }
            if (Types.HTTP_ENTITY.equals(paramTypeName) || Types.REQUEST_ENTITY.equals(paramTypeName)) {
                requestBodyIsUntypedOrRaw |= isUntypedOrRawPatchBody(parameter.getType());
            }
            if (parameter.isAnnotatedWith(Types.REQUEST_BODY)) {
                // MVC and WebFlux set the consumes condition from the first @RequestBody parameter.
                if (requestBodyCount == 0) {
                    optionalRequestBody = parameter
                            .getAnnotationOfType(Types.REQUEST_BODY)
                            .get("required")
                            .map(Boolean.FALSE::equals)
                            .orElse(false);
                }
                requestBodyCount++;
                hasRequestBody = true;
                requestBodyIsUntypedOrRaw |= isUntypedOrRawPatchBody(parameter.getType());
                // Field constraints on the DTO only cascade with @Valid/@Validated; a bare
                // constraint annotation (e.g. @NotNull) on the parameter validates only the
                // body reference itself, so it does not count as request-body validation.
                boolean cascadeValidated = hasCascadeValidation(parameter);
                requestBodyValidated |= cascadeValidated;
                JavaClass payload = requestPayload(parameter);
                requestBodyIsEntity |= safeAnnotated(payload, Types.ENTITY);
                requestBodyIsSimple |= isSimpleBodyType(payload);
                if (!cascadeValidated && !isSimpleBodyType(payload)) {
                    requestBodyConstraints = requestBodyConstraints.combine(requestPayloadConstraints.inspect(payload));
                }
                if (cascadeValidated) {
                    Set<String> paramOnlyValidProperties = new LinkedHashSet<>();
                    safeCollectKotlinParamOnlyConstraints(
                            payload, kotlinParamOnlyConstraints, paramOnlyValidProperties);
                    safeCollectMissingNestedValidFields(payload, missingNestedValidFields, paramOnlyValidProperties);
                }
            }
            boolean simpleBinding =
                    parameter.isAnnotatedWith(Types.PATH_VARIABLE) || parameter.isAnnotatedWith(Types.REQUEST_PARAM);
            if (simpleBinding && hasConstraintAnnotation(parameter)) {
                hasConstrainedSimpleParam = true;
            }
            if (isPrimitive(parameter.getRawType())
                    && !"boolean".equals(paramTypeName)
                    && !annotated(type, "kotlin.Metadata")
                    && isOptionalNamedValueBinding(parameter)) {
                hasUnboundedPrimitiveRequestParam = true;
            }
            if (parameter.isAnnotatedWith(Types.REQUEST_PARAM)) {
                String paramTypeName2 = parameter.getRawType().getName();
                if (("java.util.Map".equals(paramTypeName2) || Types.MULTI_VALUE_MAP.equals(paramTypeName2))
                        && explicitBindingName(parameter, Types.REQUEST_PARAM) == null) {
                    hasUnboundedMapRequestParam = true;
                }
                String resolvedName = resolvedBindingName(parameter, Types.REQUEST_PARAM, methodParamNames);
                if (resolvedName != null) {
                    pageQueryParamNames.add(resolvedName);
                    String lowerResolved = resolvedName.toLowerCase(Locale.ROOT);
                    if (PAGE_PARAM_NAMES.contains(lowerResolved)) {
                        hasExplicitPageParam = true;
                    }
                    Map<String, Set<String>> declParamTypeAnns =
                            parameter.getOwner().equals(method)
                                    ? ownerParamTypeAnns
                                    : methodParameterTypeAnnotations(
                                            parameter.getOwner().getOwner());
                    if (RAW_PAGE_SIZE_PARAM_NAMES.contains(lowerResolved)
                            && isScalarNumericParameter(parameter)
                            && !hasUpperBoundConstraint(
                                    parameter,
                                    parameter.getOwner() instanceof JavaMethod owningMethod ? owningMethod : method,
                                    declParamTypeAnns)) {
                        unboundedPageSizeParams.add(resolvedName);
                    }
                }
            }
            if (parameter.isAnnotatedWith(Types.PATH_VARIABLE)) {
                if (("java.util.Map".equals(paramTypeName) || Types.MULTI_VALUE_MAP.equals(paramTypeName))
                        && explicitBindingName(parameter, Types.PATH_VARIABLE) == null) {
                    hasAggregatePathVariableMap = true;
                }
                String resolvedName = resolvedBindingName(parameter, Types.PATH_VARIABLE, methodParamNames);
                if (resolvedName != null) {
                    allBoundPathVarNames.add(resolvedName);
                    if (requiredPathVariable(parameter)) {
                        pathVariableNames.add(resolvedName);
                    }
                }
            }
            if (hasNoBindingAnnotation(parameter) && isUnannotatedSimpleRequestParamParameter(parameter)) {
                String compiledName = compiledParameterName(parameter, methodParamNames);
                if (compiledName != null) {
                    candidateUnannotatedSimpleParams.add(compiledName);
                }
            }
            if (PAGINATION_INPUT_TYPES.contains(paramTypeName)) {
                hasExplicitPageParam = true;
            }
            if (Types.PAGEABLE.equals(paramTypeName)) {
                hasPageable = true;
            }
        }
        List<String> unannotatedSimpleParamNames = hasAggregatePathVariableMap
                ? List.of()
                : candidateUnannotatedSimpleParams.stream()
                        .filter(name -> !allBoundPathVarNames.contains(name))
                        .toList();

        JavaMethod responseStatusMethod = handler.annotationMethod(Types.RESPONSE_STATUS);
        boolean hasResponseStatus = responseStatusMethod.isAnnotatedWith(Types.RESPONSE_STATUS)
                || type.isAnnotatedWith(Types.RESPONSE_STATUS);
        boolean methodHasResponseStatus = responseStatusMethod.isAnnotatedWith(Types.RESPONSE_STATUS);
        String responseStatusValue = responseStatusValue(responseStatusMethod, type);
        collectThrownExceptions(type, method);
        boolean hasOperation = hasOperationAnnotation(method);
        boolean stateChanging = nameLooksStateChanging(method.getName());
        String lowerName = method.getName().toLowerCase(Locale.ROOT);
        boolean findAll = lowerName.startsWith("findall")
                || lowerName.startsWith("getall")
                || lowerName.startsWith("listall")
                || lowerName.equals("list")
                || lowerName.startsWith("fetchall")
                || lowerName.startsWith("readall");

        boolean serializesBody = restController
                || classResponseBody
                || handler.annotationMethod(Types.RESPONSE_BODY).isAnnotatedWith(Types.RESPONSE_BODY)
                || hasBodyEnvelope(returnType);
        String mappingVersion = mapping.version();
        if (mappingVersion.isBlank()) {
            mappingVersion = typeLevelVersion;
        }
        List<String> effectiveProduces = produces.isEmpty() ? List.copyOf(typeLevelProduces) : dedupe(produces);
        List<String> effectiveConsumes = consumes.isEmpty() ? List.copyOf(typeLevelConsumes) : dedupe(consumes);
        List<String> params = union(typeLevelParams, mapping.strings("params"));
        List<String> headers = union(typeLevelHeaders, mapping.strings("headers"));
        List<String> versionBindings = new ArrayList<>();
        for (JavaParameter parameter : parameters) {
            String query = resolvedBindingName(parameter, Types.REQUEST_PARAM, methodParamNames);
            if (query != null && RestApiRuleHelp.VERSION_PARAM_NAMES.contains(query.toLowerCase(Locale.ROOT))) {
                versionBindings.add("query:" + query);
            }
            String header = explicitBindingName(parameter, Types.REQUEST_HEADER);
            if (header != null && RestApiRuleHelp.VERSION_PARAM_NAMES.contains(header.toLowerCase(Locale.ROOT))) {
                versionBindings.add("header:" + header);
            }
        }
        boolean hasTag = hasTagAnnotation(method);
        boolean hidden = classHidden || hasHiddenAnnotation(method) || operationHidden(method);
        boolean handlerHasResponseParam = hasResponseParameter(method);
        boolean isDeprecated = type.isAnnotatedWith(Types.DEPRECATED) || method.isAnnotatedWith(Types.DEPRECATED);
        boolean operationMarkedDeprecated = operationMarkedDeprecated(method);
        String paginationParamFamily = paginationFamily(hasPageable, pageQueryParamNames);

        return new HandlerMethodModel(
                type.getName(),
                safeSimpleName(type),
                method.getName(),
                restController,
                classValidated,
                List.copyOf(httpMethods),
                explicitHttpMethod,
                List.copyOf(mappingPaths),
                effectivePaths,
                dedupe(produces),
                dedupe(consumes),
                returnTypeName,
                simpleName(returnTypeName),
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
                hasOperation,
                stateChanging,
                findAll,
                serializesBody,
                mappingVersion,
                effectiveProduces,
                effectiveConsumes,
                params,
                headers,
                List.copyOf(pathVariableNames),
                requestBodyIsSimple,
                hasTag,
                hidden,
                handlerHasResponseParam,
                paginationParamFamily,
                isDeprecated,
                operationMarkedDeprecated,
                RestApiModel.Framework.SPRING,
                versionBindings,
                hasBodyEnvelope(returnType),
                returnsStream,
                List.of(),
                requestBodyCount,
                optionalRequestBody,
                hasBodyAccessParam,
                responseStatusReason(responseStatusMethod, type),
                returnsOptional(returnType),
                consumes.isEmpty() && !typeLevelConsumes.isEmpty(),
                unannotatedSimpleParamNames,
                methodLevelHttpMethods,
                List.copyOf(typeLevelMethods),
                missingNestedValidFields,
                hasMultipartOrFormParam,
                returnsSpringDataPage,
                springDataPageViaDtoConfigured,
                requestBodyConstraints,
                requestBodyIsUntypedOrRaw,
                kotlinParamOnlyConstraints,
                dedupe(unboundedPageSizeParams));
    }

    private static List<JavaParameter> springParameters(SpringRequestMappings.Handler handler) {
        List<JavaParameter> parameters = KotlinBytecode.declaredParameters(handler.method());
        List<JavaParameter> result = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            JavaParameter parameter = parameters.get(i);
            JavaParameter selected = parameter;
            for (JavaMethod declaration : handler.declarations()) {
                JavaParameter source =
                        KotlinBytecode.declaredParameters(declaration).get(i);
                if (source.getAnnotations().isEmpty() || source.equals(parameter)) continue;
                if (selected.getAnnotations().isEmpty()) {
                    if (!parameter.getRawType().equals(source.getRawType()) || hasTypeVariable(source.getType(), 0)) {
                        throw new IllegalStateException("Generic inherited Spring parameter requires substitution");
                    }
                    selected = source;
                } else {
                    JavaParameter current = selected;
                    if (!source.getAnnotations().stream()
                            .allMatch(annotation -> current.isAnnotatedWith(
                                    annotation.getRawType().getName()))) {
                        throw new IllegalStateException("Mixed inherited Spring parameter annotations require merging");
                    }
                }
            }
            result.add(selected);
        }
        return result;
    }

    private static boolean hasTypeVariable(JavaType type, int depth) {
        if (depth >= 10) throw new IllegalStateException("REST signature exceeds analysis bound");
        if (type instanceof JavaTypeVariable<?>) return true;
        if (type instanceof JavaGenericArrayType array) return hasTypeVariable(array.getComponentType(), depth + 1);
        if (type instanceof JavaParameterizedType parameterized) {
            return parameterized.getActualTypeArguments().stream()
                    .anyMatch(argument -> hasTypeVariable(argument, depth + 1));
        }
        if (type instanceof JavaWildcardType wildcard) {
            return wildcard.getUpperBounds().stream().anyMatch(bound -> hasTypeVariable(bound, depth + 1))
                    || wildcard.getLowerBounds().stream().anyMatch(bound -> hasTypeVariable(bound, depth + 1));
        }
        return false;
    }

    private static boolean isController(JavaClass type) {
        return annotated(type, Types.REST_CONTROLLER)
                || annotated(type, Types.CONTROLLER)
                || metaAnnotated(type, Types.REST_CONTROLLER)
                || metaAnnotated(type, Types.CONTROLLER);
    }

    private static List<String> mappingPaths(JavaClass type, String annotationName) {
        Optional<? extends JavaAnnotation<?>> annotation = type.tryGetAnnotationOfType(annotationName);
        if (annotation.isEmpty()) {
            return List.of();
        }
        return stringValues(annotation.get(), "value", "path");
    }

    private static List<String> mappingAttribute(JavaClass type, String annotationName, String key) {
        Optional<? extends JavaAnnotation<?>> annotation = type.tryGetAnnotationOfType(annotationName);
        if (annotation.isEmpty()) {
            return List.of();
        }
        return stringValues(annotation.get(), key);
    }

    /** Reads a string-array attribute from a method-level annotation (e.g. JAX-RS {@code @Produces}). */
    private static List<String> methodStringAttr(JavaMethod method, String annotationName, String key) {
        Optional<JavaAnnotation<JavaMethod>> annotation = method.tryGetAnnotationOfType(annotationName);
        if (annotation.isEmpty()) {
            return List.of();
        }
        return stringValues(annotation.get(), key);
    }

    private static List<String> union(List<String> first, List<String> second) {
        List<String> values = new ArrayList<>(first);
        values.addAll(second);
        return dedupe(values);
    }

    private static List<String> stringValues(JavaAnnotation<?> annotation, String... keys) {
        List<String> values = new ArrayList<>();
        for (String key : keys) {
            annotation.get(key).ifPresent(value -> addStrings(values, value));
        }
        return values;
    }

    private static void addStrings(List<String> target, Object value) {
        if (value instanceof Object[] array) {
            for (Object element : array) {
                addString(target, element);
            }
        } else {
            addString(target, value);
        }
    }

    private static void addString(List<String> target, Object value) {
        if (value instanceof JavaEnumConstant enumConstant) {
            target.add(enumConstant.name());
        } else if (value instanceof String text && !text.isBlank()) {
            target.add(text);
        }
    }

    private static List<String> effectivePaths(List<String> typeLevelPaths, List<String> mappingPaths) {
        List<String> roots = typeLevelPaths.isEmpty() ? List.of("") : typeLevelPaths;
        List<String> leaves = mappingPaths.isEmpty() ? List.of("") : mappingPaths;
        List<String> result = new ArrayList<>();
        for (String root : roots) {
            for (String leaf : leaves) {
                String combined;
                if (leaf.isEmpty()) {
                    combined = root;
                } else if (root.isEmpty()) {
                    combined = leaf;
                } else if (root.endsWith("/") && leaf.startsWith("/")) {
                    combined = root + leaf.substring(1);
                } else {
                    combined = root + (root.endsWith("/") || leaf.startsWith("/") ? "" : "/") + leaf;
                }
                result.add(normalizePath(combined));
            }
        }
        return dedupe(result);
    }

    static String normalizePath(String raw) {
        return raw.startsWith("/") ? raw : "/" + raw;
    }

    private static boolean hasStatusEnvelope(JavaType type) {
        return containsEnvelope(type, false);
    }

    private static boolean hasBodyEnvelope(JavaType type) {
        return containsEnvelope(type, true);
    }

    private static boolean containsEnvelope(JavaType type, boolean includeHttpEntity) {
        JavaType current = type;
        for (int depth = 0; depth < 10; depth++) {
            String name = current.toErasure().getName();
            if (Types.RESPONSE_ENTITY.equals(name)
                    || Types.QUARKUS_REST_RESPONSE.equals(name)
                    || Types.JAXRS_RESPONSE.equals(name)
                    || (includeHttpEntity && Types.HTTP_ENTITY.equals(name))) {
                return true;
            }
            if (!WRAPPER_TYPES.contains(name)) {
                return false;
            }
            if (Types.HTTP_ENTITY.equals(name) || Types.OPTIONAL.equals(name)) {
                return false;
            }
            JavaType argument = firstTypeArgument(current);
            if (argument == null) {
                return false;
            }
            current = argument;
        }
        throw new IllegalStateException("REST response wrapper depth exceeds analysis bound");
    }

    private JavaType unwrapWrappers(JavaType type) {
        return unwrapWrappers(type, true);
    }

    private JavaType unwrapWrappers(JavaType type, boolean unwrapOptional) {
        JavaType current = type;
        boolean bodyEnvelopeSeen = false;
        for (int depth = 0; depth < 10; depth++) {
            String name = current.toErasure().getName();
            if (!WRAPPER_TYPES.contains(name) || (!unwrapOptional && Types.OPTIONAL.equals(name))) {
                return current;
            }
            if (Types.RESPONSE_ENTITY.equals(name)
                    || Types.HTTP_ENTITY.equals(name)
                    || Types.QUARKUS_REST_RESPONSE.equals(name)) {
                if (bodyEnvelopeSeen) {
                    return current;
                }
                bodyEnvelopeSeen = true;
            }
            JavaType argument = firstTypeArgument(current);
            if (argument == null) {
                return current;
            }
            current = argument;
        }
        throw new IllegalStateException("REST body wrapper depth exceeds analysis bound");
    }

    private boolean noBodyReturn(JavaType type, boolean spring) {
        String name = unwrapWrappers(type, false).toErasure().getName();
        return isVoidLike(name)
                || (spring && "org.springframework.http.HttpHeaders".equals(name) && !containsEnvelope(type, true));
    }

    private static JavaType elementType(JavaType type) {
        JavaClass erasure = type.toErasure();
        return erasure.isArray() ? erasure.getComponentType() : firstTypeArgument(type);
    }

    private JavaClass requestPayload(JavaParameter parameter) {
        JavaType body = unwrapWrappers(parameter.getType());
        if (isCollection(body.toErasure())) {
            JavaType element = elementType(body);
            if (element != null) {
                body = unwrapWrappers(element);
            }
        }
        return body.toErasure();
    }

    private static boolean hasCascadeValidation(JavaParameter parameter) {
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            JavaClass type = annotation.getRawType();
            if (Types.VALID.equals(type.getName())
                    || Types.VALIDATED.equals(type.getName())
                    || type.isMetaAnnotatedWith(Types.VALIDATED)) {
                return true;
            }
        }
        return false;
    }

    private static boolean requiredPathVariable(JavaParameter parameter) {
        if (Types.OPTIONAL.equals(parameter.getRawType().getName())) {
            return false;
        }
        return parameter
                .getAnnotationOfType(Types.PATH_VARIABLE)
                .get("required")
                .map(Boolean.TRUE::equals)
                .orElse(true);
    }

    private static JavaType firstTypeArgument(JavaType type) {
        if (type instanceof JavaParameterizedType parameterized) {
            List<JavaType> arguments = parameterized.getActualTypeArguments();
            if (!arguments.isEmpty()) {
                return unwrapWildcardUpperBound(arguments.get(0));
            }
        }
        return null;
    }

    private static JavaType unwrapWildcardUpperBound(JavaType argument) {
        if (argument instanceof JavaWildcardType wildcard
                && wildcard.getLowerBounds().isEmpty()
                && !wildcard.getUpperBounds().isEmpty()) {
            JavaType upper = wildcard.getUpperBounds().get(0);
            if (!"java.lang.Object".equals(upper.toErasure().getName())) {
                return upper;
            }
        }
        return argument;
    }

    /**
     * The return type the developer declared. A Kotlin {@code suspend fun} always compiles to an
     * {@code Object}-returning method whose real result type is the type argument of its trailing
     * {@code Continuation<? super T>} parameter, so reading the JVM return type would model every
     * suspending handler as returning an untyped body.
     */
    private static JavaType declaredReturnType(JavaMethod method) {
        List<JavaClass> parameters = method.getRawParameterTypes();
        if (!parameters.isEmpty()
                && "kotlin.coroutines.Continuation"
                        .equals(parameters.get(parameters.size() - 1).getName())) {
            return KotlinBytecode.suspendResultType(method)
                    .orElseThrow(() -> new IllegalStateException("REST suspend result type is unavailable"));
        }
        return method.getReturnType();
    }

    /** Whether the named type carries no body: {@code void}, {@code Void}, or Kotlin's {@code Unit}. */
    private static boolean isVoidLike(String typeName) {
        return "void".equals(typeName) || "java.lang.Void".equals(typeName) || KotlinBytecode.isUnit(typeName);
    }

    private String resolveBodyTypeName(JavaType returnType) {
        JavaType body = unwrapWrappers(returnType);
        JavaClass erasure = body.toErasure();
        if (isCollection(erasure) || PAGED_TYPES.contains(erasure.getName())) {
            JavaType element = elementType(body);
            if (element != null) {
                return unwrapWrappers(element).toErasure().getName();
            }
        }
        return erasure.getName();
    }

    private static boolean isCollection(JavaClass type) {
        if (type.isArray()) {
            return !type.getComponentType().isPrimitive();
        }
        return COLLECTION_TYPES.contains(type.getName());
    }

    private static boolean isPrimitive(JavaClass type) {
        return type.isPrimitive();
    }

    private static boolean hasConstraintAnnotation(JavaParameter parameter) {
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            String name = annotation.getRawType().getName();
            if (name.startsWith(Types.CONSTRAINT_PACKAGE) || Types.VALID.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isOptionalNamedValueBinding(JavaParameter parameter) {
        return isOptionalNamedValueAnnotation(parameter, Types.REQUEST_PARAM)
                || isOptionalNamedValueAnnotation(parameter, Types.REQUEST_HEADER)
                || isOptionalNamedValueAnnotation(parameter, Types.COOKIE_VALUE);
    }

    private static boolean isOptionalNamedValueAnnotation(JavaParameter parameter, String annotationName) {
        Optional<JavaAnnotation<JavaParameter>> annotation = parameter.tryGetAnnotationOfType(annotationName);
        if (annotation.isEmpty()) {
            return false;
        }
        JavaAnnotation<JavaParameter> ann = annotation.get();
        boolean requiredFalse = ann.get("required").map(Boolean.FALSE::equals).orElse(false);
        String defaultValue = ann.get("defaultValue")
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .orElse("\uE000");
        boolean hasDefault = defaultValue.indexOf('\uE000') < 0;
        boolean hasNonblankDefault = hasDefault && !defaultValue.isBlank();
        return (requiredFalse || hasDefault) && !hasNonblankDefault;
    }

    private static String explicitBindingName(JavaParameter parameter, String annotationName) {
        Optional<JavaAnnotation<JavaParameter>> annotation = parameter.tryGetAnnotationOfType(annotationName);
        if (annotation.isEmpty()) {
            return null;
        }

        JavaAnnotation<JavaParameter> ann = annotation.get();
        for (String key : List.of("value", "name")) {
            Optional<Object> raw = ann.get(key);
            if (raw.isPresent() && raw.get() instanceof String text && !text.isBlank()) {
                return text;
            }
        }
        return null;
    }

    /**
     * Resolves a parameter's binding name from its annotation {@code value}/{@code name} attribute, falling
     * back to the compiled {@code MethodParameters} parameter name ({@code -parameters}) unless the parameter
     * is an unnamed aggregate {@code Map}/{@code MultiValueMap}.
     */
    private static String resolvedBindingName(
            JavaParameter parameter, String annotationName, List<String> methodParamNames) {
        String explicit = explicitBindingName(parameter, annotationName);
        if (explicit != null) {
            return explicit;
        }
        if (!parameter.isAnnotatedWith(annotationName)) {
            return null;
        }
        String paramTypeName = parameter.getRawType().getName();
        if ("java.util.Map".equals(paramTypeName) || Types.MULTI_VALUE_MAP.equals(paramTypeName)) {
            return null;
        }
        return compiledParameterName(parameter, methodParamNames);
    }

    private static String compiledParameterName(JavaParameter parameter, List<String> methodParamNames) {
        int index = parameter.getIndex();
        if (index < 0 || index >= methodParamNames.size()) {
            return null;
        }
        String name = methodParamNames.get(index);
        return name.isEmpty() ? null : name;
    }

    private static Map<String, List<String>> methodParameterNames(JavaClass type) {
        try {
            return ArchUnitLocations.classFile(type)
                    .map(ClassFileFacts::methodParameterNames)
                    .orElse(Map.of());
        } catch (RuntimeException | LinkageError ex) {
            return Map.of();
        }
    }

    private static Set<String> jaxRsHttpMethods(JavaMethod method) {
        Set<String> methods = new LinkedHashSet<>();
        for (JavaAnnotation<JavaMethod> annotation : method.getAnnotations()) {
            jaxRsHttpMethod(annotation).ifPresent(methods::add);
        }
        return methods;
    }

    private static Optional<String> jaxRsHttpMethod(JavaAnnotation<?> annotation) {
        JavaClass annotationType = annotation.getRawType();
        Optional<? extends JavaAnnotation<?>> httpMethod =
                annotationType.tryGetAnnotationOfType(Types.JAXRS_HTTP_METHOD);
        if (httpMethod.isEmpty()) {
            return Optional.empty();
        }
        return httpMethod
                .get()
                .get("value")
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .map(value -> value.toUpperCase(Locale.ROOT));
    }

    private static boolean isSimpleBodyType(JavaClass type) {
        if (type.isArray() || type.isPrimitive() || safeIsEnum(type)) {
            return true;
        }
        String name = type.getName();
        return name.startsWith("java.time.")
                || SIMPLE_BODY_TYPES.contains(name)
                || SCALAR_TYPES.contains(name)
                || UNTYPED_TYPES.contains(name);
    }

    private static boolean nameLooksStateChanging(String methodName) {
        return startsWithWord(methodName, STATE_CHANGING_PREFIXES);
    }

    /**
     * True when a method carries either the Swagger ({@code io.swagger.v3.oas.annotations}) or the
     * MicroProfile OpenAPI ({@code org.eclipse.microprofile.openapi.annotations}) form of {@code @Tag}.
     * SmallRye OpenAPI (Quarkus' {@code quarkus-smallrye-openapi}) recognises both annotation families
     * equally: https://quarkus.io/guides/openapi-swaggerui
     */
    private static boolean hasTagAnnotation(JavaMethod method) {
        return method.isAnnotatedWith(Types.TAG)
                || method.isAnnotatedWith(Types.MP_TAG)
                || method.isAnnotatedWith("io.swagger.v3.oas.annotations.tags.Tags")
                || method.isAnnotatedWith("org.eclipse.microprofile.openapi.annotations.tags.Tags")
                || !methodStringAttr(method, Types.OPERATION, "tags").isEmpty()
                || !methodStringAttr(method, Types.MP_OPERATION, "tags").isEmpty();
    }

    private static boolean hasTagAnnotation(JavaClass type) {
        return annotated(type, Types.TAG)
                || annotated(type, Types.MP_TAG)
                || annotated(type, "io.swagger.v3.oas.annotations.tags.Tags")
                || annotated(type, "org.eclipse.microprofile.openapi.annotations.tags.Tags");
    }

    /**
     * Swagger's standalone {@code @Hidden} annotation suppresses OpenAPI documentation. MicroProfile
     * OpenAPI has no standalone equivalent class; its analogous signal is the {@code @Operation(hidden =
     * true)} attribute, already covered by {@link #operationHidden(JavaMethod)}.
     */
    private static boolean hasHiddenAnnotation(JavaMethod method) {
        return method.isAnnotatedWith(Types.HIDDEN);
    }

    private static boolean hasHiddenAnnotation(JavaClass type) {
        return annotated(type, Types.HIDDEN);
    }

    /** Swagger/MicroProfile OpenAPI {@code @Operation}, either of which documents an endpoint. */
    private static boolean hasOperationAnnotation(JavaMethod method) {
        return method.isAnnotatedWith(Types.OPERATION) || method.isAnnotatedWith(Types.MP_OPERATION);
    }

    private static boolean operationHidden(JavaMethod method) {
        return operationBooleanAttribute(method, "hidden");
    }

    /** True when {@code @Operation(deprecated = true)} is present (Swagger or MicroProfile OpenAPI). */
    private static boolean operationMarkedDeprecated(JavaMethod method) {
        return operationBooleanAttribute(method, "deprecated");
    }

    private static boolean operationBooleanAttribute(JavaMethod method, String attributeName) {
        return operationAttributeTrue(method, Types.OPERATION, attributeName)
                || operationAttributeTrue(method, Types.MP_OPERATION, attributeName);
    }

    private static boolean operationAttributeTrue(JavaMethod method, String annotationName, String attributeName) {
        Optional<JavaAnnotation<JavaMethod>> annotation = method.tryGetAnnotationOfType(annotationName);
        return annotation.isPresent()
                && annotation.get().get(attributeName).map(Boolean.TRUE::equals).orElse(false);
    }

    /**
     * Classifies a set of pagination query-parameter names (plus Spring Data {@code Pageable} binding)
     * into a "family" used by RAPI-PAGE-003 to flag an application that mixes more than one pagination
     * vocabulary. Returns {@code ""} when no recognised pagination parameter is present.
     */
    private static String paginationFamily(boolean hasPageable, List<String> queryParamNames) {
        if (hasPageable) {
            return "PAGE_SIZE";
        }
        for (String name : queryParamNames) {
            if (PAGE_SIZE_PARAM_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                return "PAGE_SIZE";
            }
        }
        for (String name : queryParamNames) {
            if (OFFSET_LIMIT_PARAM_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                return "OFFSET_LIMIT";
            }
        }
        for (String name : queryParamNames) {
            if (CURSOR_PARAM_NAMES.contains(name.toLowerCase(Locale.ROOT))) {
                return "CURSOR";
            }
        }
        return "";
    }

    private static boolean hasResponseParameter(JavaMethod method) {
        for (JavaParameter parameter : KotlinBytecode.declaredParameters(method)) {
            String name = parameter.getRawType().getName();
            if (RESPONSE_PARAMETER_TYPES.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private static boolean extendsClass(JavaClass type, String superName) {
        JavaClass current = type;
        for (int depth = 0; depth < 10; depth++) {
            Optional<JavaClass> superclass = current.getRawSuperclass();
            if (superclass.isEmpty()) {
                return false;
            }
            current = superclass.get();
            if (superName.equals(current.getName())) {
                return true;
            }
            if ("java.lang.Object".equals(current.getName())) {
                return false;
            }
        }
        throw new IllegalStateException("REST superclass hierarchy exceeds analysis bound");
    }

    /**
     * The {@code reason} of the effective Spring {@code @ResponseStatus}: a method-level annotation replaces the
     * class-level one entirely, as in Spring's own {@code HandlerMethod} resolution. Empty when none is set.
     */
    private static String responseStatusReason(JavaMethod method, JavaClass type) {
        Optional<? extends JavaAnnotation<?>> annotation = method.tryGetAnnotationOfType(Types.RESPONSE_STATUS);
        if (annotation.isEmpty()) {
            annotation = type.tryGetAnnotationOfType(Types.RESPONSE_STATUS);
        }
        return annotation
                .flatMap(ann -> ann.get("reason"))
                .filter(String.class::isInstance)
                .map(reason -> ((String) reason).trim())
                .orElse("");
    }

    /**
     * Whether the handler hands Spring a {@code java.util.Optional} as the body, directly or inside a supported
     * single-value async wrapper. An Optional inside {@code ResponseEntity}/{@code HttpEntity} is the application's
     * own status decision and does not count.
     */
    private static boolean returnsOptional(JavaType type) {
        JavaType current = type;
        for (int depth = 0; depth < 10; depth++) {
            String name = current.toErasure().getName();
            if (Types.OPTIONAL.equals(name)) {
                return true;
            }
            if (!WRAPPER_TYPES.contains(name)
                    || Types.RESPONSE_ENTITY.equals(name)
                    || Types.HTTP_ENTITY.equals(name)
                    || Types.QUARKUS_REST_RESPONSE.equals(name)) {
                return false;
            }
            JavaType argument = firstTypeArgument(current);
            if (argument == null) {
                return false;
            }
            current = argument;
        }
        throw new IllegalStateException("REST response wrapper depth exceeds analysis bound");
    }

    /**
     * The status a Quarkus REST {@code @ResponseStatus(int)} declares, as the Spring {@code HttpStatus} constant
     * name the rules compare against (for example {@code 201} becomes {@code CREATED}); empty when absent.
     */
    private static String quarkusResponseStatus(JavaMethod method) {
        Optional<JavaAnnotation<JavaMethod>> annotation = method.tryGetAnnotationOfType(Types.QUARKUS_RESPONSE_STATUS);
        if (annotation.isEmpty()) {
            return "";
        }
        Object value = annotation.get().get("value").orElse(null);
        return value instanceof Integer code ? HttpStatusNames.name(code) : "";
    }

    /** Lower-cased header names declared through Quarkus REST {@code @ResponseHeader} (repeatable). */
    private static List<String> quarkusResponseHeaders(JavaMethod method) {
        List<String> names = new ArrayList<>();
        method.tryGetAnnotationOfType(Types.QUARKUS_RESPONSE_HEADER)
                .ifPresent(annotation -> addHeaderName(names, annotation));
        method.tryGetAnnotationOfType(Types.QUARKUS_RESPONSE_HEADERS)
                .flatMap(container -> container.get("value"))
                .filter(Object[].class::isInstance)
                .ifPresent(values -> {
                    for (Object value : (Object[]) values) {
                        if (value instanceof JavaAnnotation<?> annotation) {
                            addHeaderName(names, annotation);
                        }
                    }
                });
        return dedupe(names);
    }

    private static void addHeaderName(List<String> names, JavaAnnotation<?> annotation) {
        annotation
                .get("name")
                .filter(String.class::isInstance)
                .map(name -> ((String) name).trim().toLowerCase(Locale.ROOT))
                .filter(name -> !name.isEmpty())
                .ifPresent(names::add);
    }

    private static String responseStatusValue(JavaMethod method, JavaClass type) {
        String value = responseStatusValue(method.tryGetAnnotationOfType(Types.RESPONSE_STATUS));
        if (!value.isEmpty()) {
            return value;
        }
        return responseStatusValue(type.tryGetAnnotationOfType(Types.RESPONSE_STATUS));
    }

    private static String responseStatusValue(Optional<? extends JavaAnnotation<?>> annotation) {
        if (annotation.isEmpty()) {
            return "";
        }
        JavaAnnotation<?> ann = annotation.get();
        // @ResponseStatus declares "value" and "code" as @AliasFor each other, both defaulting to
        // INTERNAL_SERVER_ERROR. ArchUnit reads raw attributes (no @AliasFor resolution), so whichever
        // attribute the developer set holds the real status while the other stays at the default. Prefer
        // the non-default attribute; fall back to the default only when neither was overridden.
        String fallback = "";
        for (String key : List.of("value", "code")) {
            Optional<Object> raw = ann.get(key);
            if (raw.isPresent() && raw.get() instanceof JavaEnumConstant enumConstant) {
                String name = enumConstant.name();
                if (!"INTERNAL_SERVER_ERROR".equals(name)) {
                    return name;
                }
                fallback = name;
            }
        }
        return fallback;
    }

    /**
     * The exception types a Spring {@code @ExceptionHandler} declares: the annotation's explicit
     * {@code value()} when present, otherwise the method's {@code Throwable} parameters (Spring's own rule).
     */
    private static List<String> springHandledExceptionTypes(JavaMethod method) {
        Optional<JavaAnnotation<JavaMethod>> annotation = method.tryGetAnnotationOfType(Types.EXCEPTION_HANDLER);
        if (annotation.isPresent()) {
            List<String> types = annotationClassNames(annotation.get(), "value", "exception");
            if (!types.isEmpty()) {
                return types;
            }
        }
        return exceptionParameterTypes(method);
    }

    private static List<String> annotationClassNames(JavaAnnotation<?> annotation, String... attributes) {
        List<String> types = new ArrayList<>();
        for (String attribute : attributes) {
            Object value = annotation.get(attribute).orElse(null);
            if (value instanceof Object[] values) {
                for (Object element : values) {
                    if (element instanceof JavaClass type) {
                        types.add(type.getName());
                    }
                }
            } else if (value instanceof JavaClass type) {
                types.add(type.getName());
            }
        }
        return dedupe(types);
    }

    /** Spring's declared error media types: method-level {@code produces}, falling back to class level. */
    private static List<String> springDeclaredProduces(JavaMethod method, JavaClass type) {
        // @ExceptionHandler carries its own produces() and wins, exactly as it does at runtime; the
        // error-contract catalogue reads the same attribute, so the rule and the panel agree.
        return method.tryGetAnnotationOfType(Types.EXCEPTION_HANDLER)
                .map(annotation -> stringValues(annotation, "produces"))
                .orElse(List.of());
    }

    /** JAX-RS declared error media types: method-level {@code @Produces}, falling back to class level. */
    private static List<String> declaredProduces(JavaClass type, Optional<JavaMethod> methodOpt) {
        List<String> produces = methodOpt
                .map(method -> methodStringAttr(method, Types.JAXRS_PRODUCES, "value"))
                .orElse(List.of());
        if (!produces.isEmpty()) {
            return produces;
        }
        return type.tryGetAnnotationOfType(Types.JAXRS_PRODUCES)
                .map(annotation -> stringValues(annotation, "value"))
                .orElse(List.of());
    }

    /**
     * Records the application exception types an endpoint method declares in its {@code throws} clause,
     * together with their resolved ancestors, so RAPI-ERR-009 can decide handler coverage without a class
     * hierarchy of its own. Framework and JDK exceptions are excluded: they are already mapped by the
     * framework's own default resolution, so reporting them would be noise rather than evidence.
     */
    private void collectThrownExceptions(JavaClass type, JavaMethod method) {
        try {
            for (JavaClass thrown : method.getExceptionTypes()) {
                String name = thrown.getName();
                if (name.startsWith("java.")
                        || name.startsWith("jakarta.")
                        || name.startsWith("org.springframework.")) {
                    continue;
                }
                List<String> superTypes = new ArrayList<>();
                for (JavaClass ancestor : thrown.getAllRawSuperclasses()) {
                    superTypes.add(ancestor.getName());
                }
                for (JavaClass iface : thrown.getAllRawInterfaces()) {
                    superTypes.add(iface.getName());
                }
                thrownExceptions.add(located(
                        new ThrownExceptionModel(
                                type.getSimpleName(), method.getName(), name, thrown.getSimpleName(), superTypes),
                        method));
            }
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private static boolean startsWithWord(String name, Set<String> prefixes) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String prefix : prefixes) {
            if (lower.equals(prefix)) {
                return true;
            }
            if (lower.startsWith(prefix)
                    && name.length() > prefix.length()
                    && Character.isUpperCase(name.charAt(prefix.length()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean annotated(JavaClass type, String annotationName) {
        return type.isAnnotatedWith(annotationName);
    }

    private static boolean metaAnnotated(JavaClass type, String annotationName) {
        return type.isMetaAnnotatedWith(annotationName);
    }

    private static boolean safeAnnotated(JavaClass type, String annotationName) {
        return annotated(type, annotationName);
    }

    private static boolean safeIsRecord(JavaClass type) {
        return type.isRecord();
    }

    private static boolean safeIsEnum(JavaClass type) {
        return type.isEnum();
    }

    private static boolean safeIsInterface(JavaClass type) {
        return type.isInterface();
    }

    private static String safeSimpleName(JavaClass type) {
        try {
            String simple = type.getSimpleName();
            return simple.isEmpty() ? type.getName() : simple;
        } catch (RuntimeException | LinkageError ex) {
            return type.getName();
        }
    }

    private static String simpleName(String fullName) {
        int lastDot = fullName.lastIndexOf('.');
        return lastDot >= 0 ? fullName.substring(lastDot + 1) : fullName;
    }

    private static List<String> dedupe(List<String> values) {
        return List.copyOf(new LinkedHashSet<>(values));
    }

    /**
     * True when the response body type exposes any field typed {@code java.util.Date} or
     * {@code java.util.Calendar}.
     */
    private static boolean hasLegacyDateField(JavaClass type) {
        String name = type.getName();
        if (name.startsWith("java.")
                || UNTYPED_TYPES.contains(name)
                || SCALAR_TYPES.contains(name)
                || isPrimitive(type)) {
            return false;
        }
        for (JavaField field : type.getFields()) {
            String fieldTypeName = field.getRawType().getName();
            if (Types.DATE.equals(fieldTypeName) || Types.CALENDAR.equals(fieldTypeName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the method's {@code @ExceptionHandler} annotation declares {@code Exception} or
     * {@code Throwable} in its {@code value} array.
     */
    private static boolean catchesBroadException(JavaMethod method) {
        return springHandledExceptionTypes(method).stream()
                .anyMatch(name -> "java.lang.Exception".equals(name) || "java.lang.Throwable".equals(name));
    }

    /**
     * Records exception classes annotated with {@code @ResponseStatus} for RAPI-ERR-006 detection.
     * Called for every imported class (not just controllers).
     */
    private void scanResponseStatusException(JavaClass type) {
        try {
            if (!annotated(type, Types.RESPONSE_STATUS) && !metaAnnotated(type, Types.RESPONSE_STATUS)) {
                return;
            }
            if (extendsClass(type, "java.lang.Throwable")) {
                responseStatusExceptionClasses.add(type.getName());
            }
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private void scanSpringDataWebSupport(JavaClass type) {
        try {
            if (declaresSpringDataPageViaDto(type)) {
                springDataPageViaDtoConfigured = true;
            }
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private static boolean declaresSpringDataPageViaDto(JavaClass type) {
        Optional<? extends JavaAnnotation<?>> direct =
                type.tryGetAnnotationOfType(Types.ENABLE_SPRING_DATA_WEB_SUPPORT);
        if (direct.isPresent() && isViaDtoMode(direct.get())) {
            return true;
        }
        for (JavaAnnotation<?> annotation : type.getAnnotations()) {
            Optional<? extends JavaAnnotation<?>> meta =
                    annotation.getRawType().tryGetAnnotationOfType(Types.ENABLE_SPRING_DATA_WEB_SUPPORT);
            if (meta.isPresent() && isViaDtoMode(meta.get())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isViaDtoMode(JavaAnnotation<?> annotation) {
        return annotation
                .get("pageSerializationMode")
                .filter(JavaEnumConstant.class::isInstance)
                .map(JavaEnumConstant.class::cast)
                .map(constant -> "VIA_DTO".equals(constant.name()))
                .orElse(false);
    }

    private static boolean hasNoBindingAnnotation(JavaParameter parameter) {
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            String name = annotation.getRawType().getName();
            if (name.startsWith(Types.CONSTRAINT_PACKAGE)
                    || Types.VALID.equals(name)
                    || Types.VALIDATED.equals(name)
                    || name.startsWith("io.swagger.v3.oas.annotations.")
                    || name.startsWith("org.eclipse.microprofile.openapi.annotations.")
                    || name.endsWith(".Nullable")
                    || name.endsWith(".NonNull")
                    || name.endsWith(".NotNull")) {
                continue;
            }
            return false;
        }
        return true;
    }

    private static boolean isUnannotatedSimpleRequestParamParameter(JavaParameter parameter) {
        JavaClass raw = parameter.getRawType();
        if (Types.OPTIONAL.equals(raw.getName())) {
            JavaType inner = firstTypeArgument(parameter.getType());
            if (inner == null) {
                return false;
            }
            raw = inner.toErasure();
        }
        return isUnannotatedSimpleRequestParamType(raw);
    }

    private static boolean isUnannotatedSimpleRequestParamType(JavaClass type) {
        if (type.isPrimitive()) {
            return true;
        }
        String name = type.getName();
        if (SCALAR_TYPES.contains(name) || SIMPLE_PATH_SCALAR_TYPES.contains(name)) {
            return true;
        }
        if (name.startsWith("java.time.") && !"java.time.ZoneId".equals(name) && !"java.time.Clock".equals(name)) {
            return true;
        }
        return safeIsEnum(type) && !name.startsWith("org.springframework.") && !name.startsWith("jakarta.");
    }

    private boolean safeIsMultipartOrFormParameter(JavaParameter parameter) {
        try {
            return isMultipartOrFormParameter(parameter);
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
            return false;
        }
    }

    private boolean isMultipartOrFormParameter(JavaParameter parameter) {
        if (parameter.isAnnotatedWith(Types.REQUEST_PART)
                || parameter.isAnnotatedWith(Types.JAXRS_FORM_PARAM)
                || parameter.isAnnotatedWith(Types.REST_FORM)
                || parameter.isAnnotatedWith(Types.MULTIPART_FORM)) {
            return true;
        }
        JavaClass raw = parameter.getRawType();
        if (MULTIPART_PARAMETER_TYPES.contains(raw.getName())) {
            return true;
        }
        if (raw.isArray()
                && MULTIPART_PARAMETER_TYPES.contains(raw.getComponentType().getName())) {
            return true;
        }
        if ((NESTED_MAP_TYPES.contains(raw.getName()) || Types.MULTI_VALUE_MAP.equals(raw.getName()))
                && parameter.getType() instanceof JavaParameterizedType parameterized) {
            for (JavaType argument : parameterized.getActualTypeArguments()) {
                if (MULTIPART_PARAMETER_TYPES.contains(
                        unwrapWildcardUpperBound(argument).toErasure().getName())) {
                    return true;
                }
            }
        }
        JavaClass unwrapped = requestPayload(parameter);
        if (MULTIPART_PARAMETER_TYPES.contains(unwrapped.getName())) {
            return true;
        }
        if (!parameter.isAnnotatedWith(Types.REQUEST_BODY)
                && (parameter.isAnnotatedWith(Types.JAXRS_BEAN_PARAM)
                        || parameter.isAnnotatedWith(Types.MODEL_ATTRIBUTE)
                        || !isFrameworkOrJdkType(raw.getName()))) {
            for (JavaField field : KotlinBytecode.declaredFields(raw)) {
                if (field.getModifiers().contains(JavaModifier.STATIC)) {
                    continue;
                }
                if (field.isAnnotatedWith(Types.REST_FORM)
                        || field.isAnnotatedWith(Types.JAXRS_FORM_PARAM)
                        || MULTIPART_PARAMETER_TYPES.contains(field.getRawType().getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private void safeCollectMissingNestedValidFields(
            JavaClass payload,
            List<MissingNestedValidField> missingNestedValidFields,
            Set<String> paramOnlyValidProperties) {
        try {
            collectMissingNestedValidFields(
                    payload, missingNestedValidFields, paramOnlyValidProperties, new LinkedHashSet<>(), 0);
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private record NestedCandidate(JavaClass type, Integer typeArgumentIndex, boolean isMapKey) {}

    private void collectMissingNestedValidFields(
            JavaClass currentDto,
            List<MissingNestedValidField> sink,
            Set<String> paramOnlyValidProperties,
            Set<String> visited,
            int depth) {
        if (depth >= MAX_NESTED_DTO_DEPTH || currentDto == null || !visited.add(currentDto.getName())) {
            return;
        }
        if (isSimpleBodyType(currentDto)
                || safeIsInterface(currentDto)
                || safeIsEnum(currentDto)
                || isPrimitive(currentDto)
                || isFrameworkOrJdkType(currentDto.getName())) {
            return;
        }
        JavaClass cursor = currentDto;
        for (int superDepth = 0;
                superDepth < 5
                        && cursor != null
                        && !"java.lang.Object".equals(cursor.getName())
                        && !"java.lang.Record".equals(cursor.getName());
                superDepth++) {
            Map<String, Set<String>> typeAnnotations = memberTypeAnnotations(cursor);
            List<JavaField> fields = new ArrayList<>(KotlinBytecode.declaredFields(cursor));
            fields.sort(java.util.Comparator.comparing(JavaField::getName));
            for (JavaField field : fields) {
                if (field.getModifiers().contains(JavaModifier.STATIC)
                        || field.getModifiers().contains(JavaModifier.TRANSIENT)) {
                    continue;
                }
                if (paramOnlyValidProperties.contains(cursor.getName() + "#" + field.getName())) {
                    continue;
                }
                for (NestedCandidate candidate : nestedCandidateTypes(field)) {
                    JavaClass childType = candidate.type();
                    if (childType == null
                            || isSimpleBodyType(childType)
                            || safeIsInterface(childType)
                            || safeIsEnum(childType)
                            || isPrimitive(childType)
                            || isFrameworkOrJdkType(childType.getName())) {
                        continue;
                    }
                    boolean cascaded = hasValidCascadeOnField(cursor, field, candidate, typeAnnotations);
                    if (cascaded) {
                        collectMissingNestedValidFields(
                                childType, sink, paramOnlyValidProperties, new LinkedHashSet<>(visited), depth + 1);
                    } else if (declaresValidationConstraints(childType)) {
                        sink.add(new MissingNestedValidField(
                                safeSimpleName(currentDto) + "." + field.getName(),
                                currentDto.getName(),
                                childType.getName()));
                    }
                }
            }
            cursor = cursor.getRawSuperclass().orElse(null);
        }
    }

    private static List<NestedCandidate> nestedCandidateTypes(JavaField field) {
        JavaClass raw = field.getRawType();
        if (raw.isArray()) {
            return List.of(new NestedCandidate(raw.getComponentType(), null, false));
        }
        String rawName = raw.getName();
        if (NESTED_COLLECTION_TYPES.contains(rawName)) {
            JavaType element = firstTypeArgument(field.getType());
            return element != null ? List.of(new NestedCandidate(element.toErasure(), 0, false)) : List.of();
        }
        if (NESTED_MAP_TYPES.contains(rawName)) {
            if (field.getType() instanceof JavaParameterizedType parameterized) {
                List<JavaType> arguments = parameterized.getActualTypeArguments();
                List<NestedCandidate> candidates = new ArrayList<>();
                for (int i = 0; i < arguments.size(); i++) {
                    candidates.add(new NestedCandidate(
                            unwrapWildcardUpperBound(arguments.get(i)).toErasure(), i, i == 0));
                }
                return candidates;
            }
            return List.of();
        }
        return List.of(new NestedCandidate(raw, null, false));
    }

    private static boolean hasValidCascadeOnField(
            JavaClass owner, JavaField field, NestedCandidate candidate, Map<String, Set<String>> typeAnnotations) {
        String fieldName = field.getName();
        String capitalized = Character.toUpperCase(fieldName.charAt(0)) + fieldName.substring(1);
        Set<String> accessorNames = Set.of(fieldName, "get" + capitalized, "is" + capitalized);
        if (!candidate.isMapKey()) {
            if (field.isAnnotatedWith(Types.VALID)
                    || typeAnnotations
                            .getOrDefault("field:" + fieldName + ":root", Set.of())
                            .contains(Types.VALID)) {
                return true;
            }
            for (JavaMethod method : KotlinBytecode.declaredMethods(owner)) {
                if (method.getRawParameterTypes().isEmpty() && accessorNames.contains(method.getName())) {
                    if (method.isAnnotatedWith(Types.VALID)
                            || typeAnnotations
                                    .getOrDefault("method:" + method.getName() + ":root", Set.of())
                                    .contains(Types.VALID)) {
                        return true;
                    }
                }
            }
        }
        if (candidate.typeArgumentIndex() != null) {
            String pathKey = candidate.typeArgumentIndex() + ";";
            if (typeAnnotations
                    .getOrDefault("field:" + fieldName + ":" + pathKey, Set.of())
                    .contains(Types.VALID)) {
                return true;
            }
            for (JavaMethod method : KotlinBytecode.declaredMethods(owner)) {
                if (method.getRawParameterTypes().isEmpty()
                        && accessorNames.contains(method.getName())
                        && typeAnnotations
                                .getOrDefault("method:" + method.getName() + ":" + pathKey, Set.of())
                                .contains(Types.VALID)) {
                    return true;
                }
            }
        } else if (typeAnnotations.getOrDefault("field:" + fieldName, Set.of()).contains(Types.VALID)) {
            return true;
        }
        return false;
    }

    private boolean declaresValidationConstraints(JavaClass type) {
        var constraints = requestPayloadConstraints.inspect(type);
        if (constraints == RestApiModel.ValidationConstraints.UNKNOWN) {
            incomplete = true;
        }
        return constraints == RestApiModel.ValidationConstraints.PRESENT;
    }

    private Map<String, Set<String>> memberTypeAnnotations(JavaClass type) {
        return typeAnnotationsCache.computeIfAbsent(type.getName(), ignored -> {
            try {
                return ArchUnitLocations.classFile(type)
                        .map(ClassFileFacts::memberTypeAnnotations)
                        .orElse(Map.of());
            } catch (RuntimeException | LinkageError ex) {
                return Map.of();
            }
        });
    }

    private static boolean isFrameworkOrJdkType(String className) {
        return className.startsWith("java.")
                || className.startsWith("javax.")
                || className.startsWith("jakarta.")
                || className.startsWith("kotlin.")
                || className.startsWith("kotlinx.")
                || className.startsWith("org.springframework.web.")
                || className.startsWith("org.springframework.http.")
                || className.startsWith("org.springframework.data.")
                || className.startsWith("org.springframework.core.")
                || className.startsWith("org.springframework.beans.")
                || className.startsWith("org.springframework.context.")
                || className.startsWith("org.springframework.security.")
                || className.startsWith("org.springframework.validation.")
                || className.startsWith("org.springframework.stereotype.")
                || className.startsWith("io.quarkus.arc.")
                || className.startsWith("io.quarkus.security.")
                || className.startsWith("io.quarkus.resteasy.")
                || className.startsWith("io.quarkus.panache.")
                || className.startsWith("org.jboss.resteasy.")
                || className.startsWith("io.smallrye.")
                || className.startsWith("io.vertx.")
                || className.startsWith("reactor.")
                || className.startsWith("com.fasterxml.jackson.")
                || className.startsWith("tools.jackson.");
    }

    private static boolean isProblemDetailType(JavaClass bodyClass) {
        String simple = safeSimpleName(bodyClass);
        return bodyClass.isAssignableTo(Types.PROBLEM_DETAIL)
                || bodyClass.isAssignableTo(Types.ERROR_RESPONSE)
                || bodyClass.isAssignableTo("io.quarkiverse.resteasy.problem.HttpProblem")
                || bodyClass.isAssignableTo("org.zalando.problem.Problem")
                || "ProblemDetail".equals(simple)
                || "HttpProblem".equals(simple);
    }

    private boolean isUntypedOrRawPatchBody(JavaType parameterType) {
        JavaType unwrapped = unwrapWrappers(parameterType);
        JavaClass raw = unwrapped.toErasure();
        if (isUntypedOrRawPatchClass(raw)) {
            return true;
        }
        if (isCollection(raw)) {
            JavaType element = elementType(unwrapped);
            if (element != null) {
                JavaClass elementRaw = unwrapWrappers(element).toErasure();
                return isUntypedJsonOrMapClass(elementRaw);
            }
        }
        return false;
    }

    private static boolean isUntypedOrRawPatchClass(JavaClass raw) {
        if (raw.isArray() && "byte".equals(raw.getComponentType().getName())) {
            return true;
        }
        String name = raw.getName();
        return "java.lang.String".equals(name)
                || "java.lang.CharSequence".equals(name)
                || "byte[]".equals(name)
                || "[B".equals(name)
                || isUntypedJsonOrMapClass(raw);
    }

    private static boolean isUntypedJsonOrMapClass(JavaClass raw) {
        String name = raw.getName();
        return UNTYPED_TYPES.contains(name)
                || NESTED_MAP_TYPES.contains(name)
                || "com.fasterxml.jackson.databind.node.ArrayNode".equals(name)
                || "tools.jackson.databind.node.ArrayNode".equals(name)
                || "com.fasterxml.jackson.core.TreeNode".equals(name)
                || "tools.jackson.core.TreeNode".equals(name)
                || raw.isAssignableTo("java.util.Map")
                || raw.isAssignableTo("com.fasterxml.jackson.databind.JsonNode")
                || raw.isAssignableTo("tools.jackson.databind.JsonNode");
    }

    private static boolean isScalarNumericParameter(JavaParameter parameter) {
        JavaClass raw = parameter.getRawType();
        if (Types.OPTIONAL.equals(raw.getName())) {
            JavaType inner = firstTypeArgument(parameter.getType());
            if (inner == null) {
                return false;
            }
            raw = inner.toErasure();
        }
        return SCALAR_NUMERIC_TYPES.contains(raw.getName());
    }

    private static boolean hasUpperBoundConstraint(
            JavaParameter parameter, JavaMethod method, Map<String, Set<String>> methodParamTypeAnns) {
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            JavaClass annType = annotation.getRawType();
            String annName = annType.getName();
            if (UPPER_BOUND_CONSTRAINT_TYPES.contains(annName)
                    || annType.isMetaAnnotatedWith("jakarta.validation.constraints.Max")
                    || annType.isMetaAnnotatedWith("jakarta.validation.constraints.DecimalMax")
                    || annType.isMetaAnnotatedWith("org.hibernate.validator.constraints.Range")) {
                return true;
            }
        }
        String key = method.getName() + method.getDescriptor() + "#" + parameter.getIndex();
        Set<String> typeAnns = methodParamTypeAnns.getOrDefault(key, Set.of());
        for (String annName : typeAnns) {
            if (UPPER_BOUND_CONSTRAINT_TYPES.contains(annName)) {
                return true;
            }
        }
        return false;
    }

    private Map<String, Set<String>> methodParameterTypeAnnotations(JavaClass type) {
        return parameterTypeAnnotationsCache.computeIfAbsent(type.getName(), ignored -> {
            try {
                return ArchUnitLocations.classFile(type)
                        .flatMap(RestApiHandlerModelBuilder::readClassBytes)
                        .map(RestApiHandlerModelBuilder::parseMethodParameterTypeAnnotations)
                        .orElse(Map.of());
            } catch (RuntimeException | LinkageError ex) {
                return Map.of();
            }
        });
    }

    private static Map<String, Set<String>> parseMethodParameterTypeAnnotations(byte[] bytes) {
        Map<String, Set<String>> result = new HashMap<>();
        new ClassReader(bytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String descriptor, String signature, String[] exceptions) {
                                String methodKey = name + descriptor + "#";
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public AnnotationVisitor visitTypeAnnotation(
                                            int typeRef, TypePath typePath, String annDescriptor, boolean visible) {
                                        TypeReference ref = new TypeReference(typeRef);
                                        if (ref.getSort() == TypeReference.METHOD_FORMAL_PARAMETER) {
                                            String className =
                                                    Type.getType(annDescriptor).getClassName();
                                            result.computeIfAbsent(
                                                            methodKey + ref.getFormalParameterIndex(),
                                                            k -> new LinkedHashSet<>())
                                                    .add(className);
                                        }
                                        return null;
                                    }
                                };
                            }
                        },
                        ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result;
    }

    private void safeCollectKotlinParamOnlyConstraints(
            JavaClass payload, List<KotlinParamOnlyConstraint> sink, Set<String> paramOnlyValidProperties) {
        try {
            collectKotlinParamOnlyConstraints(payload, sink, paramOnlyValidProperties, new LinkedHashSet<>(), 0);
        } catch (RuntimeException | LinkageError ex) {
            incomplete = true;
        }
    }

    private void collectKotlinParamOnlyConstraints(
            JavaClass currentDto,
            List<KotlinParamOnlyConstraint> sink,
            Set<String> paramOnlyValidProperties,
            Set<String> visited,
            int depth) {
        if (depth >= MAX_NESTED_DTO_DEPTH || currentDto == null || !visited.add(currentDto.getName())) {
            return;
        }
        if (isSimpleBodyType(currentDto)
                || safeIsInterface(currentDto)
                || safeIsEnum(currentDto)
                || isPrimitive(currentDto)
                || isFrameworkOrJdkType(currentDto.getName())) {
            return;
        }
        Map<String, Set<String>> typeAnnotations = memberTypeAnnotations(currentDto);
        Set<String> paramCascadedFieldNames = new LinkedHashSet<>();
        if (KotlinBytecode.isKotlinClass(currentDto)) {
            inspectKotlinDtoPrimaryConstructors(
                    currentDto, typeAnnotations, sink, paramOnlyValidProperties, paramCascadedFieldNames);
        }
        List<JavaField> fields = new ArrayList<>(KotlinBytecode.declaredFields(currentDto));
        fields.sort(java.util.Comparator.comparing(JavaField::getName));
        for (JavaField field : fields) {
            if (field.getModifiers().contains(JavaModifier.STATIC)
                    || field.getModifiers().contains(JavaModifier.TRANSIENT)) {
                continue;
            }
            for (NestedCandidate candidate : nestedCandidateTypes(field)) {
                JavaClass childType = candidate.type();
                if (childType == null
                        || isSimpleBodyType(childType)
                        || safeIsInterface(childType)
                        || safeIsEnum(childType)
                        || isPrimitive(childType)
                        || isFrameworkOrJdkType(childType.getName())) {
                    continue;
                }
                if (hasValidCascadeOnField(currentDto, field, candidate, typeAnnotations)
                        || paramCascadedFieldNames.contains(field.getName())) {
                    collectKotlinParamOnlyConstraints(
                            childType, sink, paramOnlyValidProperties, new LinkedHashSet<>(visited), depth + 1);
                }
            }
        }
    }

    private void inspectKotlinDtoPrimaryConstructors(
            JavaClass dtoClass,
            Map<String, Set<String>> typeAnnotations,
            List<KotlinParamOnlyConstraint> sink,
            Set<String> paramOnlyValidProperties,
            Set<String> paramCascadedFieldNames) {
        List<JavaConstructor> constructors = KotlinBytecode.declaredConstructors(dtoClass);
        List<JavaConstructor> primaryCandidates = constructors.stream()
                .filter(ctor -> ctor.getConstructorCallsFromSelf().stream()
                        .noneMatch(call -> call.getTargetOwner().equals(dtoClass)))
                .toList();
        if (primaryCandidates.isEmpty()) {
            primaryCandidates = constructors;
        }
        Optional<byte[]> classBytes =
                ArchUnitLocations.classFile(dtoClass).flatMap(RestApiHandlerModelBuilder::readClassBytes);
        Map<String, JavaField> fieldsByName = new HashMap<>();
        for (JavaField field : KotlinBytecode.declaredFields(dtoClass)) {
            if (!field.getModifiers().contains(JavaModifier.STATIC)) {
                fieldsByName.put(field.getName(), field);
            }
        }
        List<JavaMethod> declaredMethods = KotlinBytecode.declaredMethods(dtoClass);

        for (JavaConstructor constructor : primaryCandidates) {
            List<JavaParameter> parameters = constructor.getParameters();
            if (parameters.isEmpty()) {
                continue;
            }
            boolean anyConstraintParam = parameters.stream()
                    .anyMatch(param -> !validationAnnotations(param).isEmpty());
            if (!anyConstraintParam) {
                continue;
            }
            KotlinCtorParamBindings bindings = classBytes
                    .map(bytes -> inspectKotlinConstructor(bytes, dtoClass.getName(), constructor.getDescriptor()))
                    .orElse(KotlinCtorParamBindings.EMPTY);

            for (JavaParameter parameter : parameters) {
                List<String> constraintTypes = validationAnnotations(parameter);
                if (constraintTypes.isEmpty()) {
                    continue;
                }
                int index = parameter.getIndex();
                String fieldName = bindings.fieldNameForParameter(index);
                String paramName = bindings.paramNameForParameter(index);
                String propertyName = fieldName != null ? fieldName : paramName;
                JavaField matchedField = propertyName != null
                        ? fieldsByName.get(propertyName)
                        : fallbackFieldForParameter(constructor, parameter, fieldsByName.values());
                if (matchedField == null && fieldName != null) {
                    matchedField = fieldsByName.get(fieldName);
                }
                if (propertyName == null && matchedField != null) {
                    propertyName = matchedField.getName();
                }

                for (String annTypeName : constraintTypes) {
                    if (isConstraintPresentOnFieldOrGetter(
                            annTypeName, propertyName, matchedField, declaredMethods, typeAnnotations)) {
                        continue;
                    }
                    String propLabel = propertyName != null ? propertyName : "arg" + index;
                    sink.add(new KotlinParamOnlyConstraint(
                            safeSimpleName(dtoClass) + "." + propLabel, simpleName(annTypeName), dtoClass.getName()));
                    if (Types.VALID.equals(annTypeName) && propertyName != null) {
                        paramOnlyValidProperties.add(dtoClass.getName() + "#" + propertyName);
                        paramCascadedFieldNames.add(propertyName);
                    }
                }
            }
        }
    }

    private static List<String> validationAnnotations(JavaParameter parameter) {
        List<String> matched = new ArrayList<>();
        for (JavaAnnotation<JavaParameter> annotation : parameter.getAnnotations()) {
            JavaClass rawType = annotation.getRawType();
            String name = rawType.getName();
            if (Types.VALID.equals(name)
                    || name.startsWith(Types.CONSTRAINT_PACKAGE)
                    || rawType.isAnnotatedWith("jakarta.validation.Constraint")
                    || isRepeatableConstraintContainer(annotation)) {
                matched.add(name);
            }
        }
        return matched;
    }

    private static boolean isRepeatableConstraintContainer(JavaAnnotation<?> annotation) {
        Object value = annotation.get("value").orElse(null);
        if (!(value instanceof Object[] elements) || elements.length == 0) {
            return false;
        }
        for (Object element : elements) {
            if (element instanceof JavaAnnotation<?> nested) {
                JavaClass nestedType = nested.getRawType();
                if (nestedType.getName().startsWith(Types.CONSTRAINT_PACKAGE)
                        || nestedType.isAnnotatedWith("jakarta.validation.Constraint")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isConstraintPresentOnFieldOrGetter(
            String annotationTypeName,
            String propertyName,
            JavaField matchedField,
            List<JavaMethod> declaredMethods,
            Map<String, Set<String>> typeAnnotations) {
        if (matchedField != null
                && hasMemberOrTypeUseAnnotation(
                        matchedField.isAnnotatedWith(annotationTypeName),
                        "field:" + matchedField.getName(),
                        annotationTypeName,
                        typeAnnotations)) {
            return true;
        }
        Set<String> candidateGetters = getterNames(propertyName);
        for (JavaMethod method : declaredMethods) {
            if (!method.getRawParameterTypes().isEmpty()
                    || method.getModifiers().contains(JavaModifier.STATIC)
                    || "void".equals(method.getRawReturnType().getName())) {
                continue;
            }
            String methodName = method.getName();
            boolean nameMatches = candidateGetters.contains(methodName);
            boolean readsMatchedField = matchedField != null
                    && !"toString".equals(methodName)
                    && !"hashCode".equals(methodName)
                    && method.getFieldAccesses().stream()
                            .anyMatch(access -> access.getAccessType() == JavaFieldAccess.AccessType.GET
                                    && access.getTarget()
                                            .resolveMember()
                                            .filter(matchedField::equals)
                                            .isPresent());
            if ((nameMatches || readsMatchedField)
                    && hasMemberOrTypeUseAnnotation(
                            method.isAnnotatedWith(annotationTypeName),
                            "method:" + methodName,
                            annotationTypeName,
                            typeAnnotations)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMemberOrTypeUseAnnotation(
            boolean directAnnotated,
            String memberPrefix,
            String annotationTypeName,
            Map<String, Set<String>> typeAnnotations) {
        if (directAnnotated) {
            return true;
        }
        return typeAnnotations.getOrDefault(memberPrefix, Set.of()).contains(annotationTypeName)
                || typeAnnotations
                        .getOrDefault(memberPrefix + ":root", Set.of())
                        .contains(annotationTypeName);
    }

    private static Set<String> getterNames(String propertyName) {
        if (propertyName == null || propertyName.isEmpty()) {
            return Set.of();
        }
        String capitalized = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        return Set.of(propertyName, "get" + capitalized, "is" + capitalized);
    }

    private static JavaField fallbackFieldForParameter(
            JavaConstructor constructor, JavaParameter parameter, Iterable<JavaField> fields) {
        String paramType = parameter.getRawType().getName();
        JavaField match = null;
        for (JavaField field : fields) {
            if (!field.getRawType().getName().equals(paramType)) {
                continue;
            }
            boolean setByCtor = constructor.getFieldAccesses().stream()
                    .anyMatch(access -> access.getAccessType() == JavaFieldAccess.AccessType.SET
                            && access.getTarget()
                                    .resolveMember()
                                    .filter(field::equals)
                                    .isPresent());
            if (setByCtor) {
                if (match != null) {
                    return null;
                }
                match = field;
            }
        }
        return match;
    }

    private record KotlinCtorParamBindings(
            int[] paramSlots,
            List<String> methodParamNames,
            Map<Integer, String> slotToField,
            Map<Integer, String> slotToLocalName) {

        static final KotlinCtorParamBindings EMPTY =
                new KotlinCtorParamBindings(new int[0], List.of(), Map.of(), Map.of());

        String fieldNameForParameter(int index) {
            return index >= 0 && index < paramSlots.length ? slotToField.get(paramSlots[index]) : null;
        }

        String paramNameForParameter(int index) {
            if (index >= 0 && index < methodParamNames.size()) {
                String mp = methodParamNames.get(index);
                if (mp != null && !mp.isBlank()) {
                    return mp;
                }
            }
            return index >= 0 && index < paramSlots.length ? slotToLocalName.get(paramSlots[index]) : null;
        }
    }

    private static KotlinCtorParamBindings inspectKotlinConstructor(
            byte[] classBytes, String className, String constructorDescriptor) {
        Type[] argTypes = Type.getArgumentTypes(constructorDescriptor);
        int[] paramSlots = new int[argTypes.length];
        int nextSlot = 1;
        for (int i = 0; i < argTypes.length; i++) {
            paramSlots[i] = nextSlot;
            nextSlot += argTypes[i].getSize();
        }
        String internalOwner = className.replace('.', '/');
        List<String> methodParamNames = new ArrayList<>();
        Map<Integer, String> slotToField = new HashMap<>();
        Map<Integer, String> slotToLocalName = new HashMap<>();

        new ClassReader(classBytes)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String name, String descriptor, String signature, String[] exceptions) {
                                if (!"<init>".equals(name) || !constructorDescriptor.equals(descriptor)) {
                                    return null;
                                }
                                return new MethodVisitor(Opcodes.ASM9) {
                                    private int lastParamVar = -1;

                                    @Override
                                    public void visitParameter(String paramName, int paramAccess) {
                                        methodParamNames.add(
                                                paramName == null || (paramAccess & Opcodes.ACC_SYNTHETIC) != 0
                                                        ? ""
                                                        : paramName);
                                    }

                                    @Override
                                    public void visitVarInsn(int opcode, int varIndex) {
                                        if (opcode == Opcodes.ILOAD
                                                || opcode == Opcodes.LLOAD
                                                || opcode == Opcodes.FLOAD
                                                || opcode == Opcodes.DLOAD
                                                || opcode == Opcodes.ALOAD) {
                                            if (varIndex > 0) {
                                                lastParamVar = varIndex;
                                            }
                                        } else {
                                            lastParamVar = -1;
                                        }
                                    }

                                    @Override
                                    public void visitFieldInsn(
                                            int opcode, String owner, String fieldName, String fieldDescriptor) {
                                        if (opcode == Opcodes.PUTFIELD
                                                && internalOwner.equals(owner)
                                                && lastParamVar > 0) {
                                            slotToField.putIfAbsent(lastParamVar, fieldName);
                                        }
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitTypeInsn(int opcode, String type) {
                                        if (opcode != Opcodes.CHECKCAST) {
                                            lastParamVar = -1;
                                        }
                                    }

                                    @Override
                                    public void visitInsn(int opcode) {
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitIntInsn(int opcode, int operand) {
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitLdcInsn(Object value) {
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitMethodInsn(
                                            int opcode,
                                            String owner,
                                            String methodName,
                                            String methodDescriptor,
                                            boolean isInterface) {
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitJumpInsn(int opcode, Label label) {
                                        lastParamVar = -1;
                                    }

                                    @Override
                                    public void visitLocalVariable(
                                            String localName,
                                            String localDescriptor,
                                            String localSignature,
                                            Label start,
                                            Label end,
                                            int index) {
                                        if (index > 0
                                                && localName != null
                                                && !localName.isBlank()
                                                && !"this".equals(localName)
                                                && !"<this>".equals(localName)) {
                                            slotToLocalName.putIfAbsent(index, localName);
                                        }
                                    }
                                };
                            }
                        },
                        ClassReader.SKIP_FRAMES);

        return new KotlinCtorParamBindings(paramSlots, methodParamNames, slotToField, slotToLocalName);
    }

    private static Optional<byte[]> readClassBytes(URI uri) {
        if (uri == null) {
            return Optional.empty();
        }
        try {
            URLConnection connection = uri.toURL().openConnection();
            connection.setUseCaches(false);
            try (var input = connection.getInputStream()) {
                byte[] bytes = input.readNBytes(MAX_CLASS_BYTES + 1);
                return bytes.length > MAX_CLASS_BYTES ? Optional.empty() : Optional.of(bytes);
            }
        } catch (IOException | RuntimeException ex) {
            return Optional.empty();
        }
    }
}
