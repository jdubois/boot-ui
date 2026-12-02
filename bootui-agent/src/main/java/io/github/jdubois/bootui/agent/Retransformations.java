package io.github.jdubois.bootui.agent;

import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.agent.builder.ResettableClassFileTransformer;

/**
 * Every retransformation of the agent, one at a time. Each sensor retransforms on its own worker, so a release that
 * ends a method probe while the claim's sensors restore their classes would retransform one class from several threads
 * at once. HotSpot can then parse class-file bytes that the other retransformation has just replaced, and rejects the
 * class with a {@code ClassFormatError} (an incompatible magic value): the class keeps its advice and the removal
 * fails.
 *
 * <p>Only these callers take the lock, never a transformer: the JVM also runs transformers on a thread that defines a
 * class, which must never wait for a retransformation. The callers are the sensors' workers, which hold no sensor
 * monitor while they wait.
 */
final class Retransformations {

    private static final Object LOCK = new Object();

    private Retransformations() {}

    /** Installs {@code builder}, retransforming the loaded classes it matches. */
    static ResettableClassFileTransformer install(AgentBuilder builder, Instrumentation instrumentation) {
        synchronized (LOCK) {
            return builder.installOn(instrumentation);
        }
    }

    /**
     * Removes {@code transformer} and restores its classes, in batches of 64 split on failure, telling {@code
     * listeners} of every batch: whether every class was restored.
     */
    static boolean restore(
            ResettableClassFileTransformer transformer,
            Instrumentation instrumentation,
            AgentBuilder.RedefinitionStrategy.Listener... listeners) {
        List<AgentBuilder.RedefinitionStrategy.Listener> all =
                new ArrayList<AgentBuilder.RedefinitionStrategy.Listener>();
        all.add(AgentBuilder.RedefinitionStrategy.Listener.BatchReallocator.splitting());
        all.addAll(Arrays.asList(listeners));
        synchronized (LOCK) {
            return transformer.reset(
                    instrumentation,
                    AgentBuilder.RedefinitionStrategy.RETRANSFORMATION,
                    AgentBuilder.RedefinitionStrategy.BatchAllocator.ForFixedSize.ofSize(64),
                    new AgentBuilder.RedefinitionStrategy.Listener.Compound(all));
        }
    }

    /** Removes {@code transformer} without retransforming anything: its classes keep their advice. */
    static boolean deregister(ResettableClassFileTransformer transformer, Instrumentation instrumentation) {
        return transformer.reset(instrumentation, AgentBuilder.RedefinitionStrategy.DISABLED);
    }

    /** Retransforms {@code classes} in one call. */
    static void retransform(Instrumentation instrumentation, Class<?>... classes) throws UnmodifiableClassException {
        synchronized (LOCK) {
            instrumentation.retransformClasses(classes);
        }
    }
}
