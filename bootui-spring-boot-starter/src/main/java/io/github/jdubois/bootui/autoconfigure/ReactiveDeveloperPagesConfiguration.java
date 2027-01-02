package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.reactive.BootUiReactivePaths;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveLocalhostOnlyFilter;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactivePeerAddress;
import io.github.jdubois.bootui.autoconfigure.reactive.ReactiveRequestCorrelationFilter;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import java.util.Map;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.webflux.autoconfigure.error.DefaultErrorWebExceptionHandler;
import org.springframework.boot.webflux.autoconfigure.error.ErrorWebFluxAutoConfiguration;
import org.springframework.boot.webflux.error.ErrorAttributes;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.reactive.result.view.ViewResolver;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.boot.webflux.autoconfigure.error.DefaultErrorWebExceptionHandler")
@ConditionalOnProperty(prefix = "bootui.developer-pages", name = "enabled", matchIfMissing = true)
class ReactiveDeveloperPagesConfiguration {
    @Bean
    DeveloperPages bootUiReactiveDeveloperPages(BootUiProperties properties, ApplicationContext context) {
        return new DeveloperPages(
                properties, BootUiEngineConfiguration.resolveMappingsBasePath(context, context.getEnvironment()));
    }

    @Bean
    SmartInitializingSingleton bootUiReactivePageRoutes(ConfigurableListableBeanFactory beans, DeveloperPages pages) {
        return () -> {
            if (beans.getSingleton("requestMappingHandlerMapping") instanceof RequestMappingHandlerMapping mappings) {
                pages.setRoutes(mappings.getHandlerMethods().keySet().stream()
                        .filter(info -> info.getMethodsCondition().getMethods().contains(RequestMethod.GET))
                        .flatMap(info -> info.getPatternsCondition().getPatterns().stream())
                        .map(pattern -> pattern.getPatternString()));
            }
        };
    }

    // Boot has no reactive ErrorViewResolver. Specialize only its own handler, retaining its bean order,
    // codecs and custom error attributes, without installing a handler when Boot's configuration backed off.
    @Bean
    static BeanPostProcessor bootUiReactiveErrorViews(
            ConfigurableListableBeanFactory beans, ApplicationContext context) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String name) {
                if (bean.getClass() != DefaultErrorWebExceptionHandler.class
                        || !beans.containsBeanDefinition(name)
                        || !ErrorWebFluxAutoConfiguration.class
                                .getName()
                                .equals(beans.getBeanDefinition(name).getFactoryBeanName())) {
                    return bean;
                }
                var handler = new DeveloperErrorHandler(
                        context,
                        beans.getBean(WebProperties.class),
                        beans.getBean(DeveloperPages.class),
                        beans.getBean(ReactiveLocalhostOnlyFilter.class));
                var codecs = beans.getBean(ServerCodecConfigurer.class);
                handler.setMessageReaders(codecs.getReaders());
                handler.setMessageWriters(codecs.getWriters());
                handler.setViewResolvers(beans.getBeanProvider(ViewResolver.class)
                        .orderedStream()
                        .toList());
                return handler;
            }
        };
    }

    static final class DeveloperErrorHandler extends DefaultErrorWebExceptionHandler {
        private static final Object REQUEST = new Object();
        private final DeveloperPages pages;
        private final ReactiveLocalhostOnlyFilter localhost;

        DeveloperErrorHandler(
                ApplicationContext context,
                WebProperties web,
                DeveloperPages pages,
                ReactiveLocalhostOnlyFilter localhost) {
            super(context.getBean(ErrorAttributes.class), web.getResources(), web.getError(), context);
            this.pages = pages;
            this.localhost = localhost;
        }

        @Override
        protected Mono<ServerResponse> renderErrorView(ServerRequest request) {
            // The view callbacks have no request argument. Scope it to this subscription, not the event-loop thread.
            return super.renderErrorView(request).contextWrite(ctx -> ctx.put(REQUEST, request));
        }

        @Override
        protected Mono<ServerResponse> renderErrorView(
                String name, ServerResponse.BodyBuilder response, Map<String, Object> error) {
            if (pages.overrideApplicationPages() && name.equals("error/" + error.get("status"))) {
                return developerPage(response, error)
                        .switchIfEmpty(Mono.defer(() -> super.renderErrorView(name, response, error)));
            }
            return super.renderErrorView(name, response, error);
        }

        @Override
        protected Mono<ServerResponse> renderDefaultErrorView(
                ServerResponse.BodyBuilder response, Map<String, Object> error) {
            return developerPage(response, error)
                    .switchIfEmpty(Mono.defer(() -> super.renderDefaultErrorView(response, error)));
        }

        private Mono<ServerResponse> developerPage(ServerResponse.BodyBuilder response, Map<String, Object> error) {
            return Mono.deferContextual(ctx -> {
                ServerRequest request = ctx.get(REQUEST);
                var http = request.exchange().getRequest();
                if (!localhost.permitsDeveloperPage(http)) return Mono.empty();
                var headers = http.getHeaders();
                var peer = new LocalhostGuardRequest(
                        http.getMethod().name(),
                        localhost.remoteAddress(http),
                        ReactivePeerAddress.hostAuthority(http),
                        headers.getOrigin(),
                        headers.getFirst("Sec-Fetch-Site"),
                        http.getURI().getScheme());
                if (!(error.get("status") instanceof Integer status)) return Mono.empty();
                String html = pages.render(
                        status,
                        BootUiReactivePaths.pathWithinApplication(http),
                        peer,
                        headers.getFirst("Sec-Fetch-Dest"),
                        headers.getFirst("Accept"),
                        ReactiveRequestCorrelationFilter.correlation(request.exchange()),
                        getError(request));
                if (html == null) return Mono.empty();
                DeveloperPages.HEADERS.forEach(response::header);
                return response.bodyValue(html);
            });
        }
    }
}
