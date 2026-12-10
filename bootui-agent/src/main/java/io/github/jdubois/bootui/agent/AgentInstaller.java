package io.github.jdubois.bootui.agent;

import io.github.jdubois.bootui.agent.bridge.AgentBridge;
import io.github.jdubois.bootui.agent.bridge.Exclusions;
import java.lang.instrument.Instrumentation;
import java.security.PrivilegedAction;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds and installs the agent's diagnostic probe transformer with PLAN-v2 D32's rules: batches of 64 split down to
 * one class on failure, a listener naming every class still failing, the ignore list of §5.13, and an install from a
 * privileged agent thread. M5-1 has no production sensor: only the diagnostic probe, enabled by {@link AgentTestHook},
 * uses it.
 */
final class AgentInstaller {

    private final Instrumentation instrumentation;
    private final AgentTestHook hook;
    private final boolean throwing;
    private final String adviceName;
    private final TransformStats stats = new TransformStats();
    private final ArrayDeque<Runnable> jobs = new ArrayDeque<Runnable>();
    /** The packages wanted by the claims since the last release. */
    private volatile List<String> probePackages = Collections.emptyList();
    /** The packages the installed transformer matches, until its reset completes. */
    private volatile List<String> installedPackages = Collections.emptyList();

    private volatile AgentTransformer transformer;
    private volatile boolean releasing;
    private volatile String state = "idle";
    private volatile long durationMillis = -1;
    private Thread worker;

    AgentInstaller(Instrumentation instrumentation, AgentTestHook hook) {
        this.instrumentation = instrumentation;
        this.hook = hook;
        this.throwing = hook.throwingProbe();
        this.adviceName = this.throwing ? "ThrowingProbeAdvice" : "ProbeAdvice";
    }

    /** Installs the probe for these packages, or adds them to the installed probe and retransforms what is loaded. */
    synchronized void install(List<String> packages) {
        if (packages.isEmpty()) {
            return;
        }
        releasing = false;
        List<String> added = merge(packages);
        if (added.isEmpty()) {
            return;
        }
        submit(new Install(added));
    }

    /** Stops matching at once, then restores every transformed class, after any job still running. */
    synchronized void release() {
        releasing = true;
        probePackages = Collections.emptyList();
        submit(new Release());
    }

    Map<String, Object> status() {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        map.put("state", state);
        map.put("advice", adviceName);
        map.put("probePackages", new ArrayList<String>(probePackages));
        stats.putInto(map);
        map.put("durationMillis", Long.valueOf(durationMillis));
        synchronized (this) {
            map.put("running", Boolean.valueOf(worker != null));
        }
        return map;
    }

    private void submit(Runnable job) {
        jobs.add(job);
        if (worker == null) {
            worker = AgentThreads.newThread("bootui-agent-worker", new Worker(), hook.privilegedInstall());
            worker.start();
        }
    }

    private synchronized Runnable next() {
        Runnable job = jobs.poll();
        if (job == null) {
            worker = null;
        }
        return job;
    }

    private synchronized List<String> merge(List<String> packages) {
        List<String> merged = new ArrayList<String>(probePackages);
        List<String> added = new ArrayList<String>();
        for (String name : packages) {
            if (!merged.contains(name)) {
                merged.add(name);
                added.add(name);
            }
        }
        probePackages = Collections.unmodifiableList(merged);
        return added;
    }

    private AgentTransformer.Builder builder() {
        AgentWeaving.ClassStep step = AgentWeaving.onMethods(
                m -> m.isMethod() && !m.isAbstract() && !m.isNative() && !m.isSynthetic(),
                AgentWeaving.diagnosticProbe(throwing));
        return stats.newBuilder()
                .assureReadEdgeTo(instrumentation, AgentBridge.class)
                .ignoreByName(Exclusions::excluded)
                .type((meta, loader, module, redefined, domain) ->
                        !meta.isInterface() && inPackages(meta.binaryName, installedPackages))
                .transform((meta, loader, module, domain, writer) -> releasing ? null : step.apply(meta, writer));
    }

    static boolean ignored(String binaryName) {
        return Exclusions.excluded(binaryName);
    }

    private void failure(String text) {
        stats.failure(text);
    }

    /** Runs the queued jobs one at a time; a failing job is reported and the next one still runs. */
    final class Worker implements Runnable {

        @Override
        public void run() {
            Runnable job;
            while ((job = next()) != null) {
                try {
                    job.run();
                } catch (Throwable ex) {
                    state = "failed";
                    failure("install: " + ex);
                    AgentBridge.message("the BootUI agent could not install its transformer: " + ex);
                }
            }
        }
    }

    /** The first install retransforms everything loaded that matches; later ones only the classes of added packages. */
    final class Install implements Runnable {

        private final List<String> added;

        Install(List<String> added) {
            this.added = added;
        }

        @Override
        public void run() {
            if (releasing) {
                return;
            }
            installedPackages = probePackages;
            if (transformer != null) {
                retransform(added);
                return;
            }
            long started = System.nanoTime();
            state = "installing";
            InstallAction action = new InstallAction();
            transformer = hook.privilegedInstall() ? (AgentTransformer) AgentThreads.privileged(action) : action.run();
            durationMillis = (System.nanoTime() - started) / 1_000_000L;
            state = "installed";
        }
    }

    final class InstallAction implements PrivilegedAction<AgentTransformer> {

        @Override
        public AgentTransformer run() {
            return Retransformations.install(builder(), instrumentation);
        }
    }

    /** Restores every transformed class, in batches split on failure; a class that cannot be restored is named. */
    final class Release implements Runnable {

        @Override
        public void run() {
            AgentTransformer installed = transformer;
            transformer = null;
            if (installed == null) {
                return;
            }
            boolean restored = Retransformations.restore(installed, instrumentation, stats.redefinitionFailures());
            installedPackages = Collections.emptyList();
            state = restored ? "released" : "release-failed";
        }
    }

    private void retransform(List<String> packages) {
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (inPackages(type.getName(), packages) && instrumentation.isModifiableClass(type)) {
                try {
                    Retransformations.retransform(instrumentation, type);
                } catch (Throwable ex) {
                    stats.skipped(type.getName(), ex);
                }
            }
        }
    }

    static boolean inPackages(String name, List<String> packages) {
        for (String prefix : packages) {
            if (name.startsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }
}
