package io.github.jdubois.bootui.engine.architecture;

import static io.github.jdubois.bootui.engine.architecture.ArchitectureGeneratedCodeFixtures.compile;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import io.github.jdubois.bootui.core.dto.ArchitectureRuleResultDto;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ARCH-SPRING-033: Legacy Jackson 2 ObjectMapper @Bean does not configure Spring Boot 4's Jackson 3 JsonMapper. */
class LegacyJackson2ObjectMapperBeanRuleTests {

    private static final LegacyJackson2ObjectMapperBeanRule BOOT_4_JACKSON_3 = new LegacyJackson2ObjectMapperBeanRule(
            LegacyJackson2ObjectMapperBeanRule.SPRING_BOOT_4_JACKSON_MARKER::equals);

    private static final LegacyJackson2ObjectMapperBeanRule BOOT_4_WITH_JACKSON_2_OPT_IN =
            new LegacyJackson2ObjectMapperBeanRule(Set.of(
                    LegacyJackson2ObjectMapperBeanRule.SPRING_BOOT_4_JACKSON_MARKER,
                    LegacyJackson2ObjectMapperBeanRule.SPRING_BOOT_4_JACKSON2_MARKER)::contains);

    @TempDir
    Path root;

    @Test
    void legacyJackson2ObjectMapperAndCustomizerBeansAreReportedOnSpringBoot4() throws IOException {
        JavaClasses classes =
                compileJacksonFixtures("orphaned", Map.of("src/main/java/sample/JacksonConfig.java", """
                package sample;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import com.fasterxml.jackson.databind.json.JsonMapper;
                import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                public class JacksonConfig {
                    @Bean
                    public ObjectMapper objectMapper() {
                        return new ObjectMapper();
                    }

                    @Bean
                    public JsonMapper legacyJsonMapper() {
                        return new JsonMapper();
                    }

                    @Bean
                    public Jackson2ObjectMapperBuilderCustomizer legacyCustomizer() {
                        return builder -> {};
                    }

                    @Bean
                    public org.springframework.boot.jackson2.autoconfigure.Jackson2ObjectMapperBuilderCustomizer
                            boot4UnoptedCustomizer() {
                        return builder -> {};
                    }
                }
                """));

        ArchitectureRuleResultDto result = evaluate(ArchitecturePlatform.SPRING, BOOT_4_JACKSON_3, classes);

        assertThat(result.id()).isEqualTo("ARCH-SPRING-033");
        assertThat(result.severity()).isEqualTo("MEDIUM");
        assertThat(result.status()).isEqualTo(ArchitectureRuleSupport.VIOLATION);
        assertThat(result.violationCount()).isEqualTo(4);
        assertThat(result.sampleViolations())
                .anySatisfy(sample -> assertThat(sample)
                        .contains("objectMapper()")
                        .contains("tools.jackson.databind.json.JsonMapper"))
                .anySatisfy(sample -> assertThat(sample).contains("legacyJsonMapper()"))
                .anySatisfy(sample -> assertThat(sample).contains("legacyCustomizer()"))
                .anySatisfy(sample -> assertThat(sample).contains("boot4UnoptedCustomizer()"));
    }

    @Test
    void springBoot4Jackson3JsonMapperAndCustomizerPass() throws IOException {
        JavaClasses classes =
                compileJacksonFixtures("jackson3", Map.of("src/main/java/sample/Jackson3Config.java", """
                package sample;
                import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import tools.jackson.databind.json.JsonMapper;

                @Configuration
                public class Jackson3Config {
                    @Bean
                    public JsonMapper jsonMapper() {
                        return new JsonMapper();
                    }

                    @Bean
                    public JsonMapperBuilderCustomizer jsonCustomizer() {
                        return builder -> {};
                    }
                }
                """));

        ArchitectureRuleResultDto result = evaluate(ArchitecturePlatform.SPRING, BOOT_4_JACKSON_3, classes);

        assertThat(result.status()).isEqualTo(ArchitectureRuleSupport.PASS);
    }

    @Test
    void intentionalDualMapperAndDeprecatedTransitionalBeansPass() throws IOException {
        JavaClasses dualMapper =
                compileJacksonFixtures("dual", Map.of("src/main/java/sample/DualMapperConfig.java", """
                package sample;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;
                import tools.jackson.databind.json.JsonMapper;

                @Configuration
                public class DualMapperConfig {
                    @Bean
                    public JsonMapper primaryJsonMapper() {
                        return new JsonMapper();
                    }

                    @Bean
                    public ObjectMapper legacySdkObjectMapper() {
                        return new ObjectMapper();
                    }
                }
                """));
        assertThat(evaluate(ArchitecturePlatform.SPRING, BOOT_4_JACKSON_3, dualMapper)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.PASS);

        JavaClasses deprecatedMapper =
                compileJacksonFixtures("deprecated", Map.of("src/main/java/sample/DeprecatedJacksonConfig.java", """
                        package sample;
                        import com.fasterxml.jackson.databind.ObjectMapper;
                        import com.fasterxml.jackson.dataformat.xml.XmlMapper;
                        import org.springframework.context.annotation.Bean;
                        import org.springframework.context.annotation.Configuration;

                        @Configuration
                        public class DeprecatedJacksonConfig {
                            @Bean
                            @Deprecated
                            public ObjectMapper transitionalObjectMapper() {
                                return new ObjectMapper();
                            }

                            @Bean
                            public XmlMapper xmlMapper() {
                                return new XmlMapper();
                            }
                        }
                        """));
        assertThat(evaluate(ArchitecturePlatform.SPRING, BOOT_4_JACKSON_3, deprecatedMapper)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.PASS);
    }

    @Test
    void explicitJackson2AutoConfigOrHttpConverterOptInPassesExceptRemovedBoot3Customizer() throws IOException {
        JavaClasses boot4Jackson2Config =
                compileJacksonFixtures("optin", Map.of("src/main/java/sample/OptedInJackson2Config.java", """
                        package sample;
                        import com.fasterxml.jackson.databind.ObjectMapper;
                        import org.springframework.boot.jackson2.autoconfigure.Jackson2ObjectMapperBuilderCustomizer;
                        import org.springframework.context.annotation.Bean;
                        import org.springframework.context.annotation.Configuration;

                        @Configuration
                        public class OptedInJackson2Config {
                            @Bean
                            public ObjectMapper objectMapper() {
                                return new ObjectMapper();
                            }

                            @Bean
                            public Jackson2ObjectMapperBuilderCustomizer jackson2Customizer() {
                                return builder -> {};
                            }
                        }
                        """));
        assertThat(evaluate(ArchitecturePlatform.SPRING, BOOT_4_WITH_JACKSON_2_OPT_IN, boot4Jackson2Config)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.PASS);

        JavaClasses converterWired =
                compileJacksonFixtures("converter", Map.of("src/main/java/sample/ConverterJackson2Config.java", """
                        package sample;
                        import com.fasterxml.jackson.databind.ObjectMapper;
                        import org.springframework.context.annotation.Bean;
                        import org.springframework.context.annotation.Configuration;
                        import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

                        @Configuration
                        public class ConverterJackson2Config {
                            @Bean
                            public ObjectMapper objectMapper() {
                                return new ObjectMapper();
                            }

                            @Bean
                            public MappingJackson2HttpMessageConverter jackson2Converter(ObjectMapper mapper) {
                                return new MappingJackson2HttpMessageConverter(mapper);
                            }
                        }
                        """));
        assertThat(evaluate(ArchitecturePlatform.SPRING, BOOT_4_JACKSON_3, converterWired)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.PASS);
    }

    @Test
    void ruleIsSkippedOnQuarkusAndWhenSpringBoot4JacksonModuleIsAbsent() throws IOException {
        JavaClasses classes = compileJacksonFixtures("skipped", Map.of("src/main/java/sample/SimpleConfig.java", """
                package sample;
                import com.fasterxml.jackson.databind.ObjectMapper;
                import org.springframework.context.annotation.Bean;
                import org.springframework.context.annotation.Configuration;

                @Configuration
                public class SimpleConfig {
                    @Bean
                    public ObjectMapper objectMapper() {
                        return new ObjectMapper();
                    }
                }
                """));

        assertThat(evaluate(ArchitecturePlatform.QUARKUS, BOOT_4_JACKSON_3, classes)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.SKIPPED);
        assertThat(evaluate(
                                ArchitecturePlatform.SPRING,
                                new LegacyJackson2ObjectMapperBeanRule(ignored -> false),
                                classes)
                        .status())
                .isEqualTo(ArchitectureRuleSupport.SKIPPED);
        // Default classpath probe evaluates only when spring-boot-jackson is on the runtime classpath.
        boolean markerPresent = isPresentOnClasspath(LegacyJackson2ObjectMapperBeanRule.SPRING_BOOT_4_JACKSON_MARKER);
        assertThat(evaluate(ArchitecturePlatform.SPRING, new LegacyJackson2ObjectMapperBeanRule(), classes)
                        .status())
                .isEqualTo(markerPresent ? ArchitectureRuleSupport.VIOLATION : ArchitectureRuleSupport.SKIPPED);
    }

    private static boolean isPresentOnClasspath(String className) {
        for (ClassLoader loader : new ClassLoader[] {
            LegacyJackson2ObjectMapperBeanRuleTests.class.getClassLoader(),
            Thread.currentThread().getContextClassLoader()
        }) {
            if (loader == null) continue;
            try {
                Class.forName(className, false, loader);
                return true;
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Not on this loader.
            }
        }
        return false;
    }

    private static ArchitectureRuleResultDto evaluate(
            ArchitecturePlatform platform, ArchitectureRule rule, JavaClasses classes) {
        return rule.evaluate(new ArchitectureContext(classes, List.of("sample"), platform));
    }

    private JavaClasses compileJacksonFixtures(String folder, Map<String, String> appSources) throws IOException {
        Map<String, String> all = new LinkedHashMap<>(jacksonStubs());
        all.putAll(appSources);
        return compile(root.resolve(folder), "target/classes", all)
                .that(DescribedPredicate.describe(
                        "application sample package",
                        type -> type.getPackageName().startsWith("sample")));
    }

    private static Map<String, String> jacksonStubs() {
        return Map.ofEntries(
                Map.entry(
                        "src/main/java/com/fasterxml/jackson/databind/ObjectMapper.java",
                        "package com.fasterxml.jackson.databind; public class ObjectMapper {}"),
                Map.entry(
                        "src/main/java/com/fasterxml/jackson/databind/json/JsonMapper.java",
                        "package com.fasterxml.jackson.databind.json;"
                                + " public class JsonMapper extends com.fasterxml.jackson.databind.ObjectMapper {}"),
                Map.entry(
                        "src/main/java/com/fasterxml/jackson/dataformat/xml/XmlMapper.java",
                        "package com.fasterxml.jackson.dataformat.xml;"
                                + " public class XmlMapper extends com.fasterxml.jackson.databind.ObjectMapper {}"),
                Map.entry(
                        "src/main/java/org/springframework/http/converter/json/MappingJackson2HttpMessageConverter.java",
                        "package org.springframework.http.converter.json;"
                                + " public class MappingJackson2HttpMessageConverter {"
                                + " public MappingJackson2HttpMessageConverter("
                                + "com.fasterxml.jackson.databind.ObjectMapper mapper) {} }"),
                Map.entry(
                        "src/main/java/org/springframework/boot/autoconfigure/jackson/Jackson2ObjectMapperBuilderCustomizer.java",
                        "package org.springframework.boot.autoconfigure.jackson;"
                                + " public interface Jackson2ObjectMapperBuilderCustomizer {"
                                + " void customize(Object builder); }"),
                Map.entry(
                        "src/main/java/org/springframework/boot/jackson2/autoconfigure/Jackson2ObjectMapperBuilderCustomizer.java",
                        "package org.springframework.boot.jackson2.autoconfigure;"
                                + " public interface Jackson2ObjectMapperBuilderCustomizer {"
                                + " void customize(Object builder); }"),
                Map.entry(
                        "src/main/java/org/springframework/boot/jackson2/autoconfigure/Jackson2AutoConfiguration.java",
                        "package org.springframework.boot.jackson2.autoconfigure;"
                                + " public class Jackson2AutoConfiguration {}"),
                Map.entry(
                        "src/main/java/tools/jackson/databind/ObjectMapper.java",
                        "package tools.jackson.databind; public class ObjectMapper {}"),
                Map.entry(
                        "src/main/java/tools/jackson/databind/json/JsonMapper.java",
                        "package tools.jackson.databind.json;"
                                + " public class JsonMapper extends tools.jackson.databind.ObjectMapper {}"),
                Map.entry(
                        "src/main/java/org/springframework/boot/jackson/autoconfigure/JsonMapperBuilderCustomizer.java",
                        "package org.springframework.boot.jackson.autoconfigure;"
                                + " public interface JsonMapperBuilderCustomizer {"
                                + " void customize(Object builder); }"));
    }
}
