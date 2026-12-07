# REST API checks

The REST API panel runs a fixed, zero-config ruleset against the host application's compiled web declarations:
Spring MVC and Spring WebFlux controllers, or JAX-RS/Quarkus REST resource methods. It reports declaration conflicts
and conditional design-review prompts, not a verdict on the application's runtime HTTP behavior. Its separate
API exposure inventory adds bounded route, OpenAPI and authentication observations.

> **Release status:** This page follows the current source. Items marked **Unreleased** are not in the latest release.

There are **53 active rules across 8 categories**, plus **15 retired rule IDs** reserved in
`RestApiRuleRegistry.RETIRED_RULE_IDS` (`RAPI-MAP-004`, `RAPI-MAP-008`, `RAPI-NAME-002`, `RAPI-NAME-004`,
`RAPI-RESP-004`, `RAPI-RESP-008`, `RAPI-VALID-005`, `RAPI-DTO-004`, `RAPI-VER-002`, `RAPI-VER-005`, `RAPI-ERR-002`,
`RAPI-ERR-011`, `RAPI-DOC-001`, `RAPI-DOC-002`, and `RAPI-DOC-003`). Retired IDs are removed from active scan
evaluation because their declaration evidence cannot establish an HTTP contract defect, and they are never reused so
saved dismissals keep their identity. The
[complete audit disposition ledger](#complete-audit-disposition-ledger) records the original 56 decisions, and the
[contract-defect audit](#contract-defect-audit-2026) records the later removals, fixes, and additions.

> **Unreleased change:** three rules (RAPI-MAP-014, RAPI-VALID-008, RAPI-PAGE-005) were added and the 15 retired IDs
> left scan evaluation; the latest release has 65 rule definitions, 50 of which can emit findings, and
> still evaluates the 15 retired definitions, which always return `SKIPPED`.

::: tip Reading more than the preview
The ten-entry `sampleViolations` preview does not cap `violationCount`. **View violations** and
`GET <api>/rest-api/rules/{id}/violations?scanId=...&offset=0&limit=100` read bounded retained details from the
same scan without re-importing declarations. Retention truncation is separate from declaration coverage; see
[snapshot, retention, and MCP/CLI retrieval](features/advisors.md#reading-every-retained-violation).
:::

Rules are registered in
[`RestApiRuleRegistry`](https://github.com/jdubois/boot-ui/blob/main/bootui-engine/src/main/java/io/github/jdubois/bootui/engine/restapi/RestApiRuleRegistry.java)
and implemented by
[`RestApiRules.java`](https://github.com/jdubois/boot-ui/blob/main/bootui-engine/src/main/java/io/github/jdubois/bootui/engine/restapi/RestApiRules.java)
and the category rule classes in the framework-neutral `bootui-engine` module. MVC, WebFlux, and Quarkus share this
catalogue; Spring-only checks use Spring declarations, including when both frameworks occur in the imported model.

## What BootUI does

Missing required handler evidence qualifies usable known-findings scores. Retired and deliberately inapplicable
rules do not themselves create coverage gaps. See the shared
[score eligibility policy](features/advisors.md#score-eligibility).

The scanner resolves application base packages from Spring's `AutoConfigurationPackages` or Quarkus's build-time
Jandex index, imports compiled classes with ArchUnit, and derives a bounded, read-only handler model. It records
observable HTTP methods, paths, binding annotations, media declarations, response shapes, validation annotations,
and declared exception types. Standard and custom JAX-RS `@HttpMethod` annotations are supported. Imports are limited
to application packages, never an unbounded classpath scan.

Scanning is explicit and on demand. Reading the panel does not invoke application handlers, send requests, or start
network work. The last report is cached. ArchUnit and resolvable application base packages are required for availability;
the Spring starter supplies ArchUnit transitively.

### API exposure inventory

> **Unreleased:** added after the latest release, including the report `exposure` object.

The explicit REST API scan also captures an **API exposure inventory**, without changing the existing rule scores or
dismissals. Spring MVC and WebFlux read the available Actuator mappings; Quarkus reads its build-time JAX-RS
declarations, which are not a complete live route table. BootUI and framework handlers are excluded. Routes whose
application ownership cannot be established are counted separately rather than claimed as application endpoints.
The inventory inspects at most 10,000 rows and retains at most 1,000 method/path entries; truncation is disclosed.

An endpoint is **documented** when its method and path occur in an already-generated, in-process Springdoc or
SmallRye OpenAPI model. BootUI does not request an API-docs URL, generate a document, or invoke application
customizers or filters. If no model is cached or materialized, documentation is **not available**; missing operations
in a partially readable model are **unknown**, not undocumented. Template parameter names do not affect a supported
path match. Unsupported route patterns and mappings with no specific method remain unknown.

Authentication is a best-effort interpretation of supported Spring Security filter-chain metadata or Quarkus HTTP
permission and endpoint annotations. Custom filters, unresolved ordering, method security, request-dependent
authorization and other unsupported evidence can make it **unknown**. An undocumented operation and a POST, PUT,
PATCH or DELETE operation observed without authentication are listed as separate observations; neither is inferred
from unknown evidence. An apparent public endpoint is a review prompt, not proof that the endpoint is reachable or
unprotected. Paths are masked before the snapshot is cached.

`GET <api>/rest-api`, `get_rest_api_report` and `bootui rest-api report` return the same cached `exposure` object.
Only `POST <api>/rest-api/scan`, `rest_api_scan` or `bootui rest-api scan` collects a new snapshot; the existing
panel availability and read-only policies apply.

### Response, binding, and exception evidence

- **Body and status are separate facts.** `ResponseEntity<T>`, JAX-RS `Response`, and Quarkus `RestResponse<T>` can
  select status dynamically. Spring `HttpEntity<T>` carries headers/body, **not** status authority. Supported
  single-valued async forms such as `Mono<ResponseEntity<T>>`, `CompletionStage<ResponseEntity<T>>`, and
  `Uni<RestResponse<T>>` retain that distinction, as do inverse body-wrapper forms such as `ResponseEntity<Mono<T>>`.
  A multi-valued outer `Flux<ResponseEntity<T>>` is not equivalent to a single response with a streaming body
  ([Spring's single-response requirement][spring-single-response]).
- **Payload classification is bounded.** Common async/reactive wrappers, including Spring async wrappers, Mutiny,
  Kotlin coroutine wrappers, Spring Data `PagedModel`/`Window`, HATEOAS `EntityModel`/`CollectionModel`/`PagedModel`,
  and upper-bounded wildcards (`ResponseEntity<? extends Dto>`), expose their resolvable payload or element type.
  Nested `void`/`Void`/`Unit` in supported single-valued wrappers is no-body; a collection of nullable elements is not.
  Entity arrays retain their element type. Body-envelope detection includes nested `HttpEntity<Object>` without giving
  it status authority. Streaming shape survives supported envelopes such as `ResponseEntity<Flux<T>>` and
  `RestResponse<Multi<T>>`; `ResponseEntity<List<T>>` remains a collection, not a stream. Binary `byte[]` is not a
  pageable resource collection. Direct Spring `HttpHeaders` is headers-only; `HttpEntity<HttpHeaders>` and
  `ResponseEntity<HttpHeaders>` instead declare a serializable payload.
  Raw JAX-RS `Response` has an unknown body, not an inferred error DTO.
- **Declared statuses and headers are read on both stacks.** Spring `@ResponseStatus` (method, else class) and Quarkus
  REST's `@ResponseStatus(int)` are normalized to the same status names, and Quarkus REST's repeatable
  `@ResponseHeader` names are recorded ([Quarkus REST response properties][quarkus-status]). Like Quarkus itself, both Quarkus annotations are ignored on methods that return
  `Response` or `RestResponse`. An explicit Quarkus status overrides the JAX-RS `void` → 204 default.
- **Imperative response arguments make the final response unknown.** Servlet `ServletResponse`, `OutputStream`,
  `Writer`, reactive `ServerHttpResponse`/`ServerWebExchange`, and Quarkus/JAX-RS `HttpServerResponse`,
  `RoutingContext`, `SseEventSink`, and `AsyncResponse` signatures can write responses directly. A `void`
  return does not prove an empty wire response. The scanner does not inspect builder chains, filters, advice, or
  emitted bytes to recover their status, headers, or body.
- **Paths are declarations, not full route enumeration.** Root/leaf composition preserves meaningful interior and
  trailing slashes. On Spring MVC and WebFlux, bounded handler discovery includes unstereotyped superclasses,
  interfaces, and default methods. The concrete override supplies return/body facts; compiler bridges and
  unrelated overloads do not create extra handlers. Composed type/method `@RequestMapping` declarations and
  explicit `@AliasFor` chains retain path alternatives, media types, and dispatch conditions. A concrete mapping
  overrides its inherited declaration rather than adding the old route. Binding and response-status annotations
  are discovered independently of the mapping declaration. When a concrete controller implements an imported
  controller interface, handlers belong to the concrete controller, not also to that interface blueprint;
  standalone interface-only imports remain supported. Spring type/method HTTP-method constraints combine by union. Required Spring
  path bindings (including `-parameters` bytecode parameter names when the annotation omits an explicit name) are
  checked against each complete mapping alternative; optional/`Optional` and aggregate map
  bindings do not establish a missing-required-variable failure. Unannotated Quarkus REST path parameters matching
  `{token}` in `@Path` and injectable context/security types (`UriInfo`, `SecurityIdentity`, `HttpHeaders`,
  `RoutingContext`, `HttpServerRequest`) are recognized as bound parameters rather than request bodies. Unresolved
  placeholders and unrooted JAX-RS subresource paths remain unknown. JAX-RS header/query parameter bindings are not
  dispatch conditions.
- **Validation annotations do not prove validation execution.** Reactive request payloads are unwrapped for shape
  checks. Supported Spring validation/meta-`@Validated` declarations are recognized conservatively; JAX-RS uses its
  own entity-validation semantics. Optional Spring primitive `boolean` is not a numeric-null failure. Kotlin
  optional numeric bindings with unobservable source defaults remain unknown rather than guaranteed failures.
- **Exception declarations are not runtime resolution.** Spring `@ExceptionHandler`'s `value` and `exception`
  aliases and Throwable-parameter inference are recognized. Explicit Quarkus mapper exception types take precedence
  over parameter fallback. Bounded hierarchy discovery includes registered inherited JAX-RS mappers and Spring's
  reactive `ResponseEntityExceptionHandler`. Exception-handler media types come from that declaration, not an
  unrelated controller `@RequestMapping`. Unknown error bodies do not count as contradictory known shapes.

Kotlin support reads bytecode by class name without adding a Kotlin runtime dependency. A supported `suspend`
signature hides its compiler-supplied `Continuation` parameter and recovers the payload from its generic argument.
Compiler-generated bridges and DTO accessors are excluded where recognized. This does not constitute complete Kotlin
source reconstruction; arbitrary generic substitution and source-default recovery remain outside this model.

### Complete, partial, and skipped analysis

The public report contains findings only: internal `PASS`, `SKIPPED`, and `ERROR` outcomes are not finding rows.
An **observed import, model, required-evidence extraction, or rule-evaluation failure produces `scan.status = PARTIAL`**,
with a bounded, sanitized explanation and any reliable findings retained. An import failure must not appear as a
clean empty `SCANNED` report. A successfully analyzed application with no eligible controllers can still have no
findings. Missing, empty, or malformed base-package names are rejected before importing and produce `PARTIAL` on an
attempted scan; they never broaden the import to the classpath root. A successful import that finds no supported
controllers remains `SCANNED` only when model extraction also completed. It records `usable: false`,
`coverageComplete: true`, and no limitations, including when the imported class set is empty.
This confirmed empty scope stays unscored and **Not applicable**, not incomplete or a fabricated 100, on MVC,
WebFlux, and Quarkus. Failed or incomplete extraction remains incomplete even when no controllers were retained.
Before an attempted scan, the initial report remains `NOT_SCANNED` and can explain a
base-package discovery failure.

Incomplete extraction suppresses absence-based ERR-001 and ERR-009 conclusions while preserving reliable positive
findings. An unresolved mapper type that the bounded model intentionally cannot resolve also makes ERR-009 `SKIPPED`,
but that uncertainty alone is not an extraction failure and does not automatically make the scan `PARTIAL`.

Intentional inapplicability is different: retired IDs are not evaluated, and unsupported framework facts and genuinely
unknown dynamic responses return `SKIPPED` where necessary; neither automatically makes the scan partial. `SCANNED`
means analysis completed within this bounded model, not that every runtime endpoint or behavior was enumerated.

### Violation locations

Each finding about one handler method, exception handler or mapper, throwing endpoint, or controller carries that
element's [violation location](features/advisors.md#violation-locations), recorded from the same ArchUnit element the
bounded model was built from: the method with its first recorded line, or the controller class. It works the same for
Spring MVC, Spring WebFlux, JAX-RS, and Kotlin controllers. Findings that name several handlers (RAPI-MAP-002 duplicate
routes, RAPI-ERR-010 conflicting error-body categories) and application-wide findings (versioning, pagination
vocabulary, missing error handling) carry no location. A RAPI-VER-007 finding caused by a class-level `consumes` carries the controller's location. The source path is resolved during the explicit scan through
the Architecture advisor's [module and source-set lookup](ARCHITECTURE-CHECKS.md#violation-locations); finding text,
counts, and status never depend on it.

## What BootUI does not do

> **Unreleased change:** the exposure-inventory exceptions in this list were added; the latest release
> does not observe authentication or read OpenAPI metadata in this panel.

- It does not modify, compile, instrument, or execute application code during a scan.
- The declaration-based rules do not check authentication, authorization, or CORS. The separate exposure inventory
  observes supported authentication metadata as described above; deeper analysis remains a Security panel concern.
- It excludes MicroProfile `@RegisterRestClient` interfaces, which represent outbound clients rather than inbound resources.
- The declaration-based rules do not inspect actual response content, validation execution, database result limits,
  caching policy, retry deduplication, generated OpenAPI documents, or headers supplied elsewhere. The exposure
  inventory separately reads already-materialized OpenAPI metadata.
- The declaration-based rules do not enumerate functional endpoints, runtime route registration, arbitrary generic
  hierarchies, or dynamic JAX-RS subresource locator graphs. Spring mapping/annotation ancestry is bounded to ten
  levels and cycle-safe.
  Unsupported inherited parameter annotation merges or generic signature substitutions, conflicting mapping aliases,
  unresolved cross-package package-private dispatch, and exceeded discovery bounds produce incomplete extraction,
  not a confirmed empty handler set. A method-local discovery failure retains independently resolved sibling handlers.
- It does not infer omitted parameter names from unavailable source metadata or interpret unresolved `${...}` and
  `#{...}` path expressions as literal naming violations.
- It does not replace contract tests or scope/selector/precedence-aware exception resolution. The separate declared
  error-contract catalogue is not a claim that the REST rule model resolves every runtime exception.

## Severity scale

Findings use `HIGH`, `MEDIUM`, `LOW`, and `INFO`; `CRITICAL` is supported but unused here. Severity includes evidence
confidence: a mutation-like method name is weaker evidence than a conflicting required path binding.

| Scope | HIGH | MEDIUM | LOW | INFO | Total |
| --- | --- | --- | --- | --- | --- |
| Active rules (`RestApiRuleRegistry.activeRules()`) | 13 | 9 | 16 | 15 | 53 |
| Retired IDs (`RestApiRuleRegistry.RETIRED_RULE_IDS`) | 1 | 0 | 5 | 9 | 15 |

> **Unreleased change:** The latest release can emit 50 rules (12 HIGH, 8 MEDIUM, 15 LOW, 15 INFO) and also evaluates the 15
> retired definitions, which always return `SKIPPED`; RAPI-MAP-014, RAPI-VALID-008, and RAPI-PAGE-005 were added after
> it.

The `RAPI-DOC-*` documentation rules (`RAPI-DOC-001`, `RAPI-DOC-002`, `RAPI-DOC-003`) and 12 other non-contract
heuristics are retired in `RETIRED_RULE_IDS` and are not evaluated during scans: Swagger/springdoc on Spring and
MicroProfile OpenAPI on Quarkus generate OpenAPI documents from controller signatures without requiring explicit
`@Operation` or `@Tag` annotations.

The shared advisor score weights concrete findings, not just violated rule IDs; dismissing a rule removes its
findings from that calculation. `SCANNED` and `PARTIAL` reports can score usable observed evidence, while complete-empty
scope remains unscored. Coverage gaps remain in scan notes; the penalty formula is unchanged.

## Routing & HTTP method mapping

### RAPI-MAP-001 - Use HTTP-method-specific mappings

- **Severity**: MEDIUM
- **Detects**: A Spring mapping with no HTTP-method constraint after combining type and method declarations.
  JAX-RS verb declarations are not subject to this Spring-specific recommendation.
- **Recommendation**: State the accepted verbs with a composed mapping or `@RequestMapping(method = ...)`.
  An unconstrained mapping does not itself prove a state-changing GET.
- **Learn more**: [Spring mapping conditions][spring-mapping].

### RAPI-MAP-002 - No duplicate route mappings

- **Severity**: HIGH
- **Detects**: Exact duplicate observable dispatch conditions, including path (with unconstrained `{var}` names
  normalized), HTTP method, normalized media types, and applicable Spring params/headers/version conditions. Meaningful
  slash differences are preserved. JAX-RS query/header bindings do not disambiguate routes; incomplete subresource paths
  are not compared as complete routes.
- **Spring scope**: Spring MVC and WebFlux reject *identical* mappings at startup ("Ambiguous mapping"), so a running
  application can only contain them when one controller is inactive, such as a profile- or condition-specific
  alternative; those pairs are not reported. Mappings that differ but share one path alternative or HTTP method (for
  example `{"/a", "/b"}` and `{"/a", "/c"}`, `GET /users/{id}` and `GET /users/{userId}`, or `GET,POST /x` and `GET /x`)
  register successfully and then fail each matching request with "Ambiguous handler methods" (500); those are reported.
  Quarkus REST rejects JAX-RS duplicates at startup by default (`quarkus.rest.fail-on-duplicate=true`), so a JAX-RS
  finding means that check is disabled or one resource is a build-time alternative.
- **Recommendation**: Give each exact dispatch combination one handler. This is not a complete overlap or ambiguity detector.
- **Learn more**: [Spring mapping conditions][spring-mapping]; [Spring handler registration][spring-handler-mapping];
  [Jakarta REST matching][jaxrs-matching]; [Quarkus duplicate-endpoint check][quarkus-duplicates].

### RAPI-MAP-003 - Review mutation-like names on GET handlers

- **Severity**: LOW
- **Detects**: A REST GET handler (`serializesBody == true`) with a create/update/delete/save-style name. Noun-colliding
  `post`, `put`, and `patch` prefixes (`postComments`, `patchNotes`, `postProcess`) are excluded. A name is not evidence
  that a write executes.
- **Recommendation**: Review requested effects against GET's safety requirement; use a mutating HTTP method if the
  operation really changes resource state. Incidental logging does not make a safe method unsafe.
- **Learn more**: [RFC 9110 §9.2.1][http-safe].

### RAPI-MAP-004 - Prefer a class-level base path

**Retired.** Reserved in `RETIRED_RULE_IDS`. Repeating a full path on each handler method for greppability is a
code-layout preference with zero effect on the HTTP contract. The dismissal ID remains reserved.
- **Learn more**: [Spring mapping declarations][spring-mapping].

### RAPI-MAP-005 - Review trailing and doubled slashes

- **Severity**: INFO
- **Detects**: Raw mapping declarations contain trailing or doubled slashes.
- **Recommendation**: Choose a deliberate path convention. Slash variants can identify distinct paths; the style
  check does not normalize route identity or transfer Spring's matching behavior to JAX-RS.
- **Learn more**: [Spring path matching][spring-mapping].

### RAPI-MAP-006 - Required Spring path bindings match each path

- **Severity**: HIGH
- **Detects**: A required Spring `@PathVariable` (using its explicit annotation name or compiled `-parameters` name) is
  absent from a complete individual mapping alternative. Optional/`Optional`, aggregate map bindings, and unresolved
  paths do not establish this failure.
- **Recommendation**: Correct the token or binding, or deliberately make the binding optional for alternatives
  without that token. JAX-RS binding/default semantics do not imply Spring's missing-required-variable error.
- **Learn more**: [Spring `PathVariable.required`][spring-pathvar]; [Jakarta REST `PathParam`][jaxrs-pathparam].

### RAPI-MAP-007 - Review request entities on GET/HEAD/DELETE

- **Severity**: MEDIUM
- **Detects**: A declared request entity on GET, HEAD, or DELETE.
- **Recommendation**: Prefer query/path parameters or an appropriate body-oriented operation for interoperable APIs.
  RFC 9110 gives this content no generally defined semantics; it is not a categorical prohibition. A private client/server
  agreement may be intentional but does not establish support by intermediaries.
- **Learn more**: [GET][http-get], [HEAD][http-head], and [DELETE][http-delete] in RFC 9110.

### RAPI-MAP-008 - Mutating item methods target an identified resource

**Retired.** Reserved in `RETIRED_RULE_IDS`. A literal URI such as `/configuration` already identifies a resource;
absence of `{id}` cannot establish accidental collection-wide mutation.
- **Learn more**: [RFC 5789's literal-URI PATCH example][patch-example].

### RAPI-MAP-009 - No duplicate Spring path-variable tokens

- **Severity**: HIGH
- **Detects**: Repeated capture names in a Spring path template, which its parser rejects.
- **Recommendation**: Use distinct Spring token names, such as `{userId}` and `{orderId}`. JAX-RS is skipped:
  repeated scoped names bind the latest occurrence rather than following Spring's parser rule.
- **Learn more**: [Spring path parser][spring-parser]; [Jakarta REST `PathParam`][jaxrs-pathparam].

### RAPI-MAP-010 - Review catch-all REST mappings

- **Severity**: INFO
- **Detects**: Spring `/**` or `{*path}`, or JAX-RS regex catch-alls such as `{path:.*}` and `{path:.+}`.
  A constrained token such as `{id:[0-9]+}` is not a catch-all.
- **Recommendation**: Review whether a broad routing surface is intentional. A catch-all does not prove shadowing
  of more-specific routes or that typos return 200.
- **Learn more**: [Spring pattern specificity][spring-mapping]; [Jakarta REST matching][jaxrs-matching].

### RAPI-MAP-011 - Review deeply nested resource paths

- **Severity**: INFO
- **Detects**: More than three visible collection/`{id}` pairs in a known path.
- **Recommendation**: Consider a flatter resource structure if it improves usability. Three levels is this
  heuristic's style threshold, not an HTTP limit; an unknown root cannot establish full nesting depth.
- **Learn more**: [RFC 9110 resource identification][http-resources] (no three-level requirement).

### RAPI-MAP-012 - Unannotated Spring scalar parameters do not bind path variables

- **Severity**: HIGH
- **Detects**: A Spring handler whose effective path declares `{token}` while the method declares a same-named
  unannotated simple/scalar parameter (primitives, primitive wrappers, `String`, `UUID`, `Enum`, temporal, or numeric
  types, read via `-parameters` bytecode metadata). Unlike Quarkus REST, Spring MVC and WebFlux bind unannotated simple
  parameters via `RequestParamMethodArgumentResolver` (`@RequestParam`) rather than `@PathVariable`, ignoring the URI
  path segment and looking for `?token=...`. Complex `@ModelAttribute` objects, aggregate `@PathVariable Map` bindings,
  and framework context arguments (`ZoneId`, `Locale`, `HttpMethod`, `Principal`) are excluded.
- **Not evaluated**: JAX-RS / Quarkus REST binds unannotated parameters matching `{token}` as `@RestPath`.
- **Recommendation**: Annotate the parameter with `@PathVariable` (or `@RequestParam` if a query parameter with the same
  name is intentional and the path variable is bound elsewhere).
- **Learn more**: [Spring `PathVariable`][spring-pathvar]; [Spring `RequestParam`][spring-requestparam].

### RAPI-MAP-013 - Do not combine class-level and method-level HTTP method mappings

- **Severity**: HIGH
- **Detects**: A Spring handler whose controller declares a non-empty class-level `@RequestMapping(method = ...)` and
  whose method-level mapping also declares HTTP method(s), where their set union adds extra effective HTTP verbs beyond
  the method-level declaration (accounting for implicit `HEAD` on `GET`). Spring's
  `RequestMethodsRequestCondition.combine()` unions class-level and method-level HTTP methods rather than overriding, so
  a class-level `method = RequestMethod.GET` combined with a method-level `@PostMapping` exposes the mutating handler to
  `GET` as well.
- **Not evaluated**: JAX-RS `@Path` does not declare HTTP methods at the class level.
- **Recommendation**: Remove the `method` attribute from the class-level `@RequestMapping` and declare HTTP verbs on
  handler methods only.
- **Learn more**: [Spring method-condition union][spring-methods].

### RAPI-MAP-014 - QUERY handlers should declare a request body

> **Unreleased:** added after the latest release.

- **Severity**: MEDIUM
- **Detects**: An HTTP `QUERY` handler (Spring Framework 7.1 `RequestMethod.QUERY` or JAX-RS `@HttpMethod("QUERY")`)
  that declares neither a request-body parameter (`@RequestBody` or Jakarta REST entity parameter) nor a raw body-access
  parameter (`HttpEntity`, `RequestEntity`, `InputStream`, `Reader`, or multipart/form input).
- **Why**: RFC 10008 defines the HTTP `QUERY` method specifically for safe, idempotent read operations whose query
  criteria are carried in the request payload; a `QUERY` endpoint with no request payload has no advantage over `GET` and
  forfeits standard `GET` caching and link semantics without reason.
- **Recommendation**: Declare the query payload parameter on the `QUERY` handler, or map the endpoint to `GET` instead.
- **Learn more**: [RFC 10008 HTTP QUERY][http-query].

## Naming & resource design

### RAPI-NAME-001 - Consider noun-oriented resource paths

> **Unreleased change:** the word-splitting, action-shaped-route judgment and both `bootui.rest-api.naming.*`
> properties were added; the latest release uses an English-name heuristic that flags ambiguous `post`,
> `put`, and `patch` only in forms such as `/postMessage`, and has no naming configuration.

- **Severity**: INFO
- **Detects**: Action-like literal segments, using a local English heuristic. Each segment is split into words
  (`mark_uncollectible`, `forceCancel`, `force-cancel`), and its leading word is matched against action verbs such
  as `approve`, `mark`, `force`, `cancel`, and `refund`. Words that are also common nouns (`send`, `pay`, `resume`,
  `post`, `archive`) count only on action-shaped routes: the last segment of a POST, PUT, or PATCH after a path
  variable, as in `POST /invoices/{invoice}/send`, or a final verb-object compound sent by POST, such as
  `POST /payment_records/report_payment`. DELETE removes the addressed resource, so it never makes a segment an
  action. Compounds ending in a plural or a noun head (`request`, `status`, `url`, ...) are names unless the route is
  action-shaped. A noun-like `/blog/post/{id}`, plural `/cancel-reasons`, or `GET /accounts/delete-request` is not
  flagged.
- **Configuration**: `bootui.rest-api.naming.extra-action-words` adds action words for your domain;
  `bootui.rest-api.naming.ignored-words` marks words that are always resource names and wins over the extra list.
  Each entry matches a whole segment or its leading word.
- **Recommendation**: Prefer nouns where useful, while allowing intentional command/action resources. Verb spelling
  does not violate HTTP or by itself establish poor resource design.
- **Learn more**: [RFC 9110 resource identification][http-resources] (no noun-only grammar).

### RAPI-NAME-002 - Consider plural collection names

**Retired.** Reserved in `RETIRED_RULE_IDS`. An English suffix check on the last static path segment cannot distinguish
resource collections from sub-resource filters (`/orders/active`), streams (`/orders/stream`), version segments
(`/orders/v1`), or uncountable domain nouns. The dismissal ID remains reserved.
- **Learn more**: [RFC 9110 resource identification][http-resources] (pluralization is optional style).

### RAPI-NAME-003 - Consider lowercase kebab-case paths

- **Severity**: INFO
- **Detects**: Literal camelCase, snake_case, or uppercase path segments; unresolved expressions are excluded.
- **Recommendation**: Choose a consistent convention. Case-sensitive paths and non-kebab spellings are legitimate,
  not protocol defects.
- **Learn more**: [RFC 3986 §6.2.2.1][uri-case].

### RAPI-NAME-004 - No format-extension suffixes in path segments

**Retired.** Reserved in `RETIRED_RULE_IDS`. Explicit `/export.json` and `/schema.xml` mappings are valid; removal of
implicit suffix matching does not invalidate literal dotted routes.
- **Learn more**: [Spring 7.1.0 literal dotted-path tests][spring-dotted].

## Status codes & responses

### RAPI-RESP-001 - Review the default status of creation-like POST handlers

- **Severity**: LOW
- **Detects**: A creation-like method name on a POST with an apparent default 200, not an explicitly chosen status.
  Dynamic status envelopes and imperative response arguments prevent that conclusion.
- **Recommendation**: Use 201 for completed creation where appropriate; 202 can represent accepted asynchronous work.
  Creation intent is inferred from a name, and Location is conditional guidance rather than universally required.
- **Learn more**: [RFC 9110 POST][http-post] and [201 Created][http-created].

### RAPI-RESP-002 - Review default empty DELETE responses

- **Severity**: LOW
- **Detects**: A Spring DELETE with a no-body return and apparent default status, excluding explicit statuses,
  dynamic status envelopes, and direct response-writing arguments.
- **Recommendation**: Consider an explicit 204 when deletion completed without a representation. Explicit 202 and
  other deliberate statuses are not accidental defaults. JAX-RS void methods already default to 204.
- **Learn more**: [RFC 9110 DELETE][http-delete]; [Jakarta REST return semantics][jaxrs-return].

### RAPI-RESP-003 - Prefer informative response-envelope body types

- **Severity**: LOW
- **Detects**: A supported body envelope has a raw, wildcard, or `Object` body contract, including resolvable
  single-value async envelopes and nested `HttpEntity<Object>`. Body-envelope presence does not imply status authority.
  Plain non-generic JAX-RS `Response` is not a raw Spring generic.
- **Recommendation**: Supply a concrete DTO type where practical, or document a deliberate dynamic schema.
  Generic erasure limits inference but does not prove an undocumented API.
- **Learn more**: [Spring response envelopes][spring-response]; [OpenAPI schemas][openapi-schema].

### RAPI-RESP-004 - Consider structured read representations

**Retired.** Reserved in `RETIRED_RULE_IDS`. Scalar `GET` responses (`/count`, `/exists`, `/ping`) are valid HTTP
representations, and a structured wrapper is optional. The dismissal ID remains reserved.
- **Learn more**: [RFC 9110 representations][http-representations].

### RAPI-RESP-005 - Review default no-body GET and QUERY declarations

> **Unreleased change:** `QUERY` handlers were added; the latest release checks Spring `GET` handlers only.

- **Severity**: LOW
- **Detects**: A Spring `GET` or `QUERY` handler with a resolvable no-body result and apparent default status. Explicit
  statuses, dynamic envelopes, and imperative response arguments are excluded; nested single-value `Void`/`Unit` is
  recognized.
- **Recommendation**: Confirm that a bodyless read is intended, and declare the desired status or representation.
  This does not prove an empty wire response. JAX-RS `void`'s default 204 is not reported as Spring's default 200.
- **Learn more**: [Spring return handling][spring-returns]; [RFC 10008 HTTP QUERY][http-query]; [Jakarta REST return semantics][jaxrs-return].

### RAPI-RESP-006 - 204 declarations must not promise content

- **Severity**: MEDIUM (was HIGH)
- **Detects**: A declared 204 with a content-capable return, where neither a dynamic status envelope nor an
  imperative response path makes the conclusion unknown. Plain `HttpEntity<T>` does not override annotation status;
  supported no-body wrappers and headers-only results are not content-capable.
- **Recommendation**: Align the declared return with 204's no-content requirement, or choose a content-bearing
  status. The finding concerns contradictory declarations, not proof of transmitted forbidden bytes or a non-null result.
  Tomcat and Reactor Netty drop content on 204, so clients never see the serialized body; the cost is lost intent,
  wasted serialization, and a generated schema that is never sent, which is why the severity is MEDIUM.
- **Learn more**: [RFC 9110 §15.3.5][http-no-content].

### RAPI-RESP-007 - Review method-level status and response-envelope overlap

- **Severity**: MEDIUM
- **Detects**: A Spring method-level `@ResponseStatus` combined with a status-bearing `ResponseEntity`, including
  supported single-value async wrapping. `HttpEntity` is not status-bearing; class-level defaults are not flagged.
- **Recommendation**: Review status ownership and the native framework's dispatch behavior. In normal entity handling
  the envelope selects status; a `@ResponseStatus(reason = ...)` error-response path can short-circuit processing.
  The annotation is not universally ignored or redundant, so blanket removal is not the recommendation.
- **Learn more**: [Spring `ResponseStatus`][spring-status]; [MVC entity processing][spring-entity-processor].

### RAPI-RESP-008 - Consider discoverability for declared 201 responses

**Retired.** Reserved in `RETIRED_RULE_IDS`. Spring has no response-header annotation for
`@ResponseStatus(HttpStatus.CREATED)` handlers, and RFC 9110 uses the target URI when `Location` is absent. The
dismissal ID remains reserved.
- **Learn more**: [RFC 9110 §15.3.2][http-created].

### RAPI-RESP-009 - Review dedicated HEAD handler efficiency

- **Severity**: INFO
- **Detects**: A dedicated HEAD handler with a known content-capable declaration. Shared GET/HEAD mappings,
  headers-only results, no-body wrappers, and Unit are excluded.
- **Recommendation**: Avoid unnecessary body construction when metadata alone suffices, or let the framework derive
  HEAD from GET. Framework suppression means the signature does not prove content is sent on the wire.
- **Learn more**: [RFC 9110 HEAD][http-head]; [Spring HEAD suppression][spring-head].

### RAPI-RESP-010 - Do not set @ResponseStatus reason on body-returning REST handlers

- **Severity**: HIGH
- **Detects**: A Spring MVC REST handler or body-rendering `@ExceptionHandler` with a content-capable return whose
  effective `@ResponseStatus` (method-level, else class-level) sets a non-blank `reason`. Spring MVC then calls
  `HttpServletResponse.sendError(status, reason)` and returns before return-value handling: the returned body, even a
  `ResponseEntity` or `ProblemDetail`, is discarded and the container or Boot error response is written instead.
  Exception classes annotated with `@ResponseStatus(reason = ...)` are a separate, supported pattern and are not in scope.
- **Not evaluated**: Spring WebFlux applies the status, ignores the reason, and still writes the body, so the rule is
  `SKIPPED` there. When the adapter cannot tell the active request stack, the rule is `SKIPPED` as missing evidence.
  JAX-RS has no equivalent attribute. On Spring MVC, a handler reported here is not reported again by RAPI-RESP-007.
- **Recommendation**: Remove the `reason`; return a `ResponseEntity`, or a `ProblemDetail` whose `detail` carries the
  message. Spring's own documentation calls `reason` unsuitable for REST APIs.
- **Learn more**: [Spring `ResponseStatus`][spring-status]; [MVC reason handling][spring-reason];
  [WebFlux status handling][spring-reactive-status].

### RAPI-RESP-011 - Map an empty Optional read to an explicit status

- **Severity**: LOW
- **Detects**: A Spring GET handler whose body is `java.util.Optional<T>`, directly or inside a supported single-value
  async wrapper such as `CompletableFuture<Optional<T>>`. An `Optional` inside `ResponseEntity` is the application's own
  status decision and is excluded, as are handlers that write the response imperatively.
- **Why**: Spring has no return-value handling that turns an empty `Optional` into 404: on MVC and WebFlux the client
  receives 200 with an empty or JSON `null` body. Returning a repository `findById(...)` result directly is the usual
  cause. An API can intentionally answer 200 with `null`, so this is LOW rather than a defect claim.
- **Recommendation**: Return `ResponseEntity.of(optional)` or throw a not-found error so absence maps to 404, or
  document the 200-with-null contract. JAX-RS is not evaluated.
- **Learn more**: [Spring `ResponseEntity`][spring-response-entity].

## Input validation & binding

### RAPI-VALID-001 - Validate constrained request payloads at the web boundary

- **Severity**: MEDIUM
- **Detects**: A request payload with positively observed Bean Validation constraints but no recognized boundary
  cascade-validation trigger, including supported MVC, WebFlux, and JAX-RS payload wrappers. Evidence includes
  class, field, getter/record, and standard container-element constraints, plus constraints reachable through existing
  `@Valid` cascades. A bare constraint on the handler parameter validates only the body reference; it does not
  establish constraints on the payload. Transient fields still participate in Bean Validation; static fields do not.
  Unconstrained payloads and empty cascades produce no finding.
- **Coverage**: Unresolved payloads/parents, unavailable type-use or custom-annotation metadata, and exhausted
  inspection bounds remain unknown, not a clean result. Held custom type-use constraint definitions are recognized;
  ordinary JDK marker/root parents and JSpecify `@Nullable`/`@NonNull` do not imply missing validation evidence.
  Other framework or annotation namespaces are not waived. A known finding is retained alongside incomplete evidence.
  Missing nested cascades remain the separate `RAPI-VALID-007` concern; entity binding remains `RAPI-VALID-002`.
- **Recommendation**: Use `@Valid` for Default-group validation, or the framework's supported group selection
  (for example Spring `@Validated(Update.class)`). `@Valid` does not itself select arbitrary non-Default groups.
  Verify any programmatic validation path. Spring's `@Validated` is not required on JAX-RS; static declarations
  establish neither unchecked input nor actual constraint execution.
- **CI impact**: Existing MEDIUM-or-higher finding gates include these constraint-bearing findings; the rule no longer
  emits LOW findings for every complex payload. Generic CI eligibility, grouping, and counting policies are unchanged.
- **Learn more**: [Spring validation annotation recognition][spring-validation]; [Jakarta REST entity validation][jaxrs-validation].

### RAPI-VALID-002 - Avoid binding requests directly to JPA entities

- **Severity**: HIGH
- **Detects**: A resolvable request payload, including supported reactive payloads, is a JPA entity.
- **Recommendation**: Consider a request DTO and explicit mapping to reduce persistence coupling and over-posting risk.
  The signature does not prove every persistent field is writable or that any actual disclosure occurred.
- **Learn more**: [Spring data-binding design guidance][spring-binding].

### RAPI-VALID-003 - Optional Spring numeric parameters need a nullable/defaulted binding

- **Severity**: MEDIUM
- **Detects**: An optional Java numeric primitive Spring `@RequestParam`, `@RequestHeader`, or `@CookieValue` binding
  with no nonblank default. Omission cannot bind null, and a literal empty/blank default can fail numeric conversion
  even when `required` retains its annotation default. Primitive boolean is excluded because Spring supplies false;
  uncertain Kotlin source-default cases are not reported as guaranteed numeric failures.
- **Recommendation**: For the applicable Java numeric case, use a boxed type or an explicit default.
  This does not transfer Spring's resolver behavior to JAX-RS.
- **Learn more**: [Spring named-value resolver][spring-named-values]; [WebFlux named-value resolver][spring-reactive-named-values].

### RAPI-VALID-004 - Review aggregate query-map contracts

- **Severity**: LOW
- **Detects**: An unnamed Spring `@RequestParam Map`/`MultiValueMap` aggregate binding. An explicitly named map uses
  conversion for that parameter and is not classified as binding every query parameter.
- **Recommendation**: Consider typed parameters or an explicit allowlist/schema. Maps can be documented and validated;
  this signature alone does not establish those policies.
- **Learn more**: [Spring request parameters][spring-requestparam].

### RAPI-VALID-005 - Consider retry deduplication for creation-like POSTs

**Retired.** Reserved in `RETIRED_RULE_IDS`. A creation-like method name without an `Idempotency-Key` binding cannot
establish unsafe retries: filters, gateways, natural keys, and application logic deduplicate where the scanner cannot
see. The dismissal ID remains reserved.
- **Learn more**: [Idempotency-Key draft history][idempotency-draft].

### RAPI-VALID-006 - Bind at most one @RequestBody per handler

- **Severity**: HIGH
- **Detects**: A Spring handler with two or more `@RequestBody` parameters. The request body is one stream: on Spring
  MVC the second binding finds it already consumed and every request fails with 400 "Required request body is
  missing" (or the second parameter receives `null` when optional). WebFlux request bodies can be consumed only once.
  Handlers whose only consumes media type is `application/x-www-form-urlencoded` are excluded, because Spring MVC
  rebuilds form bodies from the parsed request parameters.
- **Not evaluated**: JAX-RS allows one entity parameter, and Quarkus REST rejects several at deployment.
- **Recommendation**: Bind one request DTO that composes the parts, for example a record holding both objects, or use
  `@RequestPart` for multipart requests.
- **Learn more**: [Spring `@RequestBody`][spring-requestbody].

### RAPI-VALID-007 - Cascade @Valid into constrained nested DTO fields

- **Severity**: HIGH
- **Detects**: A request body parameter carries `@Valid` or `@Validated`, and its payload DTO has a non-static field
  whose type (or `Collection`, `Map`, `Optional`, or array element type) in the application's base packages has
  positively observed Bean Validation constraints reachable through its own `@Valid` cascades, while the parent field,
  accessor, and container type argument omit `@Valid` (up to bounded depth 3). Bare cascade markers, constraint-free
  cycles and constraints behind another missing cascade do not establish this finding. Unavailable constraint
  metadata leaves extraction incomplete rather than proving absence. Jakarta Bean Validation silently skips
  constraints on nested objects unless `@Valid` cascades into them.
- **Limit**: this does not diagnose a whole chain of missing cascades. If reaching a constraint would require adding
  `@Valid` at several currently unannotated levels, that path is outside this check's positively observed targets.
- **Recommendation**: Annotate the parent DTO field or container type argument (for example `List<@Valid LineItemDto>`)
  with `@Valid` so nested constraints execute during request validation.
- **Learn more**: [Spring validation][spring-validation]; [Jakarta REST entity validation][jaxrs-validation].

### RAPI-VALID-008 - Kotlin request DTO constructor-parameter constraints must target fields or getters

> **Unreleased:** added after the latest release.

- **Severity**: HIGH
- **Detects**: A `@Valid` or `@Validated` request-body payload (or `@Valid`-cascaded nested DTO up to bounded depth 3)
  in the application's base packages is a Kotlin class (`@kotlin.Metadata`) whose primary-constructor parameter carries a
  Jakarta Bean Validation constraint (`jakarta.validation.constraints.*`, a custom `@Constraint`, or `@Valid`) on the
  constructor parameter (`@param:`) without a matching constraint on the corresponding backing field or getter. Class-level
  `@Validated` on Spring controllers is not required.
- **Why**: Jackson instantiates Kotlin request DTOs directly through the constructor without invoking Bean Validation's
  `ExecutableValidator`, and Spring MVC, Spring WebFlux, and Quarkus REST validate the deserialized object's properties
  (fields and getters). Unless `@field:`/`@get:` is specified or Kotlin's `-Xannotation-default-target=param-property`
  option is enabled, constraints whose `@Target` includes `PARAMETER` land only on the constructor parameter and are
  silently skipped at runtime.
- **Recommendation**: Annotate Kotlin request DTO constructor properties with `@field:` (or `@get:`), or enable
  `-Xannotation-default-target=param-property` in the Kotlin compiler configuration.
- **Learn more**: [Spring validation][spring-validation]; [Jakarta REST entity validation][jaxrs-validation].

## DTO & payload contracts

### RAPI-DTO-001 - Avoid persistence entities in responses

- **Severity**: HIGH
- **Detects**: A known response payload or collection/array element is a JPA entity, including supported wrapped returns.
- **Recommendation**: Consider DTOs to isolate persistence structure and serialization side effects. Lazy loads and
  internal-field exposure are risks, not observed queries or disclosures; serializer policy is not inspected.
- **Learn more**: [Spring response-body handling][spring-responsebody].

### RAPI-DTO-002 - Prefer informative response body types

- **Severity**: LOW
- **Detects**: A known body uses Map, Object, or JsonNode, including Jackson 2's `com.fasterxml.jackson` and Jackson 3's
  `tools.jackson` type names.
- **Recommendation**: Prefer a typed DTO when it improves inference, or explicitly document the dynamic schema.
  OpenAPI can describe arbitrary objects; these declarations do not prove missing documentation.
- **Learn more**: [OpenAPI Schema Object][openapi-schema].

### RAPI-DTO-004 - Consider immutable response DTOs

**Retired.** Reserved in `RETIRED_RULE_IDS`. Public setters on a response type do not change the serialized HTTP
contract; DTO mutability is general code style rather than REST API design. The dismissal ID remains reserved.
- **Learn more**: [Java record classes][java-record].

### RAPI-DTO-005 - Consider java.time in response DTOs

- **Severity**: LOW
- **Detects**: Response DTO fields use `java.util.Date` or `Calendar`. This rule does not inspect request-only DTO fields.
- **Recommendation**: Consider `Instant`, `LocalDate`, or another appropriate `java.time` type for explicit temporal
  semantics. This is not proof of serializer failure, nor does Boot rewrite application field types.
- **Learn more**: [Java date/time API][java-time].

## Pagination & collections

### RAPI-PAGE-001 - Review collection reads without visible pagination

- **Severity**: LOW
- **Detects**: A collection-shaped GET without recognized paging inputs such as Pageable, page/size, limit/offset,
  or cursor/after/before. Binary bodies and streaming return types with explicit SSE, NDJSON, or JSON-sequence media
  are excluded, including streams inside supported response envelopes. An envelope-wrapped List remains a collection
  and is not exempt merely because its outer type is ResponseEntity.
- **Recommendation**: Confirm bounds or a streaming contract. A collection declaration cannot prove an unbounded
  database load; limits may be fixed or implemented elsewhere. A reactive wrapper alone does not establish streaming.
- **Learn more**: [Spring Data web/paging support][spring-paging].

### RAPI-PAGE-002 - Preserve paging metadata for Pageable handlers

- **Severity**: LOW
- **Detects**: A Spring handler accepts Pageable but returns a plain collection/array rather than a known paging
  representation. Unknown JAX-RS paging-envelope conventions are `SKIPPED`.
- **Recommendation**: Return a stable pagination envelope, such as a suitable PagedModel, or document header links.
  Do not expose PageImpl serialization as a universal fix: Spring Data warns its representation is unstable, and
  Slice does not promise total counts.
- **Learn more**: [Spring Data stable page representations][spring-paging].

### RAPI-PAGE-003 - Review pagination vocabulary differences

- **Severity**: INFO
- **Detects**: Recognized page/size, offset/limit, or cursor/after/before families differ across handlers.
  Classification selects a family by priority rather than modeling every simultaneous pagination mode.
- **Recommendation**: Prefer consistency where workloads are comparable; different pagination strategies can be
  deliberate. HTTP does not mandate one vocabulary.
- **Learn more**: [Pagination design guidance][pagination-style] (optional style).

### RAPI-PAGE-004 - Avoid direct Spring Data Page serialization without VIA_DTO

- **Severity**: LOW
- **Detects**: A Spring body-serializing handler returns `org.springframework.data.domain.Page` (or `PageImpl`) directly
  (or inside `ResponseEntity`/`HttpEntity` or an async wrapper) when no imported class declares
  `@EnableSpringDataWebSupport(pageSerializationMode = VIA_DTO)` and
  `spring.data.web.pageable.serialization-mode=via_dto` is not configured. Direct `PageImpl` JSON serialization exposes
  internal Spring Data structure and logs a runtime warning in Spring Data 3.3+/4.x.
- **Not evaluated**: JAX-RS has no Spring Data `Page` return representation.
- **Recommendation**: Wrap the result in `org.springframework.data.web.PagedModel<T>` or configure
  `@EnableSpringDataWebSupport(pageSerializationMode = PageSerializationMode.VIA_DTO)` /
  `spring.data.web.pageable.serialization-mode=via_dto`.
- **Learn more**: [Spring Data stable page representations][spring-paging].

### RAPI-PAGE-005 - Raw page-size parameters should declare an upper bound

> **Unreleased:** added after the latest release.

- **Severity**: LOW
- **Detects**: A collection- or page-returning `GET` or `QUERY` handler that binds an explicit scalar numeric `size`,
  `pageSize` (including `page_size` / `page-size`), or `limit` query parameter (`@RequestParam`, `@QueryParam`, or
  `@RestQuery`) without `@Max`, `@DecimalMax`, or `@Range` (directly, through a composed constraint annotation, or on
  `Optional<@Max(...) Integer>`). Spring Data `Pageable` parameters are excluded because Spring Boot caps them globally
  through `spring.data.web.pageable.max-page-size`.
- **Recommendation**: Add `@Max` (for example `@Max(100)`), `@DecimalMax`, or `@Range` to raw page-size parameters, or
  bind `Pageable` so `spring.data.web.pageable.max-page-size` enforces an upper bound.
- **Learn more**: [Pagination design guidance][pagination-style].

## Versioning & content negotiation

### RAPI-VER-001 - Review uneven version signals

> **Unreleased change:** applications with no version signal on any handler pass; the latest release
> also reports an API with no recognized version signal at all.

- **Severity**: INFO
- **Detects**: Uneven version signals across body-producing API handlers — at least one handler carries a recognized
  version signal (`/vN` path segment, positive version-header/query declaration, genuinely versioned media type, or
  Spring version condition) while at least one sibling API handler in the same application carries none. Applications
  that intentionally omit version signals across all handlers are **not** flagged. An unversioned vendor media type or a
  negated condition is not evidence of versioning.
- **Recommendation**: Apply the chosen versioning strategy consistently across API handlers, or remove stray partial
  version markers if the API is intentionally unversioned. The Spring integration also considers supported versioning
  configuration for the **actual active MVC or WebFlux application context**; inactive-stack properties, arbitrary
  `use.*` keys, and configuration presence alone are not proof of a working resolver. JAX-RS bindings are version hints,
  not dispatch constraints. Operational, authentication, and generated-documentation endpoints (`/actuator`, `/login`,
  any `api-docs` or `swagger-ui` segment, and similar) are excluded; a leading `/v3` is an ordinary version segment, not
  documentation.
- **Learn more**: [Boot MVC version properties][boot-mvc]; [Boot WebFlux version properties][boot-webflux].

Boot 4.2.0 declares separate `spring.mvc.apiversion` and `spring.webflux.apiversion` namespaces. The integration selects
the latter for an active `ReactiveWebApplicationContext`, not merely because WebFlux classes or properties exist.
Within the selected namespace, `supported` is a list of strings, `default`, `use.header`, and `use.query-parameter` are
strings, `use.path-segment` is an integer, and `use.media-type-parameter` maps media types to parameter names.
For example, `spring.webflux.apiversion.use.media-type-parameter[application/json]=v` declares a media-type-parameter
resolver input. `use.path` and `use.media-type` are not the Boot 4.2.0 property names. These configuration facts are
bounded versioning hints, not a runtime request proving that version selection works.

### RAPI-VER-002 - Consider explicit consumes declarations

**Retired.** Reserved in `RETIRED_RULE_IDS`. Framework message converters and entity readers already constrain readable
media types on idiomatic JSON endpoints, and hoisting `consumes` to the class level causes 415 errors on bodyless
`GET`/`HEAD`/`DELETE` handlers (`RAPI-VER-007`). The dismissal ID remains reserved.
- **Learn more**: [Spring media mapping][spring-mapping]; [Jakarta REST media declarations][jaxrs-media].

### RAPI-VER-003 - Review wildcard media ranges

- **Severity**: INFO
- **Detects**: Broad consumes/produces ranges such as `*/*` or `application/*`.
- **Recommendation**: Prefer concrete types when broad matching is unintended. Wildcards, including structured-suffix
  ranges where supported, are legitimate negotiation behavior, not disabled negotiation.
- **Learn more**: [RFC 9110 Accept][http-accept]; [Jakarta REST media declarations][jaxrs-media].

### RAPI-VER-004 - State the PATCH document format for untyped payloads

> **Unreleased change:** narrowed to untyped or raw bodies; the latest release reports any `PATCH` handler
> with a missing or broad `consumes` declaration.

- **Severity**: INFO
- **Detects**: A `PATCH` handler accepting an untyped or raw request body (`String`, `CharSequence`, `byte[]`, `Map`,
  `Object`, or Jackson 2/3 `JsonNode`/`ObjectNode`/`ArrayNode`) without a positive concrete `consumes` media type.
  Bodyless `PATCH` handlers and strongly typed application DTOs (where standard `application/json` binding is
  unambiguous) are skipped.
- **Recommendation**: Declare a concrete `consumes` media type (`application/merge-patch+json`,
  `application/json-patch+json`, `application/json`, `text/plain`, `application/octet-stream`, etc.) or bind a strongly
  typed request DTO.
- **Learn more**: [RFC 5789 §2][patch] and [its non-JSON example][patch-example].

### RAPI-VER-005 - Review inconsistent produces declarations

**Retired.** Reserved in `RETIRED_RULE_IDS`. Declaring `produces` on a single specialized sibling handler (such as
`text/event-stream`, `text/csv`, or `application/pdf`) does not make default JSON handlers in the same controller
inconsistent. The dismissal ID remains reserved.
- **Learn more**: [Spring media mapping][spring-mapping]; [Jakarta REST media declarations][jaxrs-media].

### RAPI-VER-006 - Review mixed versioning strategies

- **Severity**: INFO
- **Detects**: Different recognized path, header, query-parameter, or versioned-media signals across handlers, using
  the same positive-signal classification as VER-001. Header and query parameters are separate transport strategies;
  vendor prefixes alone do not count.
- **Recommendation**: Prefer a coherent policy where appropriate. Spring's `version` condition is not a separate
  transport strategy from its configured resolver. Binding hints do not prove runtime version selection.
- **Learn more**: [Spring API versioning][spring-versioning].

### RAPI-VER-007 - Bodyless handlers must not require a Content-Type

- **Severity**: HIGH
- **Detects**: A Spring handler mapped to GET, HEAD, or DELETE that binds no request body (no `@RequestBody`,
  `HttpEntity`, `RequestEntity`, `InputStream`, `Reader`, or `@RequestPart` parameter) but whose effective consumes
  condition (method-level, which replaces class-level) has no expression matching `application/octet-stream`.
  Spring's `ConsumesRequestCondition` waives its check for requests without a body only when a
  `@RequestBody(required = false)` parameter says so; otherwise a missing `Content-Type` is matched as
  `application/octet-stream`, and ordinary GET requests receive 415 on both Spring MVC and WebFlux. The usual cause is a
  class-level `@RequestMapping(consumes = ...)` meant for the write methods; that case is reported once per controller,
  listing the affected handlers.
- **Not reported**: `*/*`, `application/*`, `application/octet-stream`, or negated expressions that admit it;
  unresolved `${...}` expressions; and content-type dispatch, where another handler for the same path and method has a
  different (or no) consumes condition and therefore serves requests without `Content-Type`.
- **Not evaluated**: JAX-RS selects resource methods with a different algorithm.
- **Recommendation**: Declare consumes on the methods that read a body (POST/PUT/PATCH) instead of at class level, or
  remove it from GET/HEAD/DELETE handlers.
- **Learn more**: [Spring consumable media types][spring-consumes]; [MVC consumes matching][spring-consumes-condition].

### RAPI-VER-008 - Multipart and form handlers must allow multipart or form media types

- **Severity**: HIGH
- **Detects**: A Spring or JAX-RS/Quarkus handler that binds multipart or form parameters (`@RequestPart`,
  `MultipartFile`, `FilePart`, `@RestForm`, `@FormParam`, `@MultipartForm`, or `FileUpload`) while its non-empty
  effective `consumes` condition contains no `multipart/*`, `application/x-www-form-urlencoded`, or `*/*` media range
  (typically because the controller declares a class-level `consumes = "application/json"`). Multipart or form requests
  are rejected with 415 Unsupported Media Type, while JSON requests fail multipart parameter resolution.
- **Recommendation**: Override `consumes` on the handler with `multipart/form-data` (or
  `application/x-www-form-urlencoded`), or remove the restrictive class-level `consumes` declaration.
- **Learn more**: [Spring consumable media types][spring-consumes]; [Jakarta REST media declarations][jaxrs-media].

## Error handling & documentation

### RAPI-ERR-001 - Review application-wide exception handling declarations

- **Severity**: INFO
- **Detects**: Controllers exist but no recognized application-wide advice/mapper declaration is found. Discovery
  includes Spring MVC/WebFlux ResponseEntityExceptionHandler advice, registered inherited JAX-RS ExceptionMapper
  types, and Quarkus ServerExceptionMapper declarations.
- **Not evaluated**: Incomplete extraction cannot support an absence finding. With a true aggregate handling flag,
  mixed Spring/JAX-RS declarations are also `SKIPPED`: the flag cannot prove application-wide handling separately for
  each stack. Pure JAX-RS with a true flag but no mapper declarations is likewise unknown. Recognized inherited Spring
  reactive advice can pass without enumerated exception methods; a false aggregate flag in an otherwise complete
  mixed-framework model can still support the absence-review prompt.
- **Recommendation**: Review the intended error policy. Application-wide advice is optional; framework defaults and
  local handlers may already be sufficient. Absence from this model does not prove absence of error handling.
- **Learn more**: [Spring reactive exception advice][spring-reactive-advice]; [Jakarta REST exception mapping][jaxrs-exceptions].

### RAPI-ERR-002 - Prefer informative throws declarations

**Retired.** Reserved in `RETIRED_RULE_IDS`. A Java `throws` clause influences neither Spring nor Jakarta REST exception
resolution nor the HTTP error contract, so `throws Exception` is general Java style rather than an API finding. Declared
exception types are still modeled for RAPI-ERR-009.
- **Learn more**: [Java throws clauses][java-throws].

### RAPI-ERR-003 - Consider RFC 9457 Problem Details error representations

> **Unreleased change:** JAX-RS/Quarkus mappers, `HttpProblem`, `application/problem+json`, and the raw scalar-body
> exclusion were added; the latest release compares Spring error bodies with
> `ProblemDetail`/`ErrorResponse` only and skips JAX-RS.

- **Severity**: INFO
- **Detects**: Structured error-handler bodies on Spring (`@ExceptionHandler`) and JAX-RS / Quarkus
  (`@ServerExceptionMapper` or `ExceptionMapper`) that neither return a known problem representation (`ProblemDetail`,
  `ErrorResponse`, or `HttpProblem`) nor declare `application/problem+json` (or `application/problem+xml`). View names,
  no-body returns, raw scalar strings/bytes (covered by `RAPI-ERR-008`), and dynamic/raw `Response` or `RestResponse`
  mappers whose payload shape cannot be proven are skipped.
- **Recommendation**: Consider RFC 9457 Problem Details (`ProblemDetail`, `ErrorResponse`, `HttpProblem`, or
  `application/problem+json`) if standardized error metadata fits the API policy; custom error DTO contracts remain
  valid.
- **Learn more**: [RFC 9457][problem-details].

### RAPI-ERR-004 - Make error-handler status ownership explicit

- **Severity**: MEDIUM
- **Detects**: An applicable Spring body-rendering exception handler has no observable explicit error-status path.
  Supported async status envelopes, error-response types, native response arguments, and no-body results are
  distinguished; unknown error-body shapes are excluded, and plain HttpEntity does not supply status.
- **Recommendation**: Declare the intended status through an appropriate annotation, response envelope, or error type.
  Unknown Quarkus mapper semantics are skipped rather than assigned Spring's default 200.
- **Learn more**: [Spring exception handling][spring-exceptions]; [Jakarta REST exception mapping][jaxrs-exceptions].

### RAPI-ERR-005 - Review broad handlers with fixed non-5xx statuses

- **Severity**: LOW
- **Detects**: A broad Exception/Throwable handler has a known fixed non-5xx status without a dynamic status or
  imperative response path overriding that inference.
- **Recommendation**: Review whether unrelated failures should share that status. A sole ResponseEntity/Response
  mapper can choose many statuses; a sole 500 fallback does not prove all errors collapse into one response.
- **Learn more**: [Spring reactive exception advice][spring-reactive-advice]; [RFC 9110 server errors][http-server-errors].

### RAPI-ERR-006 - Review mixed Spring error-declaration approaches

- **Severity**: INFO
- **Detects**: The application uses Spring ProblemDetail support and a `@ResponseStatus` exception class actually
  appears in a handler's declared throws, has known ancestry, and has no declared Spring handler covering that class,
  an ancestor, or broad Exception. Unused or possibly covered annotations do not establish this finding;
  uncertain cases and JAX-RS are skipped.
- **Recommendation**: Consider ErrorResponseException if it simplifies a deliberate Spring error policy. Advice may
  already translate annotated exceptions to problem documents; coexistence does not prove inconsistent payloads,
  and RFC 9457 mandates no Spring type.
- **Learn more**: [Spring error responses][spring-errors]; [RFC 9457][problem-details].

### RAPI-ERR-007 - Consider Retry-After for declared 429/503 statuses

- **Severity**: INFO
- **Detects**: An observable declared 429 or 503 offers a retry-policy review opportunity, excluding dynamic status
  paths that prevent treating the annotation as the effective status.
- **Recommendation**: Consider Retry-After where a useful retry time is known. It is optional, and headers may be
  added imperatively or elsewhere; this scanner cannot prove Retry-After is absent.
- **Learn more**: [RFC 9110 §10.2.3][http-retry]; [RFC 6585 §4][http-429].

### RAPI-ERR-008 - Consider structured error bodies

- **Severity**: LOW
- **Detects**: A known body-rendering exception handler returns a raw String, not a view name or unknown body.
- **Recommendation**: Consider a typed error DTO or Problem Details if clients need stable fields. Intentional
  text errors are valid; this is not an RFC 9457 conformance failure.
- **Learn more**: [RFC 9457][problem-details]; [Spring exception handling][spring-exceptions].

### RAPI-ERR-009 - Review declared exceptions without a mapping in the model

- **Severity**: MEDIUM
- **Detects**: An endpoint's declared application exception has no matching handler/mapper or applicable
  status-annotated exception declaration in the imported model; recognized supertypes and natively mapped framework
  exception hierarchies (`ErrorResponseException`, `ResponseStatusException`, and `jakarta.ws.rs.WebApplicationException`)
  count. Alias, inferred, explicit mapper, and bounded inherited exception types participate. The rule stays silent if no
  exception handlers are declared, leaving the broad review to ERR-001.
- **Not evaluated**: Incomplete extraction or any imported handler/mapper with unresolved handled-exception types
  prevents an absence-based finding. The latter is an intentional `SKIPPED` limitation, not automatically `PARTIAL`;
  an observed required-evidence extraction failure is what makes the scan partial.
- **Recommendation**: Confirm the intended error mapping. The global declaration comparison is not scope-, selector-,
  or precedence-aware and cannot prove runtime fall-through, successful resolution, or absence of failures.
- **Learn more**: [Spring exception handling][spring-exceptions]; [Jakarta REST exception mapping][jaxrs-exceptions].

### RAPI-ERR-010 - Review differing known error contracts

- **Severity**: LOW
- **Detects**: Informative body-rendering exception declarations differ in known body categories under compatible or
  unspecified media types. Dynamic Map, Object, JAX-RS Response, raw envelopes, JsonNode, and other unknown shapes
  do not count as an incompatible second contract. Spring error media evidence comes from `@ExceptionHandler` itself.
- **Recommendation**: Confirm clients can handle the intended formats. Negotiated representations can legitimately
  differ: distinct negotiation media alone no longer produce a finding. Category comparison does not inspect fields,
  emitted content, or complete runtime schemas. Different custom DTO names alone are not different categories.
- **Learn more**: [RFC 9457, including XML][problem-details]; [Spring exception media negotiation][spring-exceptions].

### RAPI-ERR-011 - Exception handlers do not expose stack traces

**Retired.** Reserved in `RETIRED_RULE_IDS`. Calling `printStackTrace` or `getStackTrace` may support server logging and
does not prove a trace reaches the HTTP response. The dismissal ID remains reserved.
- **Learn more**: [RFC 9457 security considerations][problem-security].

### RAPI-DOC-001 - Consider explicit operation documentation

**Retired.** Reserved in `RETIRED_RULE_IDS`. `springdoc-openapi` and `quarkus-smallrye-openapi` generate OpenAPI
operations directly from controller signatures without requiring `@Operation` on every handler. The dismissal ID remains
reserved.
- **Learn more**: [MicroProfile OpenAPI generation][mp-generation]; [OpenAPI Operation Object][openapi-operation].

### RAPI-DOC-002 - Consider explicit operation grouping

**Retired.** Reserved in `RETIRED_RULE_IDS`. OpenAPI generators group operations by controller or resource automatically
without requiring explicit `@Tag` annotations. The dismissal ID remains reserved.
- **Learn more**: [OpenAPI Operation Object][openapi-operation]; [MicroProfile OpenAPI processing][mp-processing].

### RAPI-DOC-003 - Deprecated endpoints signal deprecation to HTTP clients

**Retired.** Reserved in `RETIRED_RULE_IDS`. Missing `@Operation(deprecated = true)` cannot prove missing client
signals: SmallRye recognizes Java/Kotlin deprecation, and static documents or filters can also supply it. The dismissal
ID remains reserved.
- **Learn more**: [SmallRye 4.2.4 deprecation handling][smallrye-deprecation]; [RFC 9745][http-deprecation]; [RFC 8594][http-sunset].

## Complete audit disposition ledger

This is the disposition of the **56-rule accuracy audit in [#962](https://github.com/jdubois/boot-ui/issues/962)**,
not a validation-run report. It replaces the earlier statement that all 53 then-active rules and severities were
retained unchanged. No IDs were added or repurposed. "Retire" below meant keeping the definition and returning
`SKIPPED`, as the latest release does; current source instead reserves retired IDs in `RETIRED_RULE_IDS` without evaluating
them.

### Sources and version applicability

The current baseline is Spring Boot **4.2.0 → Spring Framework 7.1.0**
([Boot release properties][boot-versions]) and Kotlin **2.4.20**, absent application overrides. Quarkus sources are
audited at **3.33.3.1 → SmallRye OpenAPI 4.2.4** ([Quarkus BOM][quarkus-bom]), the start of the supported 3.33+ range
rather than BootUI's newer Quarkus build baseline. Numeric status normalization maps `422` to RFC 9110 /
Spring Framework 7 `UNPROCESSABLE_CONTENT`, and HTTP `QUERY` (RFC 10008 / Spring Framework 7.1 `RequestMethod.QUERY`)
is modeled alongside standard HTTP verbs. Spring 7.1.0 mapping/response sources and SmallRye 4.2.4
sources are pinned below. Some resolver/annotation references are the generic **Spring 7.0.0** documentation/source
baseline; they explain the semantic boundary, not a claim that 7.0.0 is the shipped dependency. Applicability must be
pinned by tests against the shipped dependency. This ledger does not claim those tests were run.

> **Unreleased change:** `422` normalization to `UNPROCESSABLE_CONTENT` and the `QUERY`-specific checks were added
>; the latest release normalizes `422` to `UNPROCESSABLE_ENTITY`.

Jakarta REST references cover the relevant 3.1/4.0 return, binding, matching, and mapper semantics, not an assertion that
every framework implements every optional feature identically. OpenAPI 3.1.1 and MicroProfile OpenAPI 4.0 references
distinguish schemas/generated documents from optional annotation enrichment. HTTP RFCs are normative only for the
requirements they actually state; resource naming, pagination vocabulary, versioning, and universal Problem Details
adoption are not HTTP mandates.

| ID | Disposition and severity | Primary evidence; applicability and inference boundary |
| --- | --- | --- |
| RAPI-MAP-001 | Correct model; MEDIUM retained | [Spring mapping][spring-mapping], [method-condition union][spring-methods]. MVC/WebFlux declarations; no inferred mutation. |
| RAPI-MAP-002 | Correct identity/applicability; HIGH retained | [Spring mapping][spring-mapping], [Jakarta matching][jaxrs-matching]. Preserve slashes; binding is not JAX-RS dispatch; unknown roots excluded; exact duplicates only. |
| RAPI-MAP-003 | Calibrate HIGH → LOW | [RFC 9110 safety][http-safe]. All stacks; mutation-like name is not data flow. |
| RAPI-MAP-004 | Tighten alternatives; LOW retained | [Spring mappings][spring-mapping]. Spring layout preference; interface exemption; every alternative must support shared prefix. |
| RAPI-MAP-005 | Calibrate LOW → INFO | [Spring mappings][spring-mapping]. Optional slash style, not portable normalization or route identity. |
| RAPI-MAP-006 | Restrict required-binding assertion; HIGH retained | [Spring required binding][spring-pathvar], [JAX-RS scoped binding][jaxrs-pathparam]. Required explicit Spring alternatives only; optional/map/unknown excluded. |
| RAPI-MAP-007 | Correct normative wording; MEDIUM retained | [RFC 9110 GET][http-get], [HEAD][http-head], [DELETE][http-delete]. All stacks; interoperability warning, not blanket prohibition. |
| RAPI-MAP-008 | Retire; LOW metadata retained | [RFC 5789 literal URI][patch-example]. No `{id}` does not imply wrong resource cardinality. |
| RAPI-MAP-009 | Restrict parser assertion to Spring; HIGH retained | [Spring parser][spring-parser], [Jakarta PathParam][jaxrs-pathparam]. Repeated JAX-RS scoped names are not Spring parser failures. |
| RAPI-MAP-010 | Calibrate MEDIUM → INFO | [Spring specificity][spring-mapping], [Jakarta matching][jaxrs-matching]. Catch-all is observable; shadowing and response status are not. |
| RAPI-MAP-011 | Qualify threshold; INFO retained | [RFC 9110 resources][http-resources]. Three levels is optional style; full depth needs known root. |
| RAPI-NAME-001 | Calibrate LOW → INFO | [RFC 9110 resources][http-resources]. English noun heuristic, not protocol grammar. |
| RAPI-NAME-002 | Correct payload facts; INFO retained | [RFC 9110 resources][http-resources]. Pluralization optional; no inferred runtime cardinality; binary is not a collection. |
| RAPI-NAME-003 | Calibrate LOW → INFO | [RFC 3986 case][uri-case]. Kebab-case optional; legitimate case-sensitive paths remain valid. |
| RAPI-NAME-004 | Retire; LOW metadata retained | [Spring 7.0.9 literal-path tests][spring-dotted]. Explicit dotted mappings do not depend on implicit suffix matching. |
| RAPI-RESP-001 | Narrow; MEDIUM → LOW | [RFC 9110 POST][http-post], [201][http-created]. Name-based creation hint; explicit 202/status and dynamic response paths excluded. |
| RAPI-RESP-002 | Narrow; LOW retained | [RFC 9110 DELETE][http-delete], [Jakarta returns][jaxrs-return]. Spring default-empty review only; explicit status and JAX-RS void 204 respected. |
| RAPI-RESP-003 | Correct envelope facts; LOW retained | [Spring envelopes][spring-response], [entity processor][spring-entity-processor], [OpenAPI schema][openapi-schema]. Nested body envelopes, including HttpEntity, retain payload facts without status authority; generics are not the complete schema. |
| RAPI-RESP-004 | Qualify representation claim; INFO retained | [RFC 9110 representations][http-representations]. Scalars valid; structured shape is optional. |
| RAPI-RESP-005 | Narrow no-body inference; LOW retained | [Spring returns][spring-returns], [Jakarta returns][jaxrs-return]. Nested no-body understood; imperative response paths unknown. |
| RAPI-RESP-006 | Correct status/no-body facts; HIGH retained | [RFC 9110 204][http-no-content], [Spring entity processor][spring-entity-processor]. No-content normative; content-capable declaration is not emitted bytes; HttpEntity has no status. |
| RAPI-RESP-007 | Review status overlap; MEDIUM retained | [Spring ResponseStatus][spring-status], [entity processor][spring-entity-processor]. Async ResponseEntity counts, HttpEntity does not; reason-aware native dispatch prevents blanket precedence/removal advice. |
| RAPI-RESP-008 | Reword; MEDIUM → INFO | [RFC 9110 201][http-created]. Target URI can identify resource; no runtime header-absence proof. |
| RAPI-RESP-009 | Narrow; LOW → INFO | [RFC 9110 HEAD][http-head], [Spring HEAD suppression][spring-head]. Dedicated-handler efficiency only; shared GET/HEAD, headers, Void/Unit excluded. |
| RAPI-VALID-001 | Constraint-bearing payload evidence; MEDIUM | [Spring validation][spring-validation], [Jakarta entity validation][jaxrs-validation]. No finding for unconstrained payloads; incomplete metadata remains unknown. |
| RAPI-VALID-002 | Correct reactive request shape; HIGH retained | [Spring binding guidance][spring-binding]. Entity coupling/over-posting risk, not proven writability of every field. |
| RAPI-VALID-003 | Correct boolean/default/Kotlin handling; MEDIUM retained | [MVC resolver][spring-named-values], [WebFlux resolver][spring-reactive-named-values]. Java numeric null or blank-default conversion failure; false boolean default; uncertain Kotlin defaults skipped. |
| RAPI-VALID-004 | Restrict to aggregate bindings; LOW retained | [Spring RequestParam][spring-requestparam]. Unnamed maps only; schemas and allowlists may exist elsewhere. |
| RAPI-VALID-005 | Qualify retry guidance; INFO retained | [Idempotency-Key draft][idempotency-draft]. Optional convention; absent argument does not prove missing deduplication. |
| RAPI-DTO-001 | Correct payload/array extraction; HIGH retained | [Spring response handling][spring-responsebody]. Persistence exposure risk, no serializer/data-flow proof. |
| RAPI-DTO-002 | Correct inference claim; MEDIUM → LOW | [OpenAPI schema][openapi-schema]. Dynamic objects can have explicit schemas; Jackson 2/3 names supported. |
| RAPI-DTO-004 | Retain INFO | [Java records][java-record]. Public setters are a bounded signal, not a full immutability proof. |
| RAPI-DTO-005 | Correct scope/copy; LOW retained | [Java time API][java-time]. Response DTO fields only; no inferred serialization failure or Boot type replacement. |
| RAPI-PAGE-001 | Narrow collection review; LOW retained | [Spring Data paging][spring-paging], [response envelopes][spring-response]. No visible paging is not an unbounded query; explicit-media streams stay exempt inside envelopes, Lists do not; binary excluded. |
| RAPI-PAGE-002 | Correct remedy; LOW retained | [Spring Data page representation][spring-paging]. Spring-only; stable envelope/header alternatives; Slice has no totals guarantee. |
| RAPI-PAGE-003 | Qualify policy; INFO retained | [Pagination guidance][pagination-style]. Optional consistency; priority-based family detection, not complete mode analysis. |
| RAPI-VER-001 | Correct signals/active stack; INFO retained | [Boot MVC][boot-mvc], [Boot WebFlux][boot-webflux]. Actual context and supported configuration; no vendor-prefix, negated-condition, or arbitrary-property proof. |
| RAPI-VER-002 | Correct readability claim; LOW retained | [Spring mapping][spring-mapping], [Jakarta media][jaxrs-media]. No consumes does not bypass readers/providers. |
| RAPI-VER-003 | Calibrate LOW → INFO | [RFC 9110 Accept][http-accept]. Wildcards valid; broad negotiation is optional review, not disabled negotiation. |
| RAPI-VER-004 | Accept concrete non-JSON formats; INFO retained | [RFC 5789][patch], [non-JSON example][patch-example]. Missing/broad-format prompt only; parameters do not invalidate a concrete type. |
| RAPI-VER-005 | Correct no-body facts; LOW retained | [Spring mapping][spring-mapping], [Jakarta media][jaxrs-media]. Optional produces consistency; unknown/no-body paths do not prove omission. |
| RAPI-VER-006 | Share corrected version signals; INFO retained | [Spring versioning][spring-versioning]. Positive header and query hints are separate transports; native Spring version condition is not another transport. |
| RAPI-ERR-001 | Correct discovery; MEDIUM → INFO | [Reactive advice][spring-reactive-advice], [Jakarta mappers][jaxrs-exceptions]. Skip incomplete extraction and true aggregate flags with mixed stacks or no JAX-RS mapper evidence; inherited reactive Spring advice can pass; central advice optional. |
| RAPI-ERR-002 | Qualify throws guidance; LOW retained | [Java throws][java-throws]. Maintainability only; absent throws does not mean absent failures. |
| RAPI-ERR-003 | Narrow informative comparisons; INFO retained | [RFC 9457][problem-details]. Optional Spring convenience-type adoption; custom schemas may comply; unknown/view/void excluded. |
| RAPI-ERR-004 | Correct status observability; MEDIUM retained | [Spring exceptions][spring-exceptions], [Jakarta mappers][jaxrs-exceptions]. Dynamic status/error types distinguished, unknown bodies excluded; no invented Quarkus 200 default. |
| RAPI-ERR-005 | Require known fixed non-5xx status; LOW retained | [Reactive advice][spring-reactive-advice], [RFC 9110 5xx][http-server-errors]. Broad dynamic mappers and sole 500 fallbacks do not prove collapse. |
| RAPI-ERR-006 | Narrow/qualify migration; INFO retained | [Spring error responses][spring-errors], [RFC 9457][problem-details]. Spring-only known-ancestry exceptions actually declared in throws, without declared class/ancestor/broad coverage; annotation coexistence alone insufficient. |
| RAPI-ERR-007 | Correct header evidence wording; INFO retained | [RFC 9110 Retry-After][http-retry], [RFC 6585 429][http-429]. Optional review of declared status; runtime header absence unknown. |
| RAPI-ERR-008 | Qualify text-error guidance; LOW retained | [RFC 9457][problem-details], [Spring exceptions][spring-exceptions]. Body-rendering String only; text is not a protocol violation. |
| RAPI-ERR-009 | Correct exception extraction; MEDIUM retained | [Spring ExceptionHandler][spring-exception-annotation], [Jakarta mappers][jaxrs-exceptions]. Skip incomplete extraction or unresolved imported mapper types; intentional unknown alone is not PARTIAL; declaration union is not scoped resolution. |
| RAPI-ERR-010 | Exclude unknown shapes; LOW retained | [RFC 9457][problem-details], [Spring exceptions][spring-exceptions]. Known category differences only under compatible/unspecified media; dynamic Map/Object/Response/raw envelopes/JsonNode excluded; distinct negotiation media alone insufficient. |
| RAPI-ERR-011 | Retire; HIGH metadata retained | [RFC 9457 security][problem-security]. Stack-trace accessor calls do not prove response leakage. |
| RAPI-DOC-001 | Reframe as explicit enrichment; INFO retained | [MicroProfile generation][mp-generation], [OpenAPI operation][openapi-operation]. No annotation does not prove absent generated/static documentation. |
| RAPI-DOC-002 | Recognize tag forms; INFO retained | [OpenAPI operation][openapi-operation], [MicroProfile processing][mp-processing]. Repeatable tags/operation lists count; automatic grouping may exist. |
| RAPI-DOC-003 | Retire; INFO metadata retained | [SmallRye 4.2.4 deprecation][smallrye-deprecation], [RFC 9745][http-deprecation]. Java/Kotlin annotations or external documents can provide deprecation; header absence unobserved. |

## Contract-defect audit (2026)

A second audit re-read every rule against Spring Framework 7.0.9 and Quarkus REST 3.33 sources, pinned the disputed
framework behavior with MockMvc and WebTestClient tests in `RestApiContractSemanticsTests`, and put every addition,
removal, and severity change through three independent reviews. It shifted the catalogue from style prompts toward
declarations that break requests deterministically. No ID was reused or repurposed.

| ID | Change | Rationale and evidence |
| --- | --- | --- |
| RAPI-VALID-006 | **Added**, HIGH | Several `@RequestBody` parameters read one stream; MVC fails every request with 400 ([`@RequestBody`][spring-requestbody]). |
| RAPI-VER-007 | **Added**, HIGH | Consumes on a bodyless GET/HEAD/DELETE rejects requests without `Content-Type` with 415 on MVC and WebFlux ([consumes matching][spring-consumes-condition]). |
| RAPI-RESP-010 | **Added**, HIGH | A `@ResponseStatus` reason discards the returned body on Spring MVC; WebFlux is skipped ([MVC reason handling][spring-reason]). |
| RAPI-RESP-011 | **Added**, LOW | An empty `Optional` read answers 200 with an empty body, not 404 ([`ResponseEntity.of`][spring-response-entity]). |
| RAPI-MAP-012 | **Added**, HIGH | Unannotated Spring simple parameters matching `{token}` in the route path are bound as `@RequestParam` rather than `@PathVariable` ([`@PathVariable`][spring-pathvar]). |
| RAPI-MAP-013 | **Added**, HIGH | Class-level `@RequestMapping(method = ...)` unions with method-level verb mappings, exposing unintended HTTP methods ([method-condition union][spring-methods]). |
| RAPI-VALID-007 | **Added**, HIGH | Missing `@Valid` on constrained nested DTO fields inside `@Valid`/`@Validated` request payloads silently skips nested Bean Validation ([Spring validation][spring-validation]). |
| RAPI-VER-008 | **Added**, HIGH | Multipart/form parameters combined with an incompatible `consumes` media type (such as `application/json`) fail every request with 415 ([Spring consumable media types][spring-consumes]). |
| RAPI-PAGE-004 | **Added**, LOW | Returning `org.springframework.data.domain.Page` directly without `VIA_DTO` or `PagedModel` exposes `PageImpl`'s unstable JSON structure ([Spring Data paging][spring-paging]). |
| RAPI-MAP-014 | **Unreleased.** **Added**, MEDIUM | RFC 10008 HTTP `QUERY` handlers without a request body have no advantage over `GET` ([RFC 10008][http-query]). |
| RAPI-VALID-008 | **Unreleased.** **Added**, HIGH | Kotlin `@Valid`/`@Validated` request DTO primary-constructor parameter constraints (`@param:`) without `@field:`/`@get:` or `param-property` are skipped by Bean Validation ([Spring validation][spring-validation]). |
| RAPI-PAGE-005 | **Unreleased.** **Added**, LOW | Raw scalar numeric `size`/`pageSize`/`limit` query parameters on collection `GET`/`QUERY` handlers lack `@Max`/`@DecimalMax`/`@Range` upper bounds ([Pagination guidance][pagination-style]). |
| RAPI-MAP-002 | Narrowed; HIGH retained | Identical Spring mappings fail startup, so they only appear for inactive alternatives and are no longer reported; partial overlaps fail at request time and still are ([handler registration][spring-handler-mapping]). |
| RAPI-RESP-005 | **Unreleased change.** Expanded; LOW retained | Includes RFC 10008 `QUERY` alongside `GET` for default no-body read declarations ([RFC 10008][http-query]). |
| RAPI-RESP-006 | HIGH → MEDIUM | Servers drop 204 content, so clients see a consistent 204; the defect is a contradictory declaration ([RFC 9110 §15.3.5][http-no-content]). |
| RAPI-VER-001 | **Unreleased change.** Narrowed; INFO retained | Fires only when version signals are uneven across body-producing API handlers; intentionally unversioned APIs pass ([Spring versioning][spring-versioning]). |
| RAPI-VER-004 | **Unreleased change.** Narrowed; INFO retained | Fires only when `PATCH` accepts an untyped/raw body (`String`, `byte[]`, `Map`, `Object`, `JsonNode`) without concrete `consumes`; bodyless and typed DTO `PATCH` handlers pass ([RFC 5789][patch]). |
| RAPI-ERR-003 | **Unreleased change.** Expanded; INFO retained | Extended to JAX-RS/Quarkus structured-body exception mappers lacking `HttpProblem`/`ProblemDetail` or `application/problem+json`, skipping raw `Response` mappers ([RFC 9457][problem-details]). |
| 15 retired IDs | **Unreleased change.** Moved to `RETIRED_RULE_IDS` | Removed from `RestApiRuleRegistry.activeRules()` (`53` active rules evaluated; `15` retired IDs reserved for dismissal stability). |
| RAPI-VER-002 | Retired | Framework converters/readers already constrain readable media types; class-level `consumes` triggers RAPI-VER-007. |
| RAPI-MAP-004 | Retired | Repeating full paths on methods is a code-layout preference with zero HTTP contract effect. |
| RAPI-NAME-002 | Retired | English suffix check false-positives on sub-resource filters, streams, version segments, and uncountable nouns. |
| RAPI-RESP-004 | Retired | Scalar `GET` responses (`/count`, `/exists`, `/ping`) are valid RFC 9110 representations. |
| RAPI-RESP-008 | Retired | Spring has no `@ResponseHeader("Location")` on `@ResponseStatus(CREATED)` handlers, and RFC 9110 falls back to the target URI. |
| RAPI-VER-005 | Retired | A specialized `produces` on one sibling handler (`text/event-stream`, `text/csv`, `application/pdf`) does not make JSON siblings inconsistent. |
| RAPI-DOC-001, RAPI-DOC-002 | Retired | `springdoc-openapi` and `quarkus-smallrye-openapi` generate operations and grouping without explicit `@Operation`/`@Tag` annotations. |
| RAPI-VALID-005 | Retired | Name heuristic; deduplication outside handler signatures is invisible ([draft history][idempotency-draft]). |
| RAPI-DTO-004 | Retired | Response DTO setters do not affect the HTTP contract; code style. |
| RAPI-ERR-002 | Retired | `throws` clauses do not affect exception resolution or the HTTP contract; Java style. |
| RAPI-RESP-001, RAPI-RESP-008, RAPI-ERR-007 | Fixed (Quarkus) | Quarkus REST `@ResponseStatus(int)` and `@ResponseHeader` are now read, removing a false RAPI-RESP-001 finding on `@ResponseStatus(201)` ([Quarkus REST][quarkus-status]). |
| RAPI-VER-001, RAPI-VER-006 | Fixed | A leading `/v3` segment no longer marks an API handler as documentation; only `api-docs`/`swagger-ui` paths do. |
| All emitting rules | Metadata | Rule names now match these headings, and learn-more links point at the specific primary source instead of a generic page. |

Considered and not added: server-side `@HttpExchange` controller mappings require their own annotation-contract
model and are not covered by the supported inherited `@RequestMapping` discovery; an `Optional` rule for JAX-RS awaits verified
Quarkus REST semantics; and counting `HttpEntity` parameters toward RAPI-VALID-006 was left out to keep that rule's
evidence to explicit `@RequestBody` declarations.

## Deliberately deferred checks

- Full native route enumeration, dynamic locator traversal, arbitrary generic substitution, and complete Spring
  composed/inherited handler resolution need more than this bounded bytecode model.
- Scope/selector/priority-aware matching of every declared exception to runtime resolution is separate from the
  declaration union used by ERR-009.
- Response-header/content capture and interprocedural data flow are not added to infer status, Location, Retry-After,
  stack-trace leakage, or actual validation execution.
- Generated/static OpenAPI documents are not parsed; annotation advisories do not certify their completeness.
- Universal caching headers, Vary, Idempotency-Key, Problem Details, URL versions, plural nouns, or one pagination
  dialect are not mandated from these declarations. [RFC 9111][http-cache] permits caching policies beyond explicit
  expiration/validator declarations.
- New IDs for additional no-content statuses or additional declaration conflicts are deferred until their evidence
  can be distinguished from dynamic/null responses and framework suppression.

[boot-versions]: https://github.com/spring-projects/spring-boot/blob/v4.2.0/gradle.properties
[quarkus-bom]: https://github.com/quarkusio/quarkus/blob/3.33.3.1/bom/application/pom.xml#L48-L52
[http-query]: https://www.rfc-editor.org/rfc/rfc10008.html
[http-resources]: https://www.rfc-editor.org/rfc/rfc9110.html#section-3.1
[http-representations]: https://www.rfc-editor.org/rfc/rfc9110.html#section-3.2
[http-safe]: https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.1
[http-get]: https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.1
[http-head]: https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.2
[http-post]: https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.3
[http-delete]: https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.5
[http-created]: https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.2
[http-no-content]: https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.5
[http-server-errors]: https://www.rfc-editor.org/rfc/rfc9110.html#section-15.6
[http-accept]: https://www.rfc-editor.org/rfc/rfc9110.html#section-12.5.1
[http-retry]: https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.3
[http-429]: https://www.rfc-editor.org/rfc/rfc6585.html#section-4
[http-cache]: https://www.rfc-editor.org/rfc/rfc9111.html#section-3
[http-deprecation]: https://www.rfc-editor.org/rfc/rfc9745.html
[http-sunset]: https://www.rfc-editor.org/rfc/rfc8594.html
[uri-case]: https://www.rfc-editor.org/rfc/rfc3986.html#section-6.2.2.1
[patch]: https://www.rfc-editor.org/rfc/rfc5789.html#section-2
[patch-example]: https://www.rfc-editor.org/rfc/rfc5789.html#section-2.1
[problem-details]: https://www.rfc-editor.org/rfc/rfc9457.html
[problem-security]: https://www.rfc-editor.org/rfc/rfc9457.html#section-5
[idempotency-draft]: https://datatracker.ietf.org/doc/draft-ietf-httpapi-idempotency-key-header/
[spring-mapping]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-requestmapping.adoc
[spring-methods]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/condition/RequestMethodsRequestCondition.java
[spring-parser]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-web/src/main/java/org/springframework/web/util/pattern/InternalPathPatternParser.java
[spring-dotted]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-web/src/test/java/org/springframework/web/util/pattern/PathPatternTests.java#L562-L572
[spring-pathvar]: https://docs.spring.io/spring-framework/docs/7.0.0/javadoc-api/org/springframework/web/bind/annotation/PathVariable.html
[spring-response]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webflux/controller/ann-methods/responseentity.adoc#L36-L48
[spring-entity-processor]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/method/annotation/HttpEntityMethodProcessor.java
[spring-reason]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/method/annotation/ServletInvocableHandlerMethod.java#L114-L167
[spring-reactive-status]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webflux/src/main/java/org/springframework/web/reactive/result/method/InvocableHandlerMethod.java#L221-L240
[spring-response-entity]: https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-methods/responseentity.html
[spring-requestbody]: https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-methods/requestbody.html
[spring-consumes]: https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-requestmapping.html#mvc-ann-requestmapping-consumes
[spring-consumes-condition]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/condition/ConsumesRequestCondition.java#L155-L223
[spring-handler-mapping]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webmvc/src/main/java/org/springframework/web/servlet/handler/AbstractHandlerMethodMapping.java
[quarkus-duplicates]: https://github.com/quarkusio/quarkus/blob/3.33.0/extensions/resteasy-reactive/rest-common/runtime/src/main/java/io/quarkus/resteasy/reactive/common/runtime/ResteasyReactiveConfig.java#L73-L77
[quarkus-status]: https://quarkus.io/guides/rest#setting-other-response-properties
[spring-status]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-web/src/main/java/org/springframework/web/bind/annotation/ResponseStatus.java#L28-L50
[spring-returns]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-methods/return-types.adoc#L59-L66
[spring-head]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-web/src/main/java/org/springframework/http/server/reactive/HttpHeadResponseDecorator.java#L41-L60
[spring-validation]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-context/src/main/java/org/springframework/validation/annotation/ValidationAnnotationUtils.java#L38-L69
[spring-binding]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc/mvc-data-binding.adoc
[spring-named-values]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-web/src/main/java/org/springframework/web/method/annotation/AbstractNamedValueMethodArgumentResolver.java
[spring-reactive-named-values]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-webflux/src/main/java/org/springframework/web/reactive/result/method/annotation/AbstractNamedValueArgumentResolver.java
[spring-requestparam]: https://docs.spring.io/spring-framework/docs/7.0.0/javadoc-api/org/springframework/web/bind/annotation/RequestParam.html
[spring-responsebody]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-methods/responsebody.adoc
[spring-paging]: https://docs.spring.io/spring-data/commons/reference/repositories/core-extensions.html
[spring-versioning]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc-versioning.adoc
[boot-mvc]: https://github.com/spring-projects/spring-boot/blob/v4.2.0/module/spring-boot-webmvc/src/main/java/org/springframework/boot/webmvc/autoconfigure/WebMvcProperties.java
[boot-webflux]: https://github.com/spring-projects/spring-boot/blob/v4.2.0/module/spring-boot-webflux/src/main/java/org/springframework/boot/webflux/autoconfigure/WebFluxProperties.java
[spring-reactive-advice]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webflux/src/main/java/org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler.java#L94-L143
[spring-single-response]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-webflux/src/main/java/org/springframework/web/reactive/result/method/annotation/ResponseEntityResultHandler.java#L134-L144
[spring-exceptions]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-exceptionhandler.adoc
[spring-exception-annotation]: https://github.com/spring-projects/spring-framework/blob/v7.0.0/spring-web/src/main/java/org/springframework/web/bind/annotation/ExceptionHandler.java#L117-L136
[spring-errors]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/framework-docs/modules/ROOT/pages/web/webmvc/mvc-ann-rest-exceptions.adoc
[jaxrs-return]: https://github.com/jakartaee/rest/blob/4.0.0-RELEASE/jaxrs-spec/src/main/asciidoc/chapters/resources/_resource_method.adoc#L63-L99
[jaxrs-matching]: https://jakarta.ee/specifications/restful-ws/4.0/jakarta-restful-ws-spec-4.0.html
[jaxrs-pathparam]: https://jakarta.ee/specifications/restful-ws/3.1/apidocs/jakarta.ws.rs/jakarta/ws/rs/pathparam
[jaxrs-media]: https://github.com/jakartaee/rest/blob/4.0.0-RELEASE/jaxrs-spec/src/main/asciidoc/chapters/resources/_declaring_method_capabilities.adoc#L14-L21
[jaxrs-validation]: https://github.com/jakartaee/rest/blob/4.0.0-RELEASE/jaxrs-spec/src/main/asciidoc/chapters/validation/_entity_validation.adoc#L14-L66
[jaxrs-exceptions]: https://jakarta.ee/specifications/restful-ws/4.0/jakarta-restful-ws-spec-4.0.html
[mp-generation]: https://github.com/eclipse/microprofile-open-api/blob/4.0/spec/src/main/asciidoc/microprofile-openapi-spec.asciidoc#L176-L206
[mp-processing]: https://github.com/eclipse/microprofile-open-api/blob/4.0/spec/src/main/asciidoc/microprofile-openapi-spec.asciidoc#L730-L757
[openapi-operation]: https://github.com/OAI/OpenAPI-Specification/blob/3.1.1/versions/3.1.1.md#operation-object
[openapi-schema]: https://github.com/OAI/OpenAPI-Specification/blob/3.1.1/versions/3.1.1.md#schema-object
[smallrye-deprecation]: https://github.com/smallrye/smallrye-open-api/blob/4.2.4/core/src/main/java/io/smallrye/openapi/runtime/util/TypeUtil.java#L791-L803
[java-record]: https://docs.oracle.com/en/java/javase/17/language/records.html
[java-time]: https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/time/package-summary.html
[java-throws]: https://docs.oracle.com/javase/specs/jls/se17/html/jls-8.html#jls-8.4.6
[pagination-style]: https://opensource.zalando.com/restful-api-guidelines/#pagination
