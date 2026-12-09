package io.github.jdubois.bootui.autoconfigure.web;

import io.github.jdubois.bootui.engine.startup.StartupCheckContext;
import java.time.Duration;
import java.util.function.Predicate;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.util.ClassUtils;

/**
 * The Spring facts the start-up check needs: the time to ready, captured from {@link ApplicationReadyEvent}, and the
 * lazy-initialization, JSP, and Tomcat TLD settings, read from the live environment on each call.
 */
public final class SpringStartupCheckFacts implements ApplicationListener<ApplicationReadyEvent> {

    static final String JASPER_SERVLET = "org.apache.jasper.servlet.JspServlet";

    static final String TOMCAT_FACTORY = "org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory";

    private final ApplicationContext context;
    private final Predicate<String> classPresent;
    private volatile Long startupDurationMs;

    public SpringStartupCheckFacts(ApplicationContext context) {
        this(context, name -> ClassUtils.isPresent(name, context.getClassLoader()));
    }

    SpringStartupCheckFacts(ApplicationContext context, Predicate<String> classPresent) {
        this.context = context;
        this.classPresent = classPresent;
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        // A parent or child context's readiness is not this application's.
        Duration taken = event.getTimeTaken();
        if (event.getApplicationContext() == context && taken != null) {
            startupDurationMs = taken.toMillis();
        }
    }

    public StartupCheckContext context() {
        Binder binder = Binder.get(context.getEnvironment());
        // Only a servlet application context registers the servletContext bean; JSP needs one, and the TLD skip
        // patterns apply to Jasper on embedded Tomcat with JSP registered.
        boolean jsp = context.containsBean("servletContext")
                && classPresent.test(JASPER_SERVLET)
                && embeddedTomcat()
                && binder.bind("server.servlet.jsp.registered", Boolean.class).orElse(true);
        // SpringApplication#setLazyInitialization adds the post-processor without setting the property.
        boolean lazy =
                binder.bind("spring.main.lazy-initialization", Boolean.class).orElse(false)
                        || (context instanceof AbstractApplicationContext application
                                && application.getBeanFactoryPostProcessors().stream()
                                        .anyMatch(LazyInitializationBeanFactoryPostProcessor.class::isInstance));
        return new StartupCheckContext(
                lazy,
                jsp,
                bound(binder, "server.tomcat.servlet.additional-tld-skip-patterns")
                        || bound(binder, "server.tomcat.additional-tld-skip-patterns"),
                startupDurationMs);
    }

    private boolean embeddedTomcat() {
        return classPresent.test(TOMCAT_FACTORY)
                && context.getBeanNamesForType(
                                        ClassUtils.resolveClassName(TOMCAT_FACTORY, context.getClassLoader()),
                                        false,
                                        false)
                                .length
                        > 0;
    }

    private static boolean bound(Binder binder, String name) {
        return binder.bind(name, Bindable.listOf(String.class)).isBound();
    }
}
