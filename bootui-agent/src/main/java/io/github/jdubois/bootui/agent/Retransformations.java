package io.github.jdubois.bootui.agent;

import java.lang.instrument.Instrumentation;
import java.lang.instrument.UnmodifiableClassException;
import java.util.List;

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
    static AgentTransformer install(AgentTransformer.Builder builder, Instrumentation instrumentation) {
        AgentTransformer transformer = builder.make();
        synchronized (LOCK) {
            return transformer.installOn(instrumentation);
        }
    }

    /**
     * Removes {@code transformer} and restores its classes, in batches of 64 split on failure, telling {@code
     * listeners} of every single-class failure: whether the transformer was removed.
     */
    static boolean restore(
            AgentTransformer transformer,
            Instrumentation instrumentation,
            AgentTransformer.RedefinitionListener... listeners) {
        synchronized (LOCK) {
            return transformer.reset(instrumentation, true, listeners);
        }
    }

    /** Removes {@code transformer} without retransforming anything: its classes keep their advice. */
    static boolean deregister(AgentTransformer transformer, Instrumentation instrumentation) {
        return transformer.reset(instrumentation, false);
    }

    /** Retransforms {@code classes} in one call. */
    static void retransform(Instrumentation instrumentation, Class<?>... classes) throws UnmodifiableClassException {
        synchronized (LOCK) {
            instrumentation.retransformClasses(classes);
        }
    }

    /** Retransforms {@code classes} in batches of {@link AgentTransformer#BATCH_SIZE}, splitting failed batches. */
    static void retransformBatches(
            Instrumentation instrumentation,
            List<Class<?>> classes,
            List<AgentTransformer.RedefinitionListener> listeners) {
        synchronized (LOCK) {
            for (int from = 0; from < classes.size(); from += AgentTransformer.BATCH_SIZE) {
                retransformBatchLocked(
                        instrumentation,
                        classes.subList(from, Math.min(classes.size(), from + AgentTransformer.BATCH_SIZE)),
                        listeners);
            }
        }
    }

    private static void retransformBatchLocked(
            Instrumentation instrumentation,
            List<Class<?>> batch,
            List<AgentTransformer.RedefinitionListener> listeners) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            instrumentation.retransformClasses(batch.toArray(new Class<?>[0]));
        } catch (Throwable error) {
            if (batch.size() == 1) {
                Class<?> failed = batch.get(0);
                for (AgentTransformer.RedefinitionListener listener : listeners) {
                    listener.onSingleClassError(failed, error);
                }
                return;
            }
            int mid = batch.size() / 2;
            retransformBatchLocked(instrumentation, batch.subList(0, mid), listeners);
            retransformBatchLocked(instrumentation, batch.subList(mid, batch.size()), listeners);
        }
    }
}
