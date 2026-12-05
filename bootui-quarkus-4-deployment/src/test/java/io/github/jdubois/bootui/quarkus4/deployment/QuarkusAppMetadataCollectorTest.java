package io.github.jdubois.bootui.quarkus4.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jdubois.bootui.quarkus4.quarkusapp.QuarkusAppMetadataStore;
import io.github.jdubois.bootui.spi.QuarkusAppMetadata;
import io.github.jdubois.bootui.spi.QuarkusAppMetadata.SharedField;
import io.quarkus.arc.processor.AnnotationsTransformer;
import io.quarkus.arc.processor.BeanDeploymentValidator;
import io.quarkus.arc.processor.BeanProcessor;
import io.quarkus.arc.processor.BuildExtension;
import io.quarkus.deployment.Capabilities;
import io.quarkus.deployment.Capability;
import io.quarkus.resteasy.reactive.server.deployment.ResteasyReactiveResourceMethodEntriesBuildItem;
import io.quarkus.resteasy.reactive.server.deployment.SetupEndpointsResultBuildItem;
import io.smallrye.mutiny.Uni;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Dependent;
import jakarta.enterprise.context.RequestScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.enterprise.inject.Stereotype;
import jakarta.inject.Inject;
import jakarta.inject.Qualifier;
import jakarta.inject.Singleton;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.QueryParam;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.jandex.AnnotationTarget;
import org.jboss.jandex.ClassInfo;
import org.jboss.jandex.CompositeIndex;
import org.jboss.jandex.DotName;
import org.jboss.jandex.Index;
import org.jboss.jandex.IndexView;
import org.jboss.jandex.Indexer;
import org.jboss.jandex.MethodInfo;
import org.jboss.resteasy.reactive.common.model.ResourceClass;
import org.jboss.resteasy.reactive.server.model.ServerResourceMethod;
import org.jboss.resteasy.reactive.server.processor.ServerEndpointIndexer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QuarkusAppMetadataCollectorTest {

    @Test
    void resolvedScopesIncludeStereotypesInheritanceAndTransformedBeansButNotProducers() throws IOException {
        Index application = index(InheritedBean.class, StereotypedBean.class, ImplicitBean.class, ProducerBean.class);
        Index combined = index(
                InheritedBean.class,
                ParentBean.class,
                StereotypedBean.class,
                AppStereotype.class,
                SingletonStereotype.class,
                ImplicitBean.class,
                ProducerBean.class,
                ProducedObject.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.beanCount()).isEqualTo(4);
        assertThat(result.sharedFields())
                .containsExactlyInAnyOrder(
                        field(InheritedBean.class, "inherited", "APPLICATION", false),
                        field(StereotypedBean.class, "state", "APPLICATION", false),
                        field(ImplicitBean.class, "state", "SINGLETON", false));
        assertThat(result.sharedFields()).noneMatch(value -> value.className().equals(ProducedObject.class.getName()));
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void respectsNativeRemovalAndExclusionRatherThanScanningEveryAnnotatedClass() throws IOException {
        Index application = index(RemovedBean.class, ExcludedBean.class, RetainedBean.class);
        var context = arc(application, true);

        QuarkusAppMetadata result = collect(application, application, context, List.of(), List.of(), List.of());

        assertThat(result.beanCount()).isEqualTo(1);
        assertThat(result.sharedFields()).containsExactly(field(RetainedBean.class, "state", "SINGLETON", false));
    }

    @Test
    void singletonExcludesPrivateStaticImmutableConcurrentAndResolvedImplicitInjectionFields() throws IOException {
        Index application = index(SingletonFieldBean.class, InjectedDependency.class);
        Index combined = index(
                SingletonFieldBean.class,
                FieldParent.class,
                InjectedDependency.class,
                CustomQualifier.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.sharedFields())
                .containsExactlyInAnyOrder(
                        field(SingletonFieldBean.class, "mutable", "SINGLETON", false),
                        field(SingletonFieldBean.class, "finalList", "SINGLETON", false),
                        field(SingletonFieldBean.class, "finalArray", "SINGLETON", false),
                        field(SingletonFieldBean.class, "inherited", "SINGLETON", false));
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void proxiedNormalScopeReportsThreadSafeHoldersButKeepsValueInjectionAndStaticExclusions() throws IOException {
        Index application = index(FieldBean.class, RequestFieldBean.class, InjectedDependency.class);
        Index combined = index(
                FieldBean.class,
                RequestFieldBean.class,
                FieldParent.class,
                InjectedDependency.class,
                CustomQualifier.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.sharedFields())
                .containsExactlyInAnyOrder(
                        field(FieldBean.class, "mutable", "APPLICATION", false),
                        field(FieldBean.class, "atomic", "APPLICATION", false),
                        field(FieldBean.class, "concurrent", "APPLICATION", false),
                        field(FieldBean.class, "finalList", "APPLICATION", false),
                        field(FieldBean.class, "finalArray", "APPLICATION", false),
                        field(FieldBean.class, "inherited", "APPLICATION", false),
                        field(RequestFieldBean.class, "tenant", "NORMAL", false));
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void resourceFieldsRequireRegisteredEndpointsAndResolvedSharedScope() throws IOException {
        Index application =
                index(SharedResource.class, RequestResource.class, DependentResource.class, NonResource.class);
        var context = arc(application, false);
        List<ResteasyReactiveResourceMethodEntriesBuildItem.Entry> entries = List.of(
                endpoint(application, SharedResource.class, "call", false),
                endpoint(application, RequestResource.class, "call", false),
                endpoint(application, DependentResource.class, "call", false));

        QuarkusAppMetadata result = collect(
                application,
                application,
                context,
                entries,
                List.of(SharedResource.class, RequestResource.class, DependentResource.class),
                List.of());

        assertThat(result.endpointCount()).isEqualTo(3);
        assertThat(result.sharedFields())
                .containsExactlyInAnyOrder(
                        field(SharedResource.class, "state", "SINGLETON", true),
                        field(RequestResource.class, "state", "NORMAL", true),
                        field(NonResource.class, "state", "APPLICATION", false));
    }

    @Test
    void virtualThreadEvidenceUsesUniqueRegisteredInvocationModesNotAnnotationsOrHelpers() throws IOException {
        Index application = index(VirtualResource.class, OutboundClient.class);
        var context = arc(application, false);
        var actual = endpoint(application, VirtualResource.class, "synchronizedCall", true);
        var worker = endpoint(application, VirtualResource.class, "workerCall", false);

        QuarkusAppMetadata result = collect(
                application,
                application,
                context,
                List.of(actual, actual, worker),
                List.of(VirtualResource.class),
                List.of());

        assertThat(result.endpointCount()).isEqualTo(2);
        assertThat(result.synchronizedVirtualThreadMethods())
                .containsExactly(VirtualResource.class.getName() + "#synchronizedCall()");
    }

    @Test
    void inheritedCustomVerbMethodsUseActualRegisteredResourceOwner() throws IOException {
        Index application = index(InheritedResource.class);
        Index combined = index(InheritedResource.class, ResourceParent.class, Object.class);
        var context = arc(combined, false);
        MethodInfo method =
                combined.getClassByName(ResourceParent.class.getName()).firstMethod("inheritedCall");
        var entry = new ResteasyReactiveResourceMethodEntriesBuildItem.Entry(
                null,
                method,
                application.getClassByName(InheritedResource.class.getName()),
                registeredMethod(combined, method, InheritedResource.class, true)
                        .setHttpMethod("PURGE"));

        QuarkusAppMetadata result =
                collect(application, combined, context, List.of(entry), List.of(InheritedResource.class), List.of());

        assertThat(result.endpointCount()).isEqualTo(1);
        assertThat(result.synchronizedVirtualThreadMethods())
                .containsExactly(InheritedResource.class.getName() + "#inheritedCall()");
    }

    @Test
    void inheritedRestAnnotationsDoNotDetermineImplementationSynchronization() throws IOException {
        Index application = index(SynchronizedChild.class, UnsynchronizedChild.class);
        Index combined = index(
                SynchronizedChild.class,
                UnsynchronizedChild.class,
                SynchronizedParent.class,
                UnsynchronizedParent.class,
                Object.class);
        var context = arc(combined, false);
        List<ResteasyReactiveResourceMethodEntriesBuildItem.Entry> entries = new ArrayList<>();
        for (Class<?> child : List.of(SynchronizedChild.class, UnsynchronizedChild.class)) {
            MethodInfo declaration =
                    combined.getClassByName(child.getSuperclass().getName()).firstMethod("call");
            entries.add(new ResteasyReactiveResourceMethodEntriesBuildItem.Entry(
                    null,
                    declaration,
                    application.getClassByName(child.getName()),
                    registeredMethod(combined, declaration, child, true)));
        }

        QuarkusAppMetadata result = collect(
                application,
                combined,
                context,
                entries,
                List.of(SynchronizedChild.class, UnsynchronizedChild.class),
                List.of());

        assertThat(result.synchronizedVirtualThreadMethods())
                .containsExactly(SynchronizedChild.class.getName() + "#call()");
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void missingResolvedImplementationIsUnknownRatherThanUsingTheAnnotationDeclaration() throws IOException {
        Index application = index(VirtualResource.class);
        var context = arc(application, false);
        var entry = endpoint(application, VirtualResource.class, "synchronizedCall", true);
        ((ServerResourceMethod) entry.getResourceMethod()).setActualDeclaringClassName("missing.Implementation");

        QuarkusAppMetadata result =
                collect(application, application, context, List.of(entry), List.of(VirtualResource.class), List.of());

        assertThat(result.synchronizedVirtualThreadMethods()).isEmpty();
        assertThat(result.problems()).extracting("ruleId").containsExactly("QA-PERF-002");
    }

    @Test
    void classicClientCapabilityIsUnknownCoverageRatherThanKnownAbsence() throws IOException {
        Index application = index(OutboundClient.class);
        var context = arc(application, false);
        QuarkusAppMetadata result = QuarkusAppMetadataCollector.collect(
                application,
                application,
                context.beans(),
                context.getInjectionPoints(),
                Optional.empty(),
                Optional.empty(),
                new Capabilities(Set.of(Capability.REST_CLIENT, Capability.RESTEASY_CLIENT)));

        assertThat(result.restClientSupported()).isFalse();
        assertThat(result.restClients()).isEmpty();
        assertThat(result.problems()).extracting("ruleId").containsExactly("QA-WEB-003");
    }

    @Test
    void subresourcesAndNonRootResourcesAreInspectedWithoutEmittingUnresolvedErrors() throws IOException {
        Index application = index(VirtualResource.class, DependentResource.class);
        var context = arc(application, false);

        QuarkusAppMetadata result = collect(
                application,
                application,
                context,
                List.of(
                        endpoint(application, VirtualResource.class, "synchronizedCall", true),
                        endpoint(application, DependentResource.class, "call", false)),
                List.of(),
                List.of(VirtualResource.class, DependentResource.class));

        assertThat(result.endpointCount()).isEqualTo(2);
        assertThat(result.synchronizedVirtualThreadMethods())
                .containsExactly(VirtualResource.class.getName() + "#synchronizedCall()");
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void clientIdentitiesComeFromSurvivingQualifiedBeansIncludingCombinedIndexInterfaces() throws IOException {
        Index application = index(UnusedClient.class);
        Index combined = index(
                OutboundClient.class,
                UnusedClient.class,
                OutboundClient$$CDIWrapper.class,
                RestClient.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.restClientSupported()).isTrue();
        assertThat(result.restClients())
                .containsExactly(new QuarkusAppMetadata.RestClient(OutboundClient.class.getName(), "inventory"));
        assertThat(result.endpointCount()).isZero();
        assertThat(result.beanCount()).isZero();
    }

    @Test
    void customQualifiedClientsDoNotClaimManagedTimeoutConfigurationOrPoisonRule() throws IOException {
        Index application = index(OutboundClient.class, CustomClient.class);
        Index combined = index(OutboundClient.class, CustomClient.class, RestClient.class, Object.class);
        var context = arc(combined, false);
        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.restClients()).isEmpty();
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void excludesKotlinLateinitPropertiesBeanParamFieldsEnumsAndUnindexedJakartaSuperclasses() throws IOException {
        Index application = index(
                KotlinBean.class,
                BeanParamContainer.class,
                EnumHolderBean.class,
                JaxRsApplicationBean.class,
                ScheduledVirtualBean.class);
        Index combined = index(
                KotlinBean.class,
                BeanParamContainer.class,
                EnumHolderBean.class,
                SampleStatus.class,
                JaxRsApplicationBean.class,
                ScheduledVirtualBean.class,
                kotlin.Metadata.class,
                io.quarkus.scheduler.Scheduled.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, combined, context, List.of(), List.of(), List.of());

        assertThat(result.sharedFields()).containsExactly(field(KotlinBean.class, "jvmField", "APPLICATION", false));
        assertThat(result.synchronizedVirtualThreadMethods())
                .containsExactly(ScheduledVirtualBean.class.getName() + "#tick()");
        assertThat(result.problems()).isEmpty();

        Index dependentOnly = index(DependentResource.class);
        QuarkusAppMetadata dependentResult =
                collect(dependentOnly, dependentOnly, arc(dependentOnly, false), List.of(), List.of(), List.of());
        assertThat(dependentResult.beanCount()).isZero();
    }

    @Test
    void endpointLimitsYieldFixedCoverageProblems() throws IOException {
        Index application = index(VirtualResource.class);
        var context = arc(application, false);
        var entry = endpoint(application, VirtualResource.class, "synchronizedCall", true);

        QuarkusAppMetadata result = collect(
                application,
                application,
                context,
                Collections.nCopies(QuarkusAppMetadataStore.MAX_MEMBERS + 1, entry),
                List.of(VirtualResource.class),
                List.of());

        assertThat(result.endpointCount()).isZero();
        assertThat(result.problems()).allMatch(problem -> problem.message().equals(QuarkusAppMetadataStore.INCOMPLETE));
        assertThat(result.problems()).extracting("ruleId").contains("QA-CDI-002", "QA-PERF-002");
    }

    @Test
    void classLimitsStopBeforeTraversingOrAllocatingTheOversizedInventory() throws IOException {
        Index index = index(VirtualResource.class);
        IndexView oversized = (IndexView) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {IndexView.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("getKnownClasses")) {
                        return Collections.nCopies(
                                QuarkusAppMetadataStore.MAX_CLASSES + 1, index.getClassByName(VirtualResource.class));
                    }
                    throw new AssertionError("The oversized index must not be traversed");
                });
        QuarkusAppMetadata result = QuarkusAppMetadataCollector.collect(
                oversized, index, List.of(), List.of(), Optional.empty(), Optional.empty(), new Capabilities(Set.of()));

        assertThat(result.available()).isTrue();
        assertThat(result.beanCount()).isZero();
        assertThat(result.problems())
                .hasSize(10)
                .allMatch(problem -> problem.message().equals(QuarkusAppMetadataStore.INCOMPLETE));
    }

    @Test
    void transactionalReactiveEndpointsOnEventLoopWithImperativePersistenceAreCaptured() throws IOException {
        Index application = index(
                TransactionalEventLoopResource.class,
                ClassLevelTransactionalResource.class,
                InheritedTransactionalChildResource.class,
                StereotypedTransactionalResource.class,
                TransformedTransactionalResource.class);
        Index combined = index(
                TransactionalEventLoopResource.class,
                ClassLevelTransactionalResource.class,
                InheritedTransactionalBaseResource.class,
                InheritedTransactionalChildResource.class,
                TransactionalStereotype.class,
                StereotypedTransactionalResource.class,
                TransformedTransactionalResource.class,
                Transactional.class,
                Object.class);
        var context = arc(combined, false);
        List<ResteasyReactiveResourceMethodEntriesBuildItem.Entry> entries = List.of(
                endpoint(application, TransactionalEventLoopResource.class, "uniTransactional", false, false),
                endpoint(application, TransactionalEventLoopResource.class, "restResponseUni", false, false),
                endpoint(application, TransactionalEventLoopResource.class, "explicitlyBlocking", false, true),
                endpoint(application, TransactionalEventLoopResource.class, "quarkus333BlockingDefault", false, true),
                endpoint(application, TransactionalEventLoopResource.class, "virtualThreadReactive", true, false),
                endpoint(application, TransactionalEventLoopResource.class, "synchronousTransactional", false, true),
                endpoint(application, ClassLevelTransactionalResource.class, "inheritedFromClass", false, false),
                endpoint(application, ClassLevelTransactionalResource.class, "notSupportedOverride", false, false),
                endpoint(application, ClassLevelTransactionalResource.class, "neverOverride", false, false),
                endpoint(
                        combined,
                        application,
                        InheritedTransactionalBaseResource.class,
                        InheritedTransactionalChildResource.class,
                        "inheritedEndpoint",
                        false,
                        false),
                endpoint(application, StereotypedTransactionalResource.class, "stereotypedUni", false, false),
                endpoint(application, TransformedTransactionalResource.class, "transformedUni", false, false));
        List<Class<?>> roots = List.of(
                TransactionalEventLoopResource.class,
                ClassLevelTransactionalResource.class,
                InheritedTransactionalChildResource.class,
                StereotypedTransactionalResource.class,
                TransformedTransactionalResource.class);

        for (String capability : List.of(Capability.HIBERNATE_ORM, Capability.AGROAL)) {
            QuarkusAppMetadata result =
                    collect(application, combined, context, entries, roots, List.of(), Set.of(capability));
            assertThat(result.transactionalEventLoopMethods())
                    .as(capability)
                    .containsExactlyInAnyOrder(
                            TransactionalEventLoopResource.class.getName() + "#uniTransactional()",
                            TransactionalEventLoopResource.class.getName() + "#restResponseUni()",
                            ClassLevelTransactionalResource.class.getName() + "#inheritedFromClass()",
                            InheritedTransactionalChildResource.class.getName() + "#inheritedEndpoint()",
                            StereotypedTransactionalResource.class.getName() + "#stereotypedUni()",
                            TransformedTransactionalResource.class.getName() + "#transformedUni()");
            assertThat(result.problems()).as(capability).isEmpty();
        }

        QuarkusAppMetadata reactiveOnly = collect(
                application,
                combined,
                context,
                entries,
                roots,
                List.of(),
                Set.of(Capability.HIBERNATE_REACTIVE, Capability.REST_CLIENT_REACTIVE));
        assertThat(reactiveOnly.transactionalEventLoopMethods()).isEmpty();
        assertThat(reactiveOnly.problems()).isEmpty();
    }

    @Test
    void detectsUnproxyableNormalScopedBeansReactiveVirtualThreadsAndVirtualThreadEntries() throws IOException {
        Index application = index(
                RetainedBean.class,
                NoArgMissingParent.class,
                UnproxyableChildBean.class,
                SealedNormalBean.class,
                PermittedChildBean.class,
                ReactiveVirtualResource.class);
        Index combined = index(
                RetainedBean.class,
                NoArgMissingParent.class,
                UnproxyableChildBean.class,
                SealedNormalBean.class,
                PermittedChildBean.class,
                ReactiveVirtualResource.class,
                Object.class);
        var context = arc(combined, false, true);
        var reactiveEntry = endpoint(application, ReactiveVirtualResource.class, "reactiveEndpoint", true);

        QuarkusAppMetadata result = collect(
                application,
                combined,
                context,
                List.of(reactiveEntry),
                List.of(ReactiveVirtualResource.class),
                List.of());

        assertThat(result.unproxyableNormalScopedBeans())
                .containsExactlyInAnyOrder(UnproxyableChildBean.class.getName(), SealedNormalBean.class.getName());
        assertThat(result.reactiveVirtualThreadMethods())
                .containsExactly(ReactiveVirtualResource.class.getName() + "#reactiveEndpoint()");
        assertThat(result.virtualThreadMethods())
                .containsExactly(ReactiveVirtualResource.class.getName() + "#reactiveEndpoint()");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void proxyableJdkProducerTypesAreNotHighFindingsWithDefaultArcSettings(boolean indexedJdkTypes) throws IOException {
        Index application = index(ProxyableJdkProducers.class);
        Index combined = index(
                ProxyableJdkProducers.class,
                java.time.Clock.class,
                java.time.InstantSource.class,
                java.net.http.HttpClient.class,
                Runnable.class,
                AtomicInteger.class,
                Number.class,
                Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(
                application, indexedJdkTypes ? combined : application, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans()).isEmpty();
        assertThat(result.problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nativeStrictUnproxyabilityOverridesAnOtherwiseProxyableJdkShape(boolean indexedJdkTypes) throws IOException {
        Index application = index(ProxyableJdkProducers.class);
        Index combined = index(
                ProxyableJdkProducers.class,
                java.time.Clock.class,
                java.time.InstantSource.class,
                java.net.http.HttpClient.class,
                Runnable.class,
                AtomicInteger.class,
                Number.class,
                Object.class);
        var context = arc(combined, false, true);

        QuarkusAppMetadata result = collect(
                application, indexedJdkTypes ? combined : application, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans())
                .containsExactly(ProxyableJdkProducers.class.getName() + ".counter");
        assertThat(result.problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sealedInterfaceProducersRetainNativeErrorsEvenWithoutReturnTypeMetadata(boolean indexedReturnType)
            throws IOException {
        Index application = index(SealedInterfaceProducer.class);
        Index combined =
                index(SealedInterfaceProducer.class, SealedService.class, PermittedService.class, Object.class);
        var context = arc(combined, false, true);

        QuarkusAppMetadata result = collect(
                application, indexedReturnType ? combined : application, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans())
                .containsExactly(SealedInterfaceProducer.class.getName() + "#service()");
        assertThat(result.problems()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void untransformableJdkProducerShapesRemainFindings(boolean indexedJdkTypes) throws IOException {
        Index application = index(UnproxyableJdkProducers.class);
        Index combined = index(
                UnproxyableJdkProducers.class,
                String.class,
                Optional.class,
                java.io.FilterInputStream.class,
                java.io.InputStream.class,
                java.io.ObjectStreamClass.class,
                java.lang.constant.ConstantDesc.class,
                Object.class);
        var context = arc(combined, false, true);

        QuarkusAppMetadata result = collect(
                application, indexedJdkTypes ? combined : application, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans())
                .containsExactlyInAnyOrder(
                        UnproxyableJdkProducers.class.getName() + ".finalClass",
                        UnproxyableJdkProducers.class.getName() + ".privateConstructor",
                        UnproxyableJdkProducers.class.getName() + ".missingConstructor",
                        UnproxyableJdkProducers.class.getName() + ".packagePrivateConstructor",
                        UnproxyableJdkProducers.class.getName() + ".sealedInterface");
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void missingProducerTypeMetadataIsUnknownRatherThanProofOfProxyability() throws IOException {
        Index application = index(UnknownProducerBean.class);
        Index combined = index(UnknownProducerBean.class, ProducedObject.class, Object.class);
        var context = arc(combined, false);

        QuarkusAppMetadata result = collect(application, application, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans()).isEmpty();
        assertThat(result.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.ruleId()).isEqualTo("QA-CDI-005");
            assertThat(problem.message()).isEqualTo(QuarkusAppMetadataStore.UNRESOLVED);
        });
    }

    @Test
    void unreadableProducerTypeMetadataOnlyLimitsTheProxyabilityRule() throws IOException {
        Index application = index(ProxyableJdkProducers.class);
        Index combined = index(
                ProxyableJdkProducers.class,
                java.time.Clock.class,
                java.time.InstantSource.class,
                java.net.http.HttpClient.class,
                Runnable.class,
                AtomicInteger.class,
                Number.class,
                Object.class);
        var context = arc(combined, false);
        IndexView unreadable = (IndexView) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {IndexView.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("getClassByName")
                            && arguments[0].toString().equals(java.time.Clock.class.getName())) {
                        throw new IllegalStateException("Producer type metadata is unreadable");
                    }
                    return method.invoke(combined, arguments);
                });

        QuarkusAppMetadata result = collect(application, unreadable, context, List.of(), List.of(), List.of());

        assertThat(result.unproxyableNormalScopedBeans()).isEmpty();
        assertThat(result.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.ruleId()).isEqualTo("QA-CDI-005");
            assertThat(problem.message()).isEqualTo(QuarkusAppMetadataStore.UNRESOLVED);
        });
    }

    @Test
    void retainsConfigurationAnnotationsAsNonScoredDeclarationsWithoutRequiringBeans() throws IOException {
        Index application = index(ConfigurationDeclarations.class, MappingDeclaration.class);
        var context = arc(application, false);

        QuarkusAppMetadata result = collect(application, application, context, List.of(), List.of(), List.of());

        assertThat(result.beanCount()).isZero();
        assertThat(result.configPropertyCount()).isEqualTo(2);
        assertThat(result.configMappingCount()).isEqualTo(1);
        assertThat(result.problems()).isEmpty();
    }

    @Test
    void finalCustomTemporalTypesAreNotAssumedImmutableByPackagePrefix() throws IOException {
        Index application = index(UnknownTemporalBean.class);
        var context = arc(application, false);

        QuarkusAppMetadata result = collect(application, application, context, List.of(), List.of(), List.of());

        assertThat(result.sharedFields())
                .containsExactly(field(UnknownTemporalBean.class, "temporal", "SINGLETON", false));
    }

    @Test
    void inheritanceTraversalIsBoundedAndMissingMetadataDoesNotClaimClean() throws IOException {
        Index application = index(InheritedBean.class);
        ClassInfo bean = application.getClassByName(InheritedBean.class.getName());
        assertThatThrownBy(() -> QuarkusAppMetadataCollector.collectFields(
                        bean,
                        application,
                        "APPLICATION",
                        false,
                        Set.of(),
                        new ArrayList<>(),
                        new QuarkusAppMetadataCollector.Budget(0)))
                .isInstanceOf(RuntimeException.class);

        Index combined = index(InheritedBean.class, ParentBean.class, SingletonStereotype.class, Object.class);
        var context = arc(combined, false);
        QuarkusAppMetadata result = collect(application, application, context, List.of(), List.of(), List.of());
        assertThat(result.problems()).extracting("ruleId").contains("QA-CDI-004");
    }

    private static QuarkusAppMetadata collect(
            Index application,
            IndexView combined,
            BeanDeploymentValidator.ValidationContext context,
            List<ResteasyReactiveResourceMethodEntriesBuildItem.Entry> entries,
            List<Class<?>> roots,
            List<Class<?>> subresources) {
        return collect(
                application, combined, context, entries, roots, subresources, Set.of(Capability.REST_CLIENT_REACTIVE));
    }

    private static QuarkusAppMetadata collect(
            Index application,
            IndexView combined,
            BeanDeploymentValidator.ValidationContext context,
            List<ResteasyReactiveResourceMethodEntriesBuildItem.Entry> entries,
            List<Class<?>> roots,
            List<Class<?>> subresources,
            Set<String> capabilities) {
        return QuarkusAppMetadataCollector.collect(
                application,
                combined,
                context.beans(),
                context.getInjectionPoints(),
                Optional.of(new ResteasyReactiveResourceMethodEntriesBuildItem(entries)),
                Optional.of(new SetupEndpointsResultBuildItem(
                        roots.stream()
                                .map(type -> new ResourceClass().setClassName(type.getName()))
                                .toList(),
                        subresources.stream()
                                .map(type -> new ResourceClass().setClassName(type.getName()))
                                .toList(),
                        null,
                        null)),
                new Capabilities(capabilities),
                context.get(BuildExtension.Key.ANNOTATION_STORE));
    }

    private static ResteasyReactiveResourceMethodEntriesBuildItem.Entry endpoint(
            Index index, Class<?> type, String name, boolean virtual) {
        return endpoint(index, type, name, virtual, false);
    }

    private static ResteasyReactiveResourceMethodEntriesBuildItem.Entry endpoint(
            Index index, Class<?> type, String name, boolean virtual, boolean blocking) {
        return endpoint(index, index, type, type, name, virtual, blocking);
    }

    private static ResteasyReactiveResourceMethodEntriesBuildItem.Entry endpoint(
            Index combined,
            Index application,
            Class<?> declaringType,
            Class<?> actualType,
            String name,
            boolean virtual,
            boolean blocking) {
        MethodInfo declaration =
                combined.getClassByName(declaringType.getName()).firstMethod(name);
        ClassInfo owner = application.getClassByName(actualType.getName());
        return new ResteasyReactiveResourceMethodEntriesBuildItem.Entry(
                null,
                declaration,
                owner,
                registeredMethod(combined, declaration, actualType, virtual).setBlocking(blocking));
    }

    private static ServerResourceMethod registeredMethod(
            Index index, MethodInfo declaration, Class<?> owner, boolean virtual) {
        MethodInfo implementation = ServerEndpointIndexer.findEndpointImplementation(
                declaration, index.getClassByName(owner.getName()), index);
        ServerResourceMethod method = new ServerResourceMethod();
        method.setHttpMethod("GET").setRunOnVirtualThread(virtual);
        method.setActualDeclaringClassName(
                implementation.declaringClass().name().toString());
        return method;
    }

    private static BeanDeploymentValidator.ValidationContext arc(Index index, boolean removeUnused) throws IOException {
        return arc(index, removeUnused, false);
    }

    private static BeanDeploymentValidator.ValidationContext arc(
            Index index, boolean removeUnused, boolean strictCompatibility) throws IOException {
        var resolvedIndex = CompositeIndex.create(
                index,
                index(
                        ApplicationScoped.class,
                        RequestScoped.class,
                        Dependent.class,
                        Singleton.class,
                        jakarta.enterprise.inject.Default.class,
                        jakarta.enterprise.inject.Any.class));
        BeanProcessor processor = BeanProcessor.builder()
                .setImmutableBeanArchiveIndex(resolvedIndex)
                .setComputingBeanArchiveIndex(resolvedIndex)
                .setApplicationIndex(index)
                .setRemoveUnusedBeans(removeUnused)
                .setTransformUnproxyableClasses(true)
                .setStrictCompatibility(strictCompatibility)
                .addRemovalExclusion(bean -> bean.getBeanClass().toString().equals(RetainedBean.class.getName()))
                .addExcludeType(info -> info.name().toString().equals(ExcludedBean.class.getName()))
                .addAnnotationTransformation(new AnnotationsTransformer() {
                    @Override
                    public void transform(TransformationContext context) {
                        if (context.getTarget().kind() == AnnotationTarget.Kind.CLASS
                                && context.getTarget()
                                        .asClass()
                                        .name()
                                        .toString()
                                        .equals(ImplicitBean.class.getName())) {
                            context.transform().add(Singleton.class).done();
                        } else if (context.getTarget().kind() == AnnotationTarget.Kind.FIELD
                                && context.getTarget()
                                        .asField()
                                        .hasAnnotation(DotName.createSimple(CustomQualifier.class))) {
                            context.transform().add(Inject.class).done();
                        } else if (context.getTarget().kind() == AnnotationTarget.Kind.METHOD
                                && context.getTarget()
                                        .asMethod()
                                        .declaringClass()
                                        .name()
                                        .toString()
                                        .equals(TransformedTransactionalResource.class.getName())
                                && context.getTarget().asMethod().name().equals("transformedUni")) {
                            context.transform().add(Transactional.class).done();
                        }
                    }
                })
                .build();
        processor.registerCustomContexts();
        processor.registerScopes();
        var registration = processor.registerBeans();
        processor.registerSyntheticInjectionPoints(registration);
        processor.registerSyntheticObservers();
        try {
            processor
                    .getBeanDeployment()
                    .getClass()
                    .getMethod("initBeanByTypeMap")
                    .invoke(processor.getBeanDeployment());
        } catch (NoSuchMethodException ignored) {
            // Quarkus 3.40+ initializes the lookup map during bean registration.
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot initialize Arc bean lookup", e);
        }
        processor.initialize(ignored -> {}, List.of());
        var context = processor.validate(ignored -> {});
        processor.processValidationErrors(context);
        return context;
    }

    private static Index index(Class<?>... types) throws IOException {
        Indexer indexer = new Indexer();
        for (Class<?> type : types) {
            indexer.indexClass(type);
        }
        return indexer.complete();
    }

    private static SharedField field(Class<?> owner, String name, String scope, boolean resource) {
        return new SharedField(owner.getName(), name, scope, resource);
    }

    @ApplicationScoped
    static class ParentBean {
        public int inherited;
    }

    @SingletonStereotype
    static class InheritedBean extends ParentBean {}

    @Stereotype
    @Singleton
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface SingletonStereotype {}

    @Stereotype
    @ApplicationScoped
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.TYPE)
    @interface AppStereotype {}

    @AppStereotype
    static class StereotypedBean {
        public int state;
    }

    static class ImplicitBean {
        public int state;
    }

    @Singleton
    static class ProducerBean {
        @Produces
        @ApplicationScoped
        ProducedObject create() {
            return new ProducedObject();
        }
    }

    static class ProducedObject {
        public int state;
    }

    @Singleton
    static class RemovedBean {
        public int state;
    }

    @Singleton
    static class ExcludedBean {
        public int state;
    }

    @Singleton
    static class RetainedBean {
        public int state;
    }

    @Qualifier
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.FIELD, ElementType.TYPE})
    @interface CustomQualifier {}

    @Singleton
    @CustomQualifier
    static class InjectedDependency {}

    static class FieldParent {
        public int inherited;

        @CustomQualifier
        public InjectedDependency implicitInjection;
    }

    @ApplicationScoped
    static class FieldBean extends FieldParent {
        public int mutable;
        private int hidden;
        public static int global;
        public final int primitive = 1;
        public final String text = "";
        public final java.time.Instant time = java.time.Instant.EPOCH;
        public final AtomicInteger atomic = new AtomicInteger();
        public final ConcurrentHashMap<String, String> concurrent = new ConcurrentHashMap<>();
        public final List<String> finalList = new ArrayList<>();
        public final int[] finalArray = new int[1];
    }

    @Singleton
    static class SingletonFieldBean extends FieldParent {
        public int mutable;
        private int hidden;
        public static int global;
        public final int primitive = 1;
        public final String text = "";
        public final java.time.Instant time = java.time.Instant.EPOCH;
        public final AtomicInteger atomic = new AtomicInteger();
        public final ConcurrentHashMap<String, String> concurrent = new ConcurrentHashMap<>();
        public final List<String> finalList = new ArrayList<>();
        public final int[] finalArray = new int[1];
    }

    @RequestScoped
    static class RequestFieldBean {
        public String tenant;
        private String hidden;
        public static String global;

        @Inject
        @CustomQualifier
        public InjectedDependency injected;
    }

    @Singleton
    @Path("/shared")
    static class SharedResource {
        public int state;

        @QueryParam("query")
        public String injectedParameter;

        @GET
        public String call() {
            return "";
        }
    }

    @RequestScoped
    @Path("/request")
    static class RequestResource {
        public int state;

        @GET
        public String call() {
            return "";
        }
    }

    @Dependent
    @Path("/dependent")
    static class DependentResource {
        public int state;

        @GET
        public String call() {
            return "";
        }
    }

    @ApplicationScoped
    static class NonResource {
        public int state;
    }

    @Singleton
    @Path("/virtual")
    @io.smallrye.common.annotation.RunOnVirtualThread
    static class VirtualResource {
        @GET
        @io.smallrye.common.annotation.RunOnVirtualThread
        public synchronized String synchronizedCall() {
            return "";
        }

        public synchronized String workerCall() {
            return "";
        }

        public synchronized void helper() {}
    }

    static class ResourceParent {
        public synchronized String inheritedCall() {
            return "";
        }
    }

    @Singleton
    static class InheritedResource extends ResourceParent {}

    static class SynchronizedParent {
        @GET
        public synchronized String call() {
            return "";
        }
    }

    @Singleton
    static class UnsynchronizedChild extends SynchronizedParent {
        @Override
        public String call() {
            return "";
        }
    }

    static class UnsynchronizedParent {
        @GET
        public String call() {
            return "";
        }
    }

    @Singleton
    static class SynchronizedChild extends UnsynchronizedParent {
        @Override
        public synchronized String call() {
            return "";
        }
    }

    @RegisterRestClient(configKey = "inventory")
    interface OutboundClient {
        @GET
        String call();
    }

    @RegisterRestClient
    interface UnusedClient {
        @GET
        String call();
    }

    @Singleton
    @RestClient
    static class OutboundClient$$CDIWrapper implements OutboundClient {
        public String call() {
            throw new AssertionError("Application code must not be invoked");
        }
    }

    @Singleton
    @RestClient
    static class CustomClient implements OutboundClient {
        public String call() {
            throw new AssertionError("Application code must not be invoked");
        }
    }

    static class ConfigurationDeclarations {
        @ConfigProperty(name = "sample.field")
        String field;

        void parameter(@ConfigProperty(name = "sample.parameter") String value) {}
    }

    @io.smallrye.config.ConfigMapping(prefix = "sample")
    interface MappingDeclaration {
        String text();
    }

    @Singleton
    static class UnknownTemporalBean {
        public final java.time.temporal.Temporal temporal = null;
    }

    enum SampleStatus {
        PENDING,
        DONE
    }

    @Singleton
    static class EnumHolderBean {
        public final SampleStatus status = SampleStatus.PENDING;
        public final java.util.concurrent.TimeUnit unit = java.util.concurrent.TimeUnit.SECONDS;
    }

    @RequestScoped
    static class BeanParamContainer {
        @QueryParam("filter")
        public String filter;

        @org.jboss.resteasy.reactive.RestQuery("sort")
        public String sort;
    }

    @Singleton
    static class JaxRsApplicationBean extends jakarta.ws.rs.core.Application {}

    @Singleton
    @io.smallrye.common.annotation.RunOnVirtualThread
    static class ScheduledVirtualBean {
        @io.quarkus.scheduler.Scheduled(every = "10s")
        @io.smallrye.common.annotation.RunOnVirtualThread
        public synchronized void tick() {}

        @io.quarkus.scheduler.Scheduled(every = "10s")
        public synchronized void classLevelOnlyDoesNotDispatchScheduledOnVirtualThread() {}
    }

    @ApplicationScoped
    @kotlin.Metadata
    static class KotlinBean {
        public String lateinitProp;
        public boolean isReady;
        public String jvmField;

        public String getLateinitProp() {
            return lateinitProp;
        }

        public void setLateinitProp(String value) {
            this.lateinitProp = value;
        }

        public boolean isReady() {
            return isReady;
        }

        public void setReady(boolean value) {
            this.isReady = value;
        }
    }

    static class NoArgMissingParent {
        NoArgMissingParent(String required) {}
    }

    @ApplicationScoped
    static class UnproxyableChildBean extends NoArgMissingParent {
        @Inject
        UnproxyableChildBean(RetainedBean dep) {
            super(dep.toString());
        }
    }

    @ApplicationScoped
    static sealed class SealedNormalBean permits PermittedChildBean {}

    static final class PermittedChildBean extends SealedNormalBean {}

    sealed interface SealedService permits PermittedService {}

    static final class PermittedService implements SealedService {}

    @Singleton
    static class SealedInterfaceProducer {
        @Produces
        @ApplicationScoped
        SealedService service() {
            throw new AssertionError("Metadata collection must not invoke a producer");
        }
    }

    @Singleton
    static class ProxyableJdkProducers {
        @Produces
        @ApplicationScoped
        java.time.Clock clock() {
            throw new AssertionError("Metadata collection must not invoke a producer");
        }

        @Produces
        @ApplicationScoped
        java.net.http.HttpClient client;

        @Produces
        @ApplicationScoped
        Runnable task;

        @Produces
        @ApplicationScoped
        AtomicInteger counter;
    }

    @Singleton
    static class UnproxyableJdkProducers {
        @Produces
        @ApplicationScoped
        String finalClass;

        @Produces
        @ApplicationScoped
        Optional<String> privateConstructor;

        @Produces
        @ApplicationScoped
        java.io.FilterInputStream missingConstructor;

        @Produces
        @ApplicationScoped
        java.io.ObjectStreamClass packagePrivateConstructor;

        @Produces
        @ApplicationScoped
        java.lang.constant.ConstantDesc sealedInterface;
    }

    @Singleton
    static class UnknownProducerBean {
        @Produces
        @ApplicationScoped
        ProducedObject object() {
            throw new AssertionError("Metadata collection must not invoke a producer");
        }
    }

    @Singleton
    @Path("/reactive-vt")
    static class ReactiveVirtualResource {
        @GET
        @io.smallrye.common.annotation.RunOnVirtualThread
        public java.util.concurrent.CompletionStage<String> reactiveEndpoint() {
            return java.util.concurrent.CompletableFuture.completedFuture("");
        }
    }

    @Singleton
    @Path("/tx-event-loop")
    static class TransactionalEventLoopResource {
        @GET
        @Transactional
        public Uni<String> uniTransactional() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional
        public org.jboss.resteasy.reactive.RestResponse<Uni<String>> restResponseUni() {
            return null;
        }

        @GET
        @Transactional
        @io.smallrye.common.annotation.Blocking
        public Uni<String> explicitlyBlocking() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional
        public Uni<String> quarkus333BlockingDefault() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional
        @io.smallrye.common.annotation.RunOnVirtualThread
        public Uni<String> virtualThreadReactive() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional
        public String synchronousTransactional() {
            return "";
        }
    }

    @Singleton
    @Path("/tx-class")
    @Transactional
    static class ClassLevelTransactionalResource {
        @GET
        public Uni<String> inheritedFromClass() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional(Transactional.TxType.NOT_SUPPORTED)
        public Uni<String> notSupportedOverride() {
            return Uni.createFrom().item("");
        }

        @GET
        @Transactional(Transactional.TxType.NEVER)
        public Uni<String> neverOverride() {
            return Uni.createFrom().item("");
        }
    }

    @Transactional
    static class InheritedTransactionalBaseResource {
        @GET
        public java.util.concurrent.CompletionStage<String> inheritedEndpoint() {
            return java.util.concurrent.CompletableFuture.completedFuture("");
        }
    }

    @Singleton
    @Path("/tx-inherited")
    static class InheritedTransactionalChildResource extends InheritedTransactionalBaseResource {}

    @Stereotype
    @Inherited
    @Transactional
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    @interface TransactionalStereotype {}

    @Singleton
    @Path("/tx-stereotype")
    @TransactionalStereotype
    static class StereotypedTransactionalResource {
        @GET
        public Uni<String> stereotypedUni() {
            return Uni.createFrom().item("");
        }
    }

    @Singleton
    @Path("/tx-transformed")
    static class TransformedTransactionalResource {
        @GET
        public Uni<String> transformedUni() {
            return Uni.createFrom().item("");
        }
    }
}
