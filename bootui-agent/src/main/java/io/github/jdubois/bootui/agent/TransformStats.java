package io.github.jdubois.bootui.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * One transformer's ASM configuration and counters (PLAN-v2 D32): retransformation in batches of 64 split down to one
 * class on failure, and listeners naming every class still failing.
 */
final class TransformStats {

    private static final int FAILURES = 20;

    private final AtomicInteger transformed = new AtomicInteger();
    private final AtomicInteger retransformed = new AtomicInteger();
    private final AtomicInteger failed = new AtomicInteger();
    private final AtomicInteger skipped = new AtomicInteger();
    private final AtomicInteger fallbacks = new AtomicInteger();
    private final AtomicLong retransformNanos = new AtomicLong();
    private final List<String> failures = Collections.synchronizedList(new ArrayList<String>());
    private final List<String> fallbackTypes = Collections.synchronizedList(new ArrayList<String>());
    private final Set<String> transformedTypes = ConcurrentHashMap.newKeySet();

    AgentTransformer.Builder newBuilder() {
        return newBuilder(null);
    }

    AgentTransformer.Builder newBuilder(AgentTransformer.RedefinitionListener redefinitions) {
        warmTransformation();
        return configureOnly(redefinitions);
    }

    private AgentTransformer.Builder configureOnly(AgentTransformer.RedefinitionListener redefinitions) {
        AgentTransformer.Builder builder =
                new AgentTransformer.Builder(this).redefinitionListener(redefinitionFailures());
        if (redefinitions != null) {
            builder.redefinitionListener(redefinitions);
        }
        return builder;
    }

    private static boolean transformationWarmed;

    /** Whether the warm-up's advice was applied, which {@link #warmTransformation()} never reports otherwise. */
    private static volatile boolean transformationWarmedUp;

    static boolean transformationWarmedUp() {
        return transformationWarmedUp;
    }

    /**
     * Defines, once, the relocated ASM and weaving classes a transformation loads on first use, before any BootUI
     * transformer is registered, preventing classloader lock inversion beside the OpenTelemetry agent.
     */
    static synchronized void warmTransformation() {
        if (transformationWarmed) {
            return;
        }
        if (TransformStats.class.getClassLoader() instanceof AgentClassLoader loader) {
            loader.define("io.github.jdubois.bootui.agent.shaded.asm.");
            loader.define("io.github.jdubois.bootui.agent.AgentTransformer");
            loader.define("io.github.jdubois.bootui.agent.AgentWeaving");
        }
        transformationWarmed = true;
        try {
            ClassWriter cw = new ClassWriter(0);
            cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "bootui/warm/Up", null, "java/lang/Object", null);
            MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "up", "(I)I", null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ILOAD, 1);
            mv.visitInsn(Opcodes.IRETURN);
            mv.visitMaxs(1, 2);
            mv.visitEnd();
            cw.visitEnd();
            byte[] bytes = cw.toByteArray();

            AgentWeaving.ClassStep step = AgentWeaving.onMethods(
                    m -> "up".equals(m.name()),
                    AgentWeaving.around(
                            new AgentWeaving.BridgeCall(
                                    "io/github/jdubois/bootui/agent/bridge/CodePaths",
                                    "enter",
                                    "(I)I",
                                    AgentWeaving.Arg.intConst(0)),
                            new AgentWeaving.BridgeCall(
                                    "io/github/jdubois/bootui/agent/bridge/CodePaths",
                                    "exit",
                                    "(I)V",
                                    AgentWeaving.Arg.ENTER_TOKEN)));
            AgentTransformer warm = new TransformStats()
                    .configureOnly(null)
                    .type((meta, loader, module, redefined, domain) -> "bootui.warm.Up".equals(meta.binaryName))
                    .transform((meta, loader, module, domain, writer) -> step.apply(meta, writer))
                    .make();
            transformationWarmedUp =
                    warm.transform(TransformStats.class.getClassLoader(), "bootui/warm/Up", null, null, bytes) != null;
        } catch (Throwable ignored) {
            // Only a warm-up: the first real class pays for what it did not do.
        }
    }

    AgentTransformer.RedefinitionListener redefinitionFailures() {
        return (type, error) -> skipped(type.getName(), error);
    }

    void recordTransformed(String binaryName, boolean loaded) {
        transformed.incrementAndGet();
        transformedTypes.add(binaryName);
        if (loaded) {
            retransformed.incrementAndGet();
        }
    }

    void recordError(String binaryName, Throwable error) {
        failed.incrementAndGet();
        failure(binaryName + ": " + error);
    }

    void skipped(String type, Throwable error) {
        skipped.incrementAndGet();
        failure(type + ": " + error);
    }

    void failure(String text) {
        synchronized (failures) {
            if (failures.size() < FAILURES) {
                failures.add(text);
            }
        }
    }

    /** Adds a measured interval spent retransforming: installing, refining, or restoring the transformer. */
    void retransformedFor(long nanos) {
        retransformNanos.addAndGet(Math.max(0L, nanos));
    }

    boolean transformed(String type) {
        return transformedTypes.contains(type);
    }

    boolean transformedAnyStartingWith(String prefix) {
        for (String type : transformedTypes) {
            if (type.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    void putInto(Map<String, Object> map) {
        map.put("transformed", Integer.valueOf(transformed.get()));
        map.put("retransformed", Integer.valueOf(retransformed.get()));
        map.put("failed", Integer.valueOf(failed.get()));
        map.put("skipped", Integer.valueOf(skipped.get()));
        map.put("poolFallbacks", Integer.valueOf(fallbacks.get()));
        map.put("retransformMillis", Long.valueOf(retransformNanos.get() / 1_000_000L));
        synchronized (failures) {
            map.put("failures", new ArrayList<String>(failures));
        }
        synchronized (fallbackTypes) {
            map.put("fallbackTypes", new ArrayList<String>(fallbackTypes));
        }
    }
}
