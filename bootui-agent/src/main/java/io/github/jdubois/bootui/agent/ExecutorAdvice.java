package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.bridge.TaskPropagation;

/**
 * Direct helpers retained for unit-level executor propagation boundary tests ({@code ExecutorAdviceTests}).
 */
final class ExecutorAdvice {

    private ExecutorAdvice() {}

    static final class ForkJoinRoot {

        static boolean enter(Object pool, Object task) {
            return TaskPropagation.forkJoinRoot(pool, task);
        }

        static void exit(boolean keyed, Object task, Throwable thrown) {
            TaskPropagation.forkJoinDone(keyed, task, thrown);
        }
    }

    static final class ThreadPerTask {

        static boolean enter(Object task) {
            return TaskPropagation.submitted(task, TaskPropagation.KEY_THREAD_PER_TASK);
        }

        static void exit(boolean keyed, Object task, Throwable thrown) {
            TaskPropagation.threadPerTaskDone(keyed, task, thrown);
        }
    }
}
