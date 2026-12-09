package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.TaskPropagation;
import java.lang.instrument.Instrumentation;
import java.security.PrivilegedAction;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * The {@code executors} sensor (PLAN-v2 M5-2, D32): identity-preserving propagation of BootUI's context through the JDK's
 * executors. It installs one transformer on the JDK executor types only, runs a behavioral self-test on private pools,
 * and reports each hook: whether its type exists on this JDK, whether it was transformed, and what the self-test saw. A
 * self-test failure of a core hook disables propagation for the claim, and the next claim tests again.
 */
final class ExecutorSensor {

    static final String TPE = "java.util.concurrent.ThreadPoolExecutor";
    static final String STPE = "java.util.concurrent.ScheduledThreadPoolExecutor";
    static final String FJP = "java.util.concurrent.ForkJoinPool";
    static final String FJT = "java.util.concurrent.ForkJoinTask";
    static final String RUNNABLE_EXECUTE_ACTION = "java.util.concurrent.ForkJoinTask$RunnableExecuteAction";
    static final String ADAPTED = "java.util.concurrent.ForkJoinTask$Adapted";
    static final String DELAYED = "java.util.concurrent.DelayScheduler$ScheduledForkJoinTask";
    static final String THREAD_PER_TASK = "java.util.concurrent.CompletableFuture$ThreadPerTaskExecutor";
    static final String ASYNC_SUPPLY = "java.util.concurrent.CompletableFuture$AsyncSupply";
    static final String ASYNC_RUN = "java.util.concurrent.CompletableFuture$AsyncRun";
    static final String FUTURE_TASK = "java.util.concurrent.FutureTask";
    static final String COMPLETABLE_FUTURE = "java.util.concurrent.CompletableFuture";

    /**
     * Every hook: its id, the type it transforms, and whether it keys or applies. Each distinct key or apply path has its
     * own row and its own self-test counter, so one path's evidence never vouches for a sibling's.
     */
    static final String[][] HOOKS = {
        {"ThreadPoolExecutor.addWorker", TPE, "key"},
        {"ThreadPoolExecutor.queue", TPE, "key"},
        {"ScheduledThreadPoolExecutor", STPE, "key"},
        {"ForkJoinPool", FJP, "key"},
        {"ForkJoinTask adapters", RUNNABLE_EXECUTE_ACTION, "key"},
        {"ForkJoinTask.fork", FJT, "key"},
        {"DelayScheduler", DELAYED, "key"},
        {"CompletableFuture.ThreadPerTaskExecutor", THREAD_PER_TASK, "key"},
        {"ThreadPoolExecutor.runWorker", TPE, "apply"},
        {"ForkJoinTask.doExec", FJT, "apply"},
        {"CompletableFuture.AsyncSupply", ASYNC_SUPPLY, "apply"},
        {"CompletableFuture.AsyncRun", ASYNC_RUN, "apply"}
    };

    /** The hooks every supported JDK has: a self-test failure of one of them disables propagation. */
    static final String[] CORE = {
        "ThreadPoolExecutor.addWorker",
        "ThreadPoolExecutor.queue",
        "ThreadPoolExecutor.runWorker",
        "ForkJoinTask.doExec"
    };

    private final Instrumentation instrumentation;
    private final boolean privileged;
    /** Hooks left out of the transformer: only ever non-empty in BootUI's own mutation tests. */
    private final Set<String> omitted;

    private final TransformStats stats = new TransformStats();
    private volatile AgentTransformer transformer;
    private volatile String state = "off";
    private volatile long installMillis = -1;
    private volatile long selfTestMillis = -1;
    private volatile Map<String, String> selfTest = new LinkedHashMap<String, String>();
    private volatile boolean selfTestPassed;
    private volatile String selfTestError;
    private volatile Map<String, String> selfTestSteps = new LinkedHashMap<String, String>();
    private Thread worker;
    private long pendingGeneration = -1L;
    private boolean releasing;

    ExecutorSensor(Instrumentation instrumentation, boolean privileged) {
        this(instrumentation, privileged, Collections.<String>emptySet());
    }

    ExecutorSensor(Instrumentation instrumentation, boolean privileged, Set<String> omitted) {
        this.instrumentation = instrumentation;
        this.privileged = privileged;
        this.omitted = omitted;
    }

    /** Installs the sensor once, then self-tests it, off the claiming thread; later claims test again after a failure. */
    synchronized void claimed(long generation) {
        if (!releasing && transformer != null && selfTestPassed) {
            pendingGeneration = -1L;
            return;
        }
        pendingGeneration = generation;
        if (worker == null) {
            worker = AgentThreads.newThread("bootui-agent-executors", new Worker(), privileged);
            worker.start();
        }
    }

    /** Removes the transformer and restores every executor class, off the caller's thread. */
    synchronized void release() {
        pendingGeneration = -2L;
        if (worker == null) {
            worker = AgentThreads.newThread("bootui-agent-executors", new Worker(), privileged);
            worker.start();
        }
    }

    Map<String, Object> status() {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("id", TaskPropagation.SENSOR);
        map.put("state", state);
        map.put("durationMillis", Long.valueOf(durationMillis(installMillis, selfTestMillis)));
        map.put("installMillis", Long.valueOf(installMillis));
        map.put("selfTestMillis", Long.valueOf(selfTestMillis));
        map.put("selfTestPassed", Boolean.valueOf(selfTestPassed));
        map.put("selfTestError", selfTestError);
        map.put("selfTestSteps", new LinkedHashMap<String, String>(selfTestSteps));
        List<Object> hooks = new ArrayList<Object>();
        Map<String, String> results = selfTest;
        for (String[] hook : HOOKS) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", hook[0]);
            row.put("kind", hook[2]);
            row.put("type", hook[1]);
            row.put("present", Boolean.valueOf(present(hook[1])));
            boolean transformed = RUNNABLE_EXECUTE_ACTION.equals(hook[1])
                    ? stats.transformed(hook[1]) || stats.transformedAnyStartingWith(ADAPTED)
                    : stats.transformed(hook[1]);
            row.put("transformed", Boolean.valueOf(transformed));
            row.put("selfTest", results.getOrDefault(hook[0], "not-run"));
            hooks.add(row);
        }
        map.put("hooks", hooks);
        stats.putInto(map);
        return map;
    }

    private synchronized long nextJob() {
        long job = pendingGeneration;
        pendingGeneration = -1L;
        releasing = job == -2L;
        if (job == -1L) {
            worker = null;
        }
        return job;
    }

    final class Worker implements Runnable {

        @Override
        public void run() {
            long job;
            while ((job = nextJob()) != -1L) {
                try {
                    if (job == -2L) {
                        reset();
                    } else {
                        if (transformer == null) {
                            install();
                        }
                        selfTest(job);
                    }
                } catch (Throwable ex) {
                    selfTestPassed = false;
                    unverifyAsync();
                    if (job >= 0L) {
                        selfTestError = "executor sensor error: " + ex;
                        TaskPropagation.disable(job, selfTestError);
                    }
                    state = "failed";
                    stats.failure("executors: " + ex);
                    AgentBridge.message("the BootUI agent could not install its executors sensor: " + ex);
                }
            }
        }
    }

    /** Until a class's own hook passes the next self-test, the pool hooks apply its async tasks. */
    static void unverifyAsync() {
        TaskPropagation.asyncApplies(TaskPropagation.APPLY_ASYNC_SUPPLY, false);
        TaskPropagation.asyncApplies(TaskPropagation.APPLY_ASYNC_RUN, false);
    }

    void install() {
        unverifyAsync();
        long started = System.nanoTime();
        state = "installing";
        InstallAction action = new InstallAction();
        selfTestMillis = -1;
        try {
            transformer = privileged ? (AgentTransformer) AgentThreads.privileged(action) : action.run();
        } finally {
            long elapsed = System.nanoTime() - started;
            stats.retransformedFor(elapsed);
            installMillis = elapsed / 1_000_000L;
        }
        state = "testing";
    }

    void reset() {
        AgentTransformer installed = transformer;
        transformer = null;
        selfTestPassed = false;
        unverifyAsync();
        if (installed == null) {
            return;
        }
        long started = System.nanoTime();
        boolean restored;
        try {
            restored = Retransformations.restore(installed, instrumentation, stats.redefinitionFailures());
        } finally {
            stats.retransformedFor(System.nanoTime() - started);
        }
        state = restored ? "released" : "release-failed";
    }

    final class InstallAction implements PrivilegedAction<AgentTransformer> {

        @Override
        public AgentTransformer run() {
            return Retransformations.install(builder(), instrumentation);
        }
    }

    private AgentTransformer.Builder builder() {
        String bridge = "io/github/jdubois/bootui/agent/bridge/TaskPropagation";
        AgentWeaving.MethodStep bodyCompleted = AgentWeaving.entryOnly(
                new AgentWeaving.BridgeCall(bridge, "bodyCompleted", "(Ljava/lang/Object;)V", AgentWeaving.Arg.THIS));

        Visit tpeVisit = new Visit(omitted)
                .and(
                        "ThreadPoolExecutor.addWorker",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "addWorker".equals(m.name())
                                        && Type.getArgumentTypes(m.descriptor()).length == 2,
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "workerOffered",
                                                "(Ljava/lang/Object;)I",
                                                AgentWeaving.Arg.arg(0)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "workerAdded",
                                                "(ILjava/lang/Object;Z)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.arg(0),
                                                AgentWeaving.Arg.RETURN_VALUE))))
                .and(
                        null,
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "remove".equals(m.name())
                                        && "(Ljava/lang/Runnable;)Z".equals(m.descriptor()),
                                AgentWeaving.normalExitOnly(new AgentWeaving.BridgeCall(
                                        bridge,
                                        "removed",
                                        "(ZLjava/lang/Object;)V",
                                        AgentWeaving.Arg.RETURN_VALUE,
                                        AgentWeaving.Arg.arg(0)))))
                .and(
                        "ThreadPoolExecutor.queue",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "execute".equals(m.name())
                                        && "(Ljava/lang/Runnable;)V".equals(m.descriptor()),
                                AgentWeaving.callSiteReplace(
                                        "java/util/concurrent/BlockingQueue",
                                        "offer",
                                        "(Ljava/lang/Object;)Z",
                                        bridge,
                                        "offer",
                                        "(Ljava/util/concurrent/BlockingQueue;Ljava/lang/Object;)Z")))
                .and(
                        "ThreadPoolExecutor.runWorker",
                        AgentWeaving.onMethods(
                                m -> m.isMethod() && "runWorker".equals(m.name()),
                                AgentWeaving.callSiteReplace(
                                        "java/lang/Runnable",
                                        "run",
                                        "()V",
                                        bridge,
                                        "runTask",
                                        "(Ljava/lang/Runnable;)V")));

        Visit stpeVisit = new Visit(omitted)
                .and(
                        "ScheduledThreadPoolExecutor",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "delayedExecute".equals(m.name())
                                        && Type.getArgumentTypes(m.descriptor()).length == 1,
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge, "scheduled", "(Ljava/lang/Object;)V", AgentWeaving.Arg.arg(0)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "scheduledDone",
                                                "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Throwable;)V",
                                                AgentWeaving.Arg.arg(0),
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.THROWN))));

        Visit fjpVisit = new Visit(omitted)
                .and(
                        "ForkJoinPool",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "externalSubmit".equals(m.name())
                                        && m.descriptor().startsWith("(Ljava/util/concurrent/ForkJoinTask;)"),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "forkJoinRoot",
                                                "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.arg(0)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "forkJoinDone",
                                                "(ZLjava/lang/Object;Ljava/lang/Throwable;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.arg(0),
                                                AgentWeaving.Arg.THROWN))))
                .and(
                        "ForkJoinPool",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "poolSubmit".equals(m.name())
                                        && m.descriptor().startsWith("(ZLjava/util/concurrent/ForkJoinTask;)"),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "forkJoinRoot",
                                                "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.arg(1)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "forkJoinDone",
                                                "(ZLjava/lang/Object;Ljava/lang/Throwable;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.arg(1),
                                                AgentWeaving.Arg.THROWN))));

        Visit fjtVisit = new Visit(omitted)
                .and(
                        "ForkJoinTask.doExec",
                        AgentWeaving.onMethods(
                                m -> m.isMethod() && "doExec".equals(m.name()),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "enter",
                                                "(Ljava/lang/Object;I)Ljava/lang/Object;",
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.intConst(TaskPropagation.APPLY_DO_EXEC)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "exitForkJoin",
                                                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.THIS))))
                .and(
                        "ForkJoinTask.fork",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "fork".equals(m.name())
                                        && Type.getArgumentTypes(m.descriptor()).length == 0,
                                AgentWeaving.entryOnly(new AgentWeaving.BridgeCall(
                                        bridge, "forked", "(Ljava/lang/Object;)V", AgentWeaving.Arg.THIS))))
                .and(
                        null,
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && ("setDone".equals(m.name())
                                                || "trySetThrown".equals(m.name())
                                                || "trySetException".equals(m.name())
                                                || "setExceptionalCompletion".equals(m.name())),
                                bodyCompleted));

        Visit futureTaskVisit = new Visit(omitted)
                .and(
                        null,
                        AgentWeaving.onMethods(
                                m -> m.isMethod() && ("set".equals(m.name()) || "setException".equals(m.name())),
                                bodyCompleted));

        Visit completableFutureVisit = new Visit(omitted)
                .and(
                        null,
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && ("completeValue".equals(m.name())
                                                || "completeNull".equals(m.name())
                                                || "completeThrowable".equals(m.name())),
                                bodyCompleted));

        Visit adapterVisit = new Visit(omitted)
                .and(
                        "ForkJoinTask adapters",
                        AgentWeaving.onMethods(
                                AgentTransformer.MethodHeader::isConstructor,
                                AgentWeaving.normalExitOnly(new AgentWeaving.BridgeCall(
                                        bridge,
                                        "adapterCreated",
                                        "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                        AgentWeaving.Arg.THIS,
                                        AgentWeaving.Arg.optionalArg(0)))));

        Visit delayedVisit = new Visit(omitted)
                .and(
                        "DelayScheduler",
                        AgentWeaving.onMethods(
                                m -> m.isConstructor() && Type.getArgumentTypes(m.descriptor()).length == 6,
                                AgentWeaving.normalExitOnly(new AgentWeaving.BridgeCall(
                                        bridge,
                                        "delayedCreated",
                                        "(Ljava/lang/Object;J)V",
                                        AgentWeaving.Arg.THIS,
                                        AgentWeaving.Arg.arg(1)))));

        Visit threadPerTaskVisit = new Visit(omitted)
                .and(
                        "CompletableFuture.ThreadPerTaskExecutor",
                        AgentWeaving.onMethods(
                                m -> m.isMethod()
                                        && "execute".equals(m.name())
                                        && "(Ljava/lang/Runnable;)V".equals(m.descriptor()),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "submitted",
                                                "(Ljava/lang/Object;I)Z",
                                                AgentWeaving.Arg.arg(0),
                                                AgentWeaving.Arg.intConst(TaskPropagation.KEY_THREAD_PER_TASK)),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "threadPerTaskDone",
                                                "(ZLjava/lang/Object;Ljava/lang/Throwable;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.arg(0),
                                                AgentWeaving.Arg.THROWN))));

        Visit asyncSupplyVisit = new Visit(omitted)
                .and(
                        "CompletableFuture.AsyncSupply",
                        AgentWeaving.onMethods(
                                m -> m.isMethod() && "run".equals(m.name()) && "()V".equals(m.descriptor()),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "enter",
                                                "(Ljava/lang/Object;ILjava/lang/Object;)Ljava/lang/Object;",
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.intConst(TaskPropagation.APPLY_ASYNC_SUPPLY),
                                                AgentWeaving.Arg.field("dep")),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "exitAsync",
                                                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.field("dep")))));

        Visit asyncRunVisit = new Visit(omitted)
                .and(
                        "CompletableFuture.AsyncRun",
                        AgentWeaving.onMethods(
                                m -> m.isMethod() && "run".equals(m.name()) && "()V".equals(m.descriptor()),
                                AgentWeaving.around(
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "enter",
                                                "(Ljava/lang/Object;ILjava/lang/Object;)Ljava/lang/Object;",
                                                AgentWeaving.Arg.THIS,
                                                AgentWeaving.Arg.intConst(TaskPropagation.APPLY_ASYNC_RUN),
                                                AgentWeaving.Arg.field("dep")),
                                        new AgentWeaving.BridgeCall(
                                                bridge,
                                                "exitAsync",
                                                "(Ljava/lang/Object;Ljava/lang/Object;)V",
                                                AgentWeaving.Arg.ENTER_TOKEN,
                                                AgentWeaving.Arg.field("dep")))));

        return stats.newBuilder()
                .assureReadEdgeTo(instrumentation, TaskPropagation.class)
                .ensurePlatformTypesLoaded(List.of(
                        TPE,
                        STPE,
                        FJP,
                        FJT,
                        RUNNABLE_EXECUTE_ACTION,
                        ADAPTED + "Callable",
                        ADAPTED + "InterruptibleCallable",
                        ADAPTED + "InterruptibleRunnable",
                        ADAPTED + "Runnable",
                        ADAPTED + "RunnableAction",
                        DELAYED,
                        THREAD_PER_TASK,
                        ASYNC_SUPPLY,
                        ASYNC_RUN,
                        FUTURE_TASK,
                        COMPLETABLE_FUTURE))
                .ignoreByName(name -> !isExecutorType(name))
                .type((meta, loader, module, redefined, domain) -> isExecutorType(meta.binaryName))
                .transform((meta, loader, module, domain, writer) -> {
                    String name = meta.binaryName;
                    if (TPE.equals(name)) {
                        return tpeVisit.apply(meta, writer);
                    }
                    if (STPE.equals(name)) {
                        return stpeVisit.apply(meta, writer);
                    }
                    if (FJP.equals(name)) {
                        return fjpVisit.apply(meta, writer);
                    }
                    if (FJT.equals(name)) {
                        return fjtVisit.apply(meta, writer);
                    }
                    if (FUTURE_TASK.equals(name)) {
                        return futureTaskVisit.apply(meta, writer);
                    }
                    if (COMPLETABLE_FUTURE.equals(name)) {
                        return completableFutureVisit.apply(meta, writer);
                    }
                    if (RUNNABLE_EXECUTE_ACTION.equals(name) || name.startsWith(ADAPTED)) {
                        return adapterVisit.apply(meta, writer);
                    }
                    if (DELAYED.equals(name)) {
                        return delayedVisit.apply(meta, writer);
                    }
                    if (THREAD_PER_TASK.equals(name)) {
                        return threadPerTaskVisit.apply(meta, writer);
                    }
                    if (ASYNC_SUPPLY.equals(name)) {
                        return asyncSupplyVisit.apply(meta, writer);
                    }
                    return asyncRunVisit.apply(meta, writer);
                });
    }

    static boolean isExecutorType(String name) {
        return TPE.equals(name)
                || STPE.equals(name)
                || FJP.equals(name)
                || FJT.equals(name)
                || RUNNABLE_EXECUTE_ACTION.equals(name)
                || DELAYED.equals(name)
                || THREAD_PER_TASK.equals(name)
                || ASYNC_SUPPLY.equals(name)
                || ASYNC_RUN.equals(name)
                || FUTURE_TASK.equals(name)
                || COMPLETABLE_FUTURE.equals(name)
                || name.startsWith(ADAPTED);
    }

    static boolean present(String type) {
        return Object.class.getResource("/" + type.replace('.', '/') + ".class") != null;
    }

    /** Applies a list of ASM steps to a type, leaving out those of omitted hooks. */
    static final class Visit {

        private final Set<String> omitted;
        private final List<AgentWeaving.ClassStep> steps = new ArrayList<>();

        Visit(Set<String> omitted) {
            this.omitted = omitted;
        }

        /** Adds the step of {@code hook}, or of no reported hook when {@code null}. */
        Visit and(String hook, AgentWeaving.ClassStep step) {
            if (hook == null || !omitted.contains(hook)) {
                steps.add(step);
            }
            return this;
        }

        /** Adds a step two hooks share, such as one call site both thread kinds run through: omitting either drops it. */
        Visit and(String hook, String sharedWith, AgentWeaving.ClassStep step) {
            return omitted.contains(sharedWith) ? this : and(hook, step);
        }

        ClassVisitor apply(AgentTransformer.ClassMetadata meta, ClassVisitor writer) {
            ClassVisitor current = new ClassVisitor(Opcodes.ASM9, writer) {};
            for (int i = steps.size() - 1; i >= 0; i--) {
                current = steps.get(i).apply(meta, current);
            }
            return current;
        }
    }

    // ---- self-test -----------------------------------------------------------------------------------------------

    /** Which self-test step exercises each hook. */
    static final Map<String, String> STEP_OF_HOOK = stepOfHook();

    private static Map<String, String> stepOfHook() {
        Map<String, String> map = new LinkedHashMap<String, String>();
        map.put("ThreadPoolExecutor.addWorker", "thread-pool");
        map.put("ThreadPoolExecutor.queue", "thread-pool");
        map.put("ThreadPoolExecutor.runWorker", "thread-pool");
        map.put("CompletableFuture.AsyncSupply", "thread-pool");
        map.put("CompletableFuture.AsyncRun", "thread-pool");
        map.put("ScheduledThreadPoolExecutor", "scheduled");
        map.put("ForkJoinPool", "fork-join");
        map.put("ForkJoinTask adapters", "fork-join");
        map.put("ForkJoinTask.doExec", "fork-join");
        map.put("DelayScheduler", "delayed");
        map.put("ForkJoinTask.fork", "fork");
        return map;
    }

    /**
     * Runs marker tasks through private pools on this agent thread, one step at a time: the bridge recognizes them by
     * identity and counts, per hook, the marker tasks it keyed and applied, without ever calling the engine. Each step
     * has its own outcome; every core hook must see a task to verify propagation. The common-pool step runs
     * last, with a short wait.
     */
    void selfTest(long generation) {
        beginSelfTest();
        long started = System.nanoTime();
        Map<String, String> steps = new LinkedHashMap<String, String>();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                1, 1, 1, TimeUnit.MINUTES, new LinkedBlockingQueue<Runnable>(), new SelfTestThreads());
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, new SelfTestThreads());
        ForkJoinPool forkJoin = new ForkJoinPool(2, new SelfTestForkJoinThreads(), null, false);
        Map<String, Object> seen;
        TaskPropagation.beginSelfTest();
        try {
            steps.put("thread-pool", step(new ThreadPoolStep(pool), 5));
            steps.put("scheduled", step(new ScheduledStep(scheduler), 5));
            steps.put("fork-join", step(new ForkJoinStep(forkJoin), 5));
            steps.put("delayed", present(DELAYED) ? step(new DelayedStep(forkJoin), 5) : "unsupported");
            steps.put("fork", step(new ForkStep(), 2));
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        } finally {
            seen = TaskPropagation.endSelfTest();
            pool.shutdownNow();
            scheduler.shutdownNow();
            forkJoin.shutdownNow();
        }
        Map<String, String> results = evaluate(seen, steps);
        selfTestMillis = (System.nanoTime() - started) / 1_000_000L;
        recordSelfTest(generation, results, steps);
    }

    void beginSelfTest() {
        selfTestPassed = false;
        selfTestError = null;
        selfTestMillis = -1L;
        unverifyAsync();
        state = "testing";
    }

    void recordSelfTest(long generation, Map<String, String> results, Map<String, String> steps) {
        selfTest = results;
        selfTestSteps = steps;
        TaskPropagation.asyncApplies(
                TaskPropagation.APPLY_ASYNC_SUPPLY, "passed".equals(results.get("CompletableFuture.AsyncSupply")));
        TaskPropagation.asyncApplies(
                TaskPropagation.APPLY_ASYNC_RUN, "passed".equals(results.get("CompletableFuture.AsyncRun")));
        List<String> failed = new ArrayList<String>();
        for (String core : CORE) {
            if (!"passed".equals(results.get(core))) {
                failed.add(core);
            }
        }
        if (failed.isEmpty()) {
            TaskPropagation.enable();
            selfTestError = null;
            selfTestPassed = true;
            state = "installed";
        } else {
            selfTestPassed = false;
            selfTestError = "self-test failed for " + failed + " " + steps;
            TaskPropagation.disable(generation, selfTestError);
            state = "self-test-failed";
        }
    }

    /** The last installation and its self-test together: {@code -1} until the installation finished. */
    static long durationMillis(long installMillis, long selfTestMillis) {
        return installMillis < 0 ? -1L : installMillis + Math.max(0L, selfTestMillis);
    }

    /** Runs a step with a timeout in seconds: {@code ok}, {@code timeout}, or {@code error: ...}. */
    static String step(Step step, int seconds) {
        try {
            step.run(seconds);
            return "ok";
        } catch (java.util.concurrent.TimeoutException ex) {
            return "timeout";
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } catch (UnsupportedOperationException ex) {
            return "unsupported";
        } catch (Throwable ex) {
            return "error: " + ex;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, String> evaluate(Map<String, Object> seen, Map<String, String> steps) {
        Map<String, Object> keyed = (Map<String, Object>) seen.get("keyed");
        Map<String, Object> applied = (Map<String, Object>) seen.get("applied");
        Map<String, String> results = new LinkedHashMap<String, String>();
        for (String[] hook : HOOKS) {
            Map<String, Object> counts = "key".equals(hook[2]) ? keyed : applied;
            Object count = counts == null ? null : counts.get(hook[0]);
            String step = STEP_OF_HOOK.get(hook[0]);
            String outcome = step == null ? null : steps.get(step);
            String result;
            if (!present(hook[1])) {
                result = "unsupported";
            } else if (count instanceof Long && (Long) count > 0) {
                result = "passed";
            } else if (step == null) {
                result = "not-exercised";
            } else if (!"ok".equals(outcome)) {
                result = "not-exercised (" + outcome + ")";
            } else {
                result = "failed";
            }
            results.put(hook[0], result);
        }
        return results;
    }

    interface Step {
        void run(int seconds) throws Exception;
    }

    static final class ThreadPoolStep implements Step {

        private final ThreadPoolExecutor pool;

        ThreadPoolStep(ThreadPoolExecutor pool) {
            this.pool = pool;
        }

        @Override
        public void run(int seconds) throws Exception {
            // The first task starts the pool's only worker (addWorker) and holds it, so every later one is queued.
            CountDownLatch gate = new CountDownLatch(1);
            java.util.concurrent.Future<?> queued;
            CompletableFuture<Object> supplied;
            CompletableFuture<Void> ran;
            try {
                pool.execute(new Await(gate));
                queued = pool.submit(new Noop());
                supplied = CompletableFuture.supplyAsync(new Value(), pool);
                ran = CompletableFuture.runAsync(new Noop(), pool);
            } finally {
                gate.countDown();
            }
            queued.get(seconds, TimeUnit.SECONDS);
            supplied.get(seconds, TimeUnit.SECONDS);
            ran.get(seconds, TimeUnit.SECONDS);
        }
    }

    static final class ScheduledStep implements Step {

        private final ScheduledThreadPoolExecutor scheduler;

        ScheduledStep(ScheduledThreadPoolExecutor scheduler) {
            this.scheduler = scheduler;
        }

        @Override
        public void run(int seconds) throws Exception {
            scheduler.schedule(new Noop(), 1, TimeUnit.MILLISECONDS).get(seconds, TimeUnit.SECONDS);
        }
    }

    static final class ForkJoinStep implements Step {

        private final ForkJoinPool forkJoin;

        ForkJoinStep(ForkJoinPool forkJoin) {
            this.forkJoin = forkJoin;
        }

        @Override
        public void run(int seconds) throws Exception {
            forkJoin.submit((Callable<Object>) new Value()).get(seconds, TimeUnit.SECONDS);
            forkJoin.submit(new Action()).get(seconds, TimeUnit.SECONDS);
        }
    }

    /** JDK 25+: {@code ForkJoinPool.schedule}, through reflection since the agent compiles for Java 17. */
    static final class DelayedStep implements Step {

        private final ForkJoinPool forkJoin;

        DelayedStep(ForkJoinPool forkJoin) {
            this.forkJoin = forkJoin;
        }

        @Override
        public void run(int seconds) throws Exception {
            Object future = ForkJoinPool.class
                    .getMethod("schedule", Runnable.class, long.class, TimeUnit.class)
                    .invoke(forkJoin, new Noop(), Long.valueOf(1L), TimeUnit.MILLISECONDS);
            ((java.util.concurrent.Future<?>) future).get(seconds, TimeUnit.SECONDS);
        }
    }

    /** {@code fork()} from a thread that is not a worker goes to the JVM-wide common pool: last, with a short wait. */
    static final class ForkStep implements Step {

        @Override
        public void run(int seconds) throws Exception {
            Action forked = new Action();
            forked.fork();
            forked.get(seconds, TimeUnit.SECONDS);
        }
    }

    /** Daemon threads named for the self-test, with no context class loader, so application thread numbering is kept. */
    static final class SelfTestThreads implements java.util.concurrent.ThreadFactory {

        private final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(null, task, "bootui-agent-self-test-" + count.incrementAndGet(), 0, false);
            thread.setDaemon(true);
            thread.setContextClassLoader(null);
            return thread;
        }
    }

    static final class SelfTestForkJoinThreads implements ForkJoinPool.ForkJoinWorkerThreadFactory {

        private final java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();

        @Override
        public java.util.concurrent.ForkJoinWorkerThread newThread(ForkJoinPool pool) {
            java.util.concurrent.ForkJoinWorkerThread thread =
                    ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(pool);
            thread.setName("bootui-agent-self-test-fj-" + count.incrementAndGet());
            return thread;
        }
    }

    static final class Noop implements Runnable {
        @Override
        public void run() {}
    }

    static final class Await implements Runnable {

        private final CountDownLatch gate;

        Await(CountDownLatch gate) {
            this.gate = gate;
        }

        @Override
        public void run() {
            try {
                gate.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static final class Value implements java.util.function.Supplier<Object>, Callable<Object> {
        @Override
        public Object get() {
            return Boolean.TRUE;
        }

        @Override
        public Object call() {
            return Boolean.TRUE;
        }
    }

    static final class Action extends RecursiveAction {
        @Override
        protected void compute() {}
    }
}
