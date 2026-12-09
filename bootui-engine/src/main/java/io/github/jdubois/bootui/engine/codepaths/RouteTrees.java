package io.github.jdubois.bootui.engine.codepaths;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;

/**
 * The route trees of one run ({@code docs/PLAN-v2.md} §5.14, M5-4b): each settled request tree whose route the journal
 * named is merged into its route's {@link RouteTree}. JDK types only, current run only: a new claim generation starts a
 * new instance, and nothing is kept across runs. Bounded: at most {@value #MAX_ROUTES} routes, each with at most
 * {@value #MAX_NODES_PER_ROUTE} nodes, and {@value #MAX_NODES} nodes across routes; past the global budget, routes merge
 * further methods into their Other nodes while {@value #GLOBAL_OTHER_RESERVE} nodes remain for them. A tree of an
 * unknown route, or of a route past the cap, is counted and not merged, though the methods it executed are kept apart
 * ({@link #unroutedExecutions}). Each route also counts the requests that executed each method (M5-7a), at most
 * {@value #MAX_METHODS_PER_ROUTE} methods per route and {@value #MAX_METHODS} across the run. Not thread-safe.
 */
public final class RouteTrees {

    public static final int MAX_NODES_PER_ROUTE = 2_000;
    public static final int MAX_NODES = 100_000;
    public static final int GLOBAL_OTHER_RESERVE = 2_000;
    public static final int MAX_ROUTES = 500;

    /** The methods one route's executed-method table holds (M5-7a). */
    public static final int MAX_METHODS_PER_ROUTE = 4_096;

    /** The methods every route's executed-method table, and the table of trees without a route, hold together. */
    public static final int MAX_METHODS = 200_000;

    /** The estimated bytes of one executed-method entry: its id, count, and stamp, in a table at most half full. */
    public static final int METHOD_BYTES = 32;
    /** The estimated bytes of one route-tree node: its arrays' entries, its histogram, and its index entry. */
    public static final int NODE_BYTES = 264;

    /** The estimated bytes of one route beyond its nodes: its durations and counters. */
    public static final int ROUTE_BYTES = 2_560;

    private final int maxNodesPerRoute;
    private final int maxNodes;
    private final int maxRoutes;
    private final boolean warmFromStart;
    private IntSupplier peerNodes = () -> 0;
    private final Map<String, RouteTree> routes = new LinkedHashMap<>();
    private int nodes;
    private long merged;
    private long unrouted;
    private long routesDropped;
    private long version;
    private int methods;
    /** Per method id, the trees without a route that executed it: no route can be said not to have (M5-7a). */
    private final MethodCounts unroutedMethods = new MethodCounts();

    private int unroutedStamp;
    private boolean unroutedPartial;

    public RouteTrees() {
        this(MAX_NODES_PER_ROUTE, MAX_NODES, MAX_ROUTES);
    }

    /**
     * Route trees bounded by {@code maxNodes} nodes and {@code maxRoutes} routes, at most {@value #MAX_NODES} and
     * {@value #MAX_ROUTES}, as a configured agent evidence bound scales them (M5-11).
     */
    public RouteTrees(int maxNodes, int maxRoutes) {
        this(
                MAX_NODES_PER_ROUTE,
                Math.max(100, Math.min(MAX_NODES, maxNodes)),
                Math.max(1, Math.min(MAX_ROUTES, maxRoutes)));
    }

    RouteTrees(int maxNodesPerRoute, int maxNodes, int maxRoutes) {
        this(maxNodesPerRoute, maxNodes, maxRoutes, false);
    }

    RouteTrees(int maxNodesPerRoute, int maxNodes, int maxRoutes, boolean warmFromStart) {
        this.maxNodesPerRoute = maxNodesPerRoute;
        this.maxNodes = maxNodes;
        this.maxRoutes = maxRoutes;
        this.warmFromStart = warmFromStart;
    }

    /**
     * Opens a post-pin measurement window where the run is already warm (no cold first-request discard) and shares
     * {@code primary}'s node budget so both stay within the configured {@code AgentEvidence} ceiling.
     */
    static RouteTrees warmWindow(RouteTrees primary, IntSupplier extraNodes) {
        RouteTrees window = new RouteTrees(primary.maxNodesPerRoute, primary.maxNodes, primary.maxRoutes, true);
        window.peerNodes = () -> primary.nodes + extraNodes.getAsInt();
        primary.peerNodes = () -> window.nodes + extraNodes.getAsInt();
        return window;
    }

    void detachPeerNodes() {
        this.peerNodes = () -> 0;
    }

    boolean warmFromStart() {
        return warmFromStart;
    }

    /**
     * Merges a settled request tree into the tree of {@code route}.
     *
     * @param route the route the journal named, or {@code null} or {@link RequestOutcome#UNKNOWN_ROUTE} when unknown
     * @param assemblyOnly whether the request's handler only assembled its result: it ran on an event loop, returned a
     *     reactive or asynchronous result, or BootUI could not tell where its work ran
     */
    public void add(RequestTree tree, String route, boolean assemblyOnly) {
        if (tree == null || tree.requestId() == null || route == null || RequestOutcome.UNKNOWN_ROUTE.equals(route)) {
            unrouted++;
            countUnrouted(tree == null ? null : tree.method());
            return;
        }
        RouteTree routeTree = routes.get(route);
        if (routeTree == null) {
            if (routes.size() >= maxRoutes || usedNodes() >= maxNodes) {
                routesDropped++;
                countUnrouted(tree.method());
                return;
            }
            nodes++;
            routeTree = new RouteTree(route, this);
            routes.put(route, routeTree);
        }
        routeTree.offer(tree, assemblyOnly);
        merged++;
        version++;
    }

    /**
     * Amends the executed methods of {@code route} with a fragment that arrived after its request's tree was merged
     * ({@link RouteTree#amend}); a route without a tree, or none, amends the table of trees without a route.
     *
     * @param before the request's tree's method ids before the fragment, or {@code null} when it is no longer kept
     * @param added the fragment's method ids
     * @param becameIncomplete whether the request's tree now misses some methods it executed
     */
    public void amend(String route, int[] before, int[] added, boolean becameIncomplete) {
        RouteTree routeTree = route == null ? null : routes.get(route);
        if (routeTree == null) {
            countUnrouted(added);
        } else {
            routeTree.amend(before, added, becameIncomplete);
        }
        version++;
    }

    private void countUnrouted(int[] ids) {
        if (ids == null) {
            return;
        }
        int stamp = ++unroutedStamp;
        for (int id : ids) {
            if (id < 0) {
                continue;
            }
            if (!unroutedMethods.contains(id) && !reserveMethod()) {
                unroutedPartial = true;
                continue;
            }
            unroutedMethods.count(id, stamp, true);
        }
    }

    /** The trees without a route, or of a route past the caps, that executed method {@code id}. */
    public long unroutedExecutions(int id) {
        return unroutedMethods.count(id);
    }

    /** Every method id a tree without a route executed: a copy. */
    public int[] unroutedMethods() {
        return unroutedMethods.ids();
    }

    /** Whether some methods trees without a route executed are missing from {@link #unroutedExecutions}. */
    public boolean unroutedPartial() {
        return unroutedPartial;
    }

    /** One route's tree, or {@code null}. */
    public RouteTree route(String route) {
        return route == null ? null : routes.get(route);
    }

    /** Every route's tree, in first-seen order. */
    public List<RouteTree> routes() {
        return new ArrayList<>(routes.values());
    }

    /** The route trees' nodes, every route's request node included. */
    public int nodes() {
        return nodes;
    }

    /** Request trees merged, each route's first recorded request included. */
    public long merged() {
        return merged;
    }

    /** Request trees without a route the journal named. */
    public long unrouted() {
        return unrouted;
    }

    /** Request trees of a new route past the caps, not merged. */
    public long routesDropped() {
        return routesDropped;
    }

    /** Changes each time a tree is merged. */
    public long version() {
        return version;
    }

    /**
     * Empty route trees under the same bounds that keep {@code previous}'s counts since the claim, its version
     * included, as <b>Clear recording</b> does (M5-11).
     */
    public RouteTrees cleared() {
        RouteTrees next = new RouteTrees(maxNodesPerRoute, maxNodes, maxRoutes);
        next.merged = merged;
        next.unrouted = unrouted;
        next.routesDropped = routesDropped;
        next.version = version + 1;
        return next;
    }

    /** How many routes have a tree. */
    public int routeCount() {
        return routes.size();
    }

    /** The most nodes across routes. */
    public int maxNodes() {
        return maxNodes;
    }

    /** The most routes. */
    public int maxRoutes() {
        return maxRoutes;
    }

    /** The estimated bytes of every route tree. */
    public long estimatedBytes() {
        return (long) nodes * NODE_BYTES + (long) routes.size() * ROUTE_BYTES + (long) methods * METHOD_BYTES;
    }

    /** The estimated bytes of the most these route trees hold. */
    public long maxEstimatedBytes() {
        return (long) maxNodes * NODE_BYTES + (long) maxRoutes * ROUTE_BYTES + (long) maxMethods() * METHOD_BYTES;
    }

    /** The executed-method entries across routes, shrunk in proportion with the node bound (M5-11). */
    int maxMethods() {
        return (int) Math.max(MAX_METHODS_PER_ROUTE, (long) MAX_METHODS * maxNodes / MAX_NODES);
    }

    int maxNodesPerRoute() {
        return maxNodesPerRoute;
    }

    int maxMethodsPerRoute() {
        return MAX_METHODS_PER_ROUTE;
    }

    /** Takes one entry of the run's executed-method budget, if any remain. */
    boolean reserveMethod() {
        if (methods >= maxMethods()) {
            return false;
        }
        methods++;
        return true;
    }

    /** Takes one node of the global budget for a regular node, if regular nodes remain. */
    boolean reserveRegular() {
        if (usedNodes() >= maxNodes - Math.min(GLOBAL_OTHER_RESERVE, maxNodes / 10)) {
            return false;
        }
        nodes++;
        return true;
    }

    /** Takes one node of the global budget for an Other node, if any remain. */
    boolean reserveOther() {
        if (usedNodes() >= maxNodes) {
            return false;
        }
        nodes++;
        return true;
    }

    private int usedNodes() {
        return nodes + Math.max(0, peerNodes.getAsInt());
    }
}
