package io.github.jdubois.bootui.autoconfigure;

import io.github.jdubois.bootui.autoconfigure.activity.RequestCorrelationFilter;
import io.github.jdubois.bootui.autoconfigure.safety.LocalhostOnlyFilter;
import io.github.jdubois.bootui.autoconfigure.safety.ServletPeerAddress;
import io.github.jdubois.bootui.engine.safety.LocalhostGuardRequest;
import io.github.jdubois.bootui.spi.CorrelationContext;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.UrlPathHelper;

@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController")
@ConditionalOnProperty(prefix = "bootui.developer-pages", name = "enabled", matchIfMissing = true)
class MvcDeveloperPagesConfiguration implements WebMvcConfigurer, SmartInitializingSingleton {
    private final ConfigurableListableBeanFactory beans;
    private final LocalhostOnlyFilter localhost;
    private final DeveloperPages pages;
    private final String base;

    MvcDeveloperPagesConfiguration(
            ConfigurableListableBeanFactory beans,
            ApplicationContext context,
            LocalhostOnlyFilter localhost,
            BootUiProperties properties) {
        this.beans = beans;
        this.localhost = localhost;
        this.base = BootUiEngineConfiguration.resolveMappingsBasePath(context, context.getEnvironment());
        this.pages = new DeveloperPages(properties, base);
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (beans.getSingleton("requestMappingHandlerMapping") instanceof RequestMappingHandlerMapping mappings) {
            pages.setRoutes(mappings.getHandlerMethods().keySet().stream()
                    .filter(info -> info.getMethodsCondition().getMethods().contains(RequestMethod.GET))
                    .flatMap(info -> info.getPatternValues().stream()));
        }
    }

    // Decorate only Boot's last-resort view. Even an application ViewResolver for "error" must get first choice.
    @Bean
    static BeanPostProcessor bootUiWhitelabelView(ObjectProvider<MvcDeveloperPagesConfiguration> configuration) {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (!name.equals("error")
                        || !(bean instanceof View fallback)
                        || !bean.getClass()
                                .getName()
                                .equals(
                                        "org.springframework.boot.webmvc.autoconfigure.error.ErrorMvcAutoConfiguration$StaticView")) {
                    return bean;
                }
                return new View() {
                    @Override
                    public String getContentType() {
                        return fallback.getContentType();
                    }

                    @Override
                    public void render(Map<String, ?> model, HttpServletRequest request, HttpServletResponse response)
                            throws Exception {
                        View page = configuration.getObject().developerView(request, response);
                        (page == null ? fallback : page).render(model, request, response);
                    }
                };
            }
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        if (!pages.overrideApplicationPages()) return;
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public void postHandle(
                    HttpServletRequest request, HttpServletResponse response, Object handler, ModelAndView view) {
                if (view == null
                        || !(handler instanceof HandlerMethod method)
                        || method.getBeanType() != BasicErrorController.class
                        || !method.getMethod().getName().equals("errorHtml")) {
                    return;
                }
                View page = developerView(request, response);
                if (page != null) view.setView(page);
            }
        });
    }

    private View developerView(HttpServletRequest request, HttpServletResponse response) {
        if (response.isCommitted()
                || request.getDispatcherType() != DispatcherType.ERROR
                || !(request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String uri)) return null;
        String original = UrlPathHelper.defaultInstance.decodeRequestString(
                request, UrlPathHelper.defaultInstance.removeSemicolonContent(uri));
        if (!original.startsWith(base + "/") && !original.equals(base)) return null;
        if (!localhost.permitsDeveloperPage(request)) return null;
        var peer = new LocalhostGuardRequest(
                request.getMethod(),
                localhost.remoteAddress(request),
                ServletPeerAddress.rawRequest(request).getHeader("Host"),
                request.getHeader("Origin"),
                request.getHeader("Sec-Fetch-Site"),
                request.getScheme());
        Object correlation = request.getAttribute(RequestCorrelationFilter.CORRELATION_ATTRIBUTE);
        String html = pages.render(
                response.getStatus(),
                original.substring(base.length()),
                peer,
                request.getHeader("Sec-Fetch-Dest"),
                request.getHeader("Accept"),
                correlation instanceof CorrelationContext c ? c : CorrelationContext.NONE,
                applicationFailure(request));
        if (html == null) return null;
        return (model, req, res) -> {
            res.setContentType("text/html;charset=UTF-8");
            DeveloperPages.HEADERS.forEach(res::addHeader);
            res.getWriter().write(html);
        };
    }

    private static Throwable applicationFailure(HttpServletRequest request) {
        Object error = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
        if (!(error instanceof Throwable failure)) return null;
        for (int i = 0; i < 8 && failure instanceof ServletException servlet && servlet.getRootCause() != null; i++) {
            failure = servlet.getRootCause();
        }
        return failure;
    }
}
