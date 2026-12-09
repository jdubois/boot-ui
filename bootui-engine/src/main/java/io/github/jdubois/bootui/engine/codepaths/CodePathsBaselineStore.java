package io.github.jdubois.bootui.engine.codepaths;

import io.github.jdubois.bootui.core.dto.CodePathsBaselineDto;
import io.github.jdubois.bootui.core.dto.CodePathsNodeDto;
import io.github.jdubois.bootui.core.dto.CodePathsRouteDto;
import io.github.jdubois.bootui.engine.journal.RunHistory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Retains baseline snapshots of Code Paths route trees, both when explicitly pinned by the developer and automatically
 * across in-JVM application restarts or live reloads ({@link #shared()}).
 *
 * <p>Snapshots hold only JDK values and immutable {@code io.github.jdubois.bootui.core.dto} records, so a retained
 * baseline never pins an application class, {@link ClassLoader}, or framework context across reloads.</p>
 */
public final class CodePathsBaselineStore {

    public static final String PINNED = "PINNED";
    public static final String PREVIOUS_RUN = "PREVIOUS_RUN";

    /** Applications kept in the shared JVM store. */
    public static final int MAX_APPLICATIONS = 8;

    /** Routes kept per baseline snapshot. */
    public static final int MAX_ROUTES = 200;

    /** Nodes kept per route in a baseline snapshot (matches {@link RouteTrees#MAX_NODES_PER_ROUTE}). */
    public static final int MAX_NODES_PER_ROUTE = RouteTrees.MAX_NODES_PER_ROUTE;

    /** Nodes kept across all routes of one baseline snapshot. */
    public static final int MAX_TOTAL_NODES = 20_000;

    private static final CodePathsBaselineStore SHARED =
            new CodePathsBaselineStore(RunHistory.reloadableReason(CodePathsBaselineStore.class.getClassLoader()));

    private final String reloadableReason;
    private final Map<String, Snapshot> byApplication = new LinkedHashMap<>();

    public CodePathsBaselineStore() {
        this(null);
    }

    CodePathsBaselineStore(String reloadableReason) {
        this.reloadableReason = reloadableReason;
    }

    /** The JVM-wide baseline store that survives DevTools restarts and Quarkus live reloads. */
    public static CodePathsBaselineStore shared() {
        return SHARED;
    }

    /** Why automatic retention across reloads is unavailable in this class loader, or {@code null}. */
    public String reloadableReason() {
        return reloadableReason;
    }

    /** Stores an explicitly pinned baseline for {@code application}, replacing any earlier baseline. */
    public synchronized void pin(String application, Snapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        put(key(application), snapshot.withSource(PINNED));
    }

    /**
     * Records a run's route trees when that run ends, unless the developer already pinned a baseline for
     * {@code application} or the snapshot holds no warm route tree.
     */
    public synchronized void recordPreviousRun(String application, Snapshot snapshot) {
        if (snapshot == null || snapshot.routes().isEmpty()) {
            return;
        }
        String appKey = key(application);
        Snapshot existing = byApplication.get(appKey);
        if (existing != null && PINNED.equals(existing.source())) {
            return;
        }
        put(appKey, snapshot.withSource(PREVIOUS_RUN));
    }

    /** Returns the retained baseline for {@code application}, or {@code null}. */
    public synchronized Snapshot get(String application) {
        return byApplication.get(key(application));
    }

    /** Removes any retained baseline for {@code application}. */
    public synchronized void clear(String application) {
        byApplication.remove(key(application));
    }

    private void put(String appKey, Snapshot snapshot) {
        byApplication.remove(appKey);
        byApplication.put(appKey, snapshot);
        while (byApplication.size() > MAX_APPLICATIONS) {
            evictOne();
        }
    }

    private void evictOne() {
        Iterator<Map.Entry<String, Snapshot>> it = byApplication.entrySet().iterator();
        String unpinnedKey = null;
        String oldestKey = null;
        while (it.hasNext()) {
            Map.Entry<String, Snapshot> entry = it.next();
            if (oldestKey == null) {
                oldestKey = entry.getKey();
            }
            if (!PINNED.equals(entry.getValue().source())) {
                unpinnedKey = entry.getKey();
                break;
            }
        }
        byApplication.remove(unpinnedKey != null ? unpinnedKey : oldestKey);
    }

    private static String key(String application) {
        return application == null ? "" : application.strip();
    }

    /**
     * Captures a bounded immutable snapshot from {@code routes} using {@code keyResolver}. Only routes with at least
     * one warm request are included.
     */
    static Snapshot capture(
            String source,
            long capturedAt,
            long generation,
            long settledTrees,
            RouteTrees routes,
            java.util.function.IntFunction<String> keyResolver) {
        Map<String, RouteSnapshot> captured = new LinkedHashMap<>();
        int totalNodes = 0;
        boolean routesTruncated = false;
        for (RouteTree tree : CodePathsViews.ranked(routes.routes())) {
            if (tree.warmRequests() <= 0) {
                continue;
            }
            if (captured.size() >= MAX_ROUTES || totalNodes >= MAX_TOTAL_NODES) {
                routesTruncated = true;
                break;
            }
            CodePathsRouteDto summary = CodePathsViews.route(tree, keyResolver);
            List<Integer> order = CodePathsViews.order(tree, CodePathsService.MAX_DEPTH);
            int[] childCounts = CodePathsViews.childCounts(tree);
            int allowedNodes = Math.min(MAX_NODES_PER_ROUTE, MAX_TOTAL_NODES - totalNodes);
            List<CodePathsNodeDto> nodes = new ArrayList<>();
            for (int i = 0; i < order.size() && nodes.size() < allowedNodes; i++) {
                nodes.add(CodePathsViews.node(tree, order.get(i), keyResolver, childCounts));
            }
            boolean nodesTruncated = nodes.size() < order.size();
            totalNodes += nodes.size();
            long handler = tree.handlerNanos();
            Double handlerMillis = handler > 0 ? CodePathsViews.millis((double) handler / tree.warmRequests()) : null;
            captured.put(
                    tree.route(),
                    new RouteSnapshot(
                            summary,
                            handlerMillis,
                            handler > 0 ? "handler" : "request",
                            List.copyOf(nodes),
                            nodesTruncated));
        }
        return new Snapshot(source, capturedAt, generation, settledTrees, captured, routesTruncated);
    }

    /**
     * Merges a post-pin window update over an earlier baseline so routes re-exercised since the pin take their fresh
     * post-pin snapshots while baseline routes not re-exercised in the window are preserved rather than dropped.
     */
    static Snapshot mergeUpdate(Snapshot existing, Snapshot postPin, Snapshot cumulative) {
        if (existing == null) {
            return postPin != null && !postPin.routes().isEmpty() ? postPin : cumulative;
        }
        if (postPin == null || postPin.routes().isEmpty()) {
            return cumulative;
        }
        Map<String, RouteSnapshot> merged = new LinkedHashMap<>(existing.routes());
        int totalNodes =
                merged.values().stream().mapToInt(r -> r.nodes().size()).sum();
        boolean routesTruncated = existing.routesTruncated() || postPin.routesTruncated();
        for (Map.Entry<String, RouteSnapshot> entry : postPin.routes().entrySet()) {
            RouteSnapshot old = merged.get(entry.getKey());
            int delta = entry.getValue().nodes().size()
                    - (old == null ? 0 : old.nodes().size());
            if (old == null && (merged.size() >= MAX_ROUTES || totalNodes + delta > MAX_TOTAL_NODES)) {
                routesTruncated = true;
                continue;
            }
            merged.put(entry.getKey(), entry.getValue());
            totalNodes += delta;
        }
        if (cumulative != null) {
            for (Map.Entry<String, RouteSnapshot> entry : cumulative.routes().entrySet()) {
                if (merged.containsKey(entry.getKey())) {
                    continue;
                }
                if (merged.size() >= MAX_ROUTES
                        || totalNodes + entry.getValue().nodes().size() > MAX_TOTAL_NODES) {
                    routesTruncated = true;
                    break;
                }
                merged.put(entry.getKey(), entry.getValue());
                totalNodes += entry.getValue().nodes().size();
            }
        }
        return new Snapshot(
                PINNED, postPin.capturedAt(), postPin.generation(), postPin.settledTrees(), merged, routesTruncated);
    }

    /** An immutable snapshot of a run's Code Paths route trees. */
    public record Snapshot(
            String source,
            long capturedAt,
            long generation,
            long settledTrees,
            Map<String, RouteSnapshot> routes,
            boolean routesTruncated) {

        public Snapshot {
            routes = Collections.unmodifiableMap(new LinkedHashMap<>(routes));
        }

        Snapshot withSource(String nextSource) {
            return new Snapshot(nextSource, capturedAt, generation, settledTrees, routes, routesTruncated);
        }

        public boolean truncated() {
            return routesTruncated || routes.values().stream().anyMatch(RouteSnapshot::nodesTruncated);
        }

        public int totalNodes() {
            int sum = 0;
            for (RouteSnapshot route : routes.values()) {
                sum += route.nodes().size();
            }
            return sum;
        }

        public long estimatedBytes() {
            return (long) totalNodes() * 160L + (long) routes.size() * 256L;
        }

        public CodePathsBaselineDto toDto(boolean postPinWindowActive, long postPinWarmRequests) {
            return new CodePathsBaselineDto(
                    source,
                    capturedAt,
                    generation,
                    routes.size(),
                    settledTrees,
                    postPinWindowActive,
                    postPinWarmRequests,
                    truncated());
        }
    }

    /** One route's immutable baseline summary and ordered call-tree nodes. */
    public record RouteSnapshot(
            CodePathsRouteDto summary,
            Double handlerMillis,
            String shareOf,
            List<CodePathsNodeDto> nodes,
            boolean nodesTruncated) {

        public RouteSnapshot {
            nodes = List.copyOf(nodes);
        }
    }
}
