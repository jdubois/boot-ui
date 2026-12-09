package io.github.jdubois.bootui.autoconfigure.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jdubois.bootui.engine.startup.StartupCheckContext;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;

class SpringStartupCheckFactsTests {

    @Test
    void readsTheLiveSettingsAndTheTimeToReadyOfItsOwnContext() {
        GenericApplicationContext context = context(Map.of(
                "spring.main.lazy-initialization", "true",
                "server.tomcat.additional-tld-skip-patterns[0]", "lib-*.jar"));
        SpringStartupCheckFacts facts = new SpringStartupCheckFacts(context);

        assertThat(facts.context()).isEqualTo(new StartupCheckContext(true, false, true, null));

        facts.onApplicationEvent(ready(context(Map.of()), Duration.ofMillis(99)));
        assertThat(facts.context().startupDurationMs())
                .as("another context's readiness")
                .isNull();

        facts.onApplicationEvent(ready(context, Duration.ofMillis(1234)));
        assertThat(facts.context().startupDurationMs()).isEqualTo(1234L);
    }

    @Test
    void unsetSettingsAreFalseAndANonServletContextHasNoJspEngine() {
        assertThat(new SpringStartupCheckFacts(context(Map.of())).context())
                .isEqualTo(new StartupCheckContext(false, false, false, null));
    }

    @Test
    void theSpringBoot42TldPropertyCountsAsConfigured() {
        assertThat(new SpringStartupCheckFacts(
                                context(Map.of("server.tomcat.servlet.additional-tld-skip-patterns[0]", "lib-*.jar")))
                        .context()
                        .tldSkipPatternsConfigured())
                .isTrue();
    }

    @Test
    void lazyInitializationSetInCodeIsReported() {
        GenericApplicationContext context = context(Map.of());
        context.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor());

        assertThat(new SpringStartupCheckFacts(context).context().lazyInitialization())
                .isTrue();
    }

    @Test
    void theTldScanAppliesOnlyToJspOnEmbeddedTomcat() {
        assertThat(jsp(context(Map.of()), true)).as("embedded Tomcat with JSP").isTrue();
        assertThat(jsp(context(Map.of("server.servlet.jsp.registered", "false")), true))
                .as("JSP switched off")
                .isFalse();
        assertThat(jsp(context(Map.of()), false)).as("another web server").isFalse();
    }

    private static boolean jsp(GenericApplicationContext context, boolean embeddedTomcat) {
        context.registerBean("servletContext", Object.class, Object::new);
        if (embeddedTomcat) {
            context.registerBean(TomcatServletWebServerFactory.class, () -> new TomcatServletWebServerFactory());
        }
        context.refresh();
        return Boolean.TRUE.equals(
                new SpringStartupCheckFacts(context, name -> true).context().jspEngine());
    }

    private static GenericApplicationContext context(Map<String, Object> properties) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
        return context;
    }

    private static ApplicationReadyEvent ready(GenericApplicationContext context, Duration taken) {
        return new ApplicationReadyEvent(new SpringApplication(), new String[0], context, taken);
    }
}
