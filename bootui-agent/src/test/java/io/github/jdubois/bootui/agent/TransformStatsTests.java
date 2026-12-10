package io.github.jdubois.bootui.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.instrument.ClassFileTransformer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.bytebuddy.ByteBuddy;
import org.junit.jupiter.api.Test;

class TransformStatsTests {

    @Test
    void configuringATransformerFirstDefinesWhatTheFirstTransformationLoads() {
        new TransformStats().newBuilder();

        assertThat(TransformStats.transformationWarmedUp())
                .as("the throwaway transformer applied its advice to a generated class")
                .isTrue();
    }

    @Test
    void ignoresUnrelatedClassesBeforeParsingTheirBytes() throws Exception {
        TransformStats stats = new TransformStats();
        AtomicBoolean ignored = new AtomicBoolean();
        ClassFileTransformer transformer = stats.newBuilder()
                .ignoreByName(name -> {
                    ignored.set(true);
                    return name.startsWith("unrelated.");
                })
                .make();

        assertThat(transformer.transform(getClass().getClassLoader(), "unrelated/Unparsed", null, null, new byte[] {0}))
                .isNull();
        assertThat(ignored).isTrue();
        Map<String, Object> status = new LinkedHashMap<>();
        stats.putInto(status);
        assertThat(status).containsEntry("failed", 0).containsEntry("transformed", 0);
    }

    @Test
    void stillTransformsMatchedClasses() throws Exception {
        TransformStats stats = new TransformStats();
        byte[] bytes = new ByteBuddy()
                .subclass(Object.class)
                .name("matched.Application")
                .make()
                .getBytes();
        AgentWeaving.ClassStep step = AgentWeaving.onMethods(
                AgentTransformer.MethodHeader::isConstructor, AgentWeaving.diagnosticProbe(false));
        ClassFileTransformer transformer = stats.newBuilder()
                .type((meta, loader, module, redefined, domain) -> "matched.Application".equals(meta.binaryName))
                .transform((meta, loader, module, domain, writer) -> step.apply(meta, writer))
                .make();

        assertThat(transformer.transform(getClass().getClassLoader(), "matched/Application", null, null, bytes))
                .isNotNull();
        Map<String, Object> status = new LinkedHashMap<>();
        stats.putInto(status);
        assertThat(status).containsEntry("failed", 0).containsEntry("transformed", 1);
    }
}
