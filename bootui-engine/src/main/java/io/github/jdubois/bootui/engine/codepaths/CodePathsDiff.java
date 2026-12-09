package io.github.jdubois.bootui.engine.codepaths;

import io.github.jdubois.bootui.core.dto.CodePathsMethodDto;
import io.github.jdubois.bootui.core.dto.CodePathsNodeDiffDto;
import io.github.jdubois.bootui.core.dto.CodePathsNodeDto;
import io.github.jdubois.bootui.core.dto.CodePathsRouteDiffDto;
import io.github.jdubois.bootui.core.dto.CodePathsRouteDto;
import io.github.jdubois.bootui.engine.codepaths.CodePathsBaselineStore.RouteSnapshot;
import io.github.jdubois.bootui.engine.codepaths.CodePathsBaselineStore.Snapshot;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Computes Baseline vs. Current route and call-tree node diffs for Code Paths.
 *
 * <p>Nodes are matched across trees by their structural caller path ({@code kind:method:phase[:async]} from the
 * request root), so sibling reorderings never misalign nodes, and baseline branches absent in the current tree are
 * grafted in place as {@code REMOVED} nodes.</p>
 */
final class CodePathsDiff {

    static final String SLOWER = "SLOWER";
    static final String FASTER = "FASTER";
    static final String UNCHANGED = "UNCHANGED";
    static final String NEW = "NEW";
    static final String REMOVED = "REMOVED";
    static final String NOT_EXERCISED = "NOT_EXERCISED";

    /** Minimum absolute delta (in milliseconds) before classifying a node or route as slower or faster. */
    static final double MIN_DELTA_MILLIS = 0.5;

    /** Minimum relative delta (in percent) before classifying a node or route as slower or faster. */
    static final double MIN_DELTA_PERCENT = 10.0;

    private CodePathsDiff() {}

    static List<CodePathsRouteDto> diffRoutes(List<CodePathsRouteDto> currentRoutes, Snapshot baseline) {
        if (baseline == null) {
            return currentRoutes;
        }
        List<CodePathsRouteDto> merged = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (CodePathsRouteDto current : currentRoutes) {
            seen.add(current.route());
            RouteSnapshot base = baseline.routes().get(current.route());
            merged.add(withDiff(
                    current, routeDiff(base == null ? null : base.summary(), current, baseline.routesTruncated())));
        }
        for (Map.Entry<String, RouteSnapshot> entry : baseline.routes().entrySet()) {
            if (seen.contains(entry.getKey())) {
                continue;
            }
            CodePathsRouteDto base = entry.getValue().summary();
            CodePathsRouteDiffDto notExercised = notExercisedRouteDiff(base);
            merged.add(new CodePathsRouteDto(
                    base.route(),
                    0L,
                    null,
                    0.0,
                    0.0,
                    0.0,
                    0.0,
                    base.assemblyOnly(),
                    base.nodes(),
                    base.topMethods(),
                    notExercised));
        }
        return List.copyOf(merged);
    }

    static CodePathsRouteDiffDto routeDiff(CodePathsRouteDto base, CodePathsRouteDto current) {
        return routeDiff(base, current, false);
    }

    static CodePathsRouteDiffDto routeDiff(
            CodePathsRouteDto base, CodePathsRouteDto current, boolean baselineRoutesTruncated) {
        if (base == null) {
            if (current == null || current.warmRequests() == 0) {
                return null;
            }
            if (baselineRoutesTruncated) {
                return null;
            }
            return new CodePathsRouteDiffDto(
                    NEW,
                    null,
                    null,
                    round2(current.p50Millis()),
                    null,
                    null,
                    round2(current.meanMillis()),
                    null,
                    null,
                    round2(current.p95Millis()));
        }
        if (current == null || current.warmRequests() == 0) {
            return notExercisedRouteDiff(base);
        }
        double dP50 = round2(current.p50Millis() - base.p50Millis());
        Double pctP50 = percentDelta(base.p50Millis(), current.p50Millis());
        double dMean = round2(current.meanMillis() - base.meanMillis());
        Double pctMean = percentDelta(base.meanMillis(), current.meanMillis());
        double dP95 = round2(current.p95Millis() - base.p95Millis());
        // Classify the route badge on p50 (what the route list displays) so badge and displayed figure never disagree.
        String status = classify(base.p50Millis(), dP50, pctP50, base.p50Millis(), dP50, pctP50);
        return new CodePathsRouteDiffDto(
                status,
                base.warmRequests(),
                base.p50Millis(),
                dP50,
                pctP50,
                base.meanMillis(),
                dMean,
                pctMean,
                base.p95Millis(),
                dP95);
    }

    private static CodePathsRouteDiffDto notExercisedRouteDiff(CodePathsRouteDto base) {
        return new CodePathsRouteDiffDto(
                NOT_EXERCISED,
                base.warmRequests(),
                base.p50Millis(),
                null,
                null,
                base.meanMillis(),
                null,
                null,
                base.p95Millis(),
                null);
    }

    /**
     * Merges a route's full ordered current nodes (up to {@code maxDepth}) with its baseline snapshot, grafting
     * {@code REMOVED} baseline nodes under their matching caller.
     */
    static MergedTree diffTree(
            List<CodePathsNodeDto> currentOrdered,
            RouteSnapshot baseRoute,
            int maxDepth,
            List<CodePathsMethodDto> currentMethods,
            Snapshot fullBaseline) {
        if (baseRoute == null) {
            boolean baselineTruncated = fullBaseline != null && fullBaseline.routesTruncated();
            List<CodePathsNodeDto> markedNew = new ArrayList<>(currentOrdered.size());
            for (CodePathsNodeDto node : currentOrdered) {
                markedNew.add(withNodeDiff(node, node.children(), baselineTruncated ? null : newNodeDiff(node)));
            }
            return new MergedTree(markedNew, currentMethods);
        }
        if (currentOrdered.isEmpty()) {
            List<CodePathsNodeDto> removedOnly = removedTree(baseRoute.nodes(), maxDepth);
            List<CodePathsMethodDto> methods = mergeMethods(currentMethods, removedOnly, baseRoute, fullBaseline);
            return new MergedTree(removedOnly, methods);
        }

        Map<Integer, String> currentPathById = pathKeys(currentOrdered);
        Set<String> currentPaths = new LinkedHashSet<>(currentPathById.values());
        Map<Integer, List<CodePathsNodeDto>> currentChildren = childrenByParent(currentOrdered);

        Map<Integer, String> basePathById = pathKeys(baseRoute.nodes());
        Map<String, CodePathsNodeDto> baseByPath = new LinkedHashMap<>();
        Map<String, List<CodePathsNodeDto>> baseChildrenByParentPath = new LinkedHashMap<>();
        for (CodePathsNodeDto baseNode : baseRoute.nodes()) {
            String path = basePathById.get(baseNode.id());
            baseByPath.putIfAbsent(path, baseNode);
            if (baseNode.parent() != null) {
                String parentPath = basePathById.get(baseNode.parent());
                if (parentPath != null) {
                    baseChildrenByParentPath
                            .computeIfAbsent(parentPath, ignored -> new ArrayList<>())
                            .add(baseNode);
                }
            }
        }

        int[] nextSyntheticId = {
            currentOrdered.stream().mapToInt(CodePathsNodeDto::id).max().orElse(0) + 1
        };
        List<DraftNode> drafts = new ArrayList<>();
        CodePathsNodeDto root = currentOrdered.get(0);
        emitCurrent(
                root,
                null,
                currentPathById,
                currentPaths,
                currentChildren,
                baseByPath,
                basePathById,
                baseChildrenByParentPath,
                baseRoute.nodesTruncated(),
                maxDepth,
                nextSyntheticId,
                drafts);

        int[] childCounts = new int[nextSyntheticId[0]];
        for (DraftNode draft : drafts) {
            if (draft.parent != null && draft.parent >= 0 && draft.parent < childCounts.length) {
                childCounts[draft.parent]++;
            }
        }
        List<CodePathsNodeDto> mergedNodes = new ArrayList<>(drafts.size());
        for (DraftNode draft : drafts) {
            int children = draft.id < childCounts.length ? childCounts[draft.id] : 0;
            mergedNodes.add(draft.toDto(children));
        }
        List<CodePathsMethodDto> mergedMethods = mergeMethods(currentMethods, mergedNodes, baseRoute, fullBaseline);
        return new MergedTree(mergedNodes, mergedMethods);
    }

    private static void emitCurrent(
            CodePathsNodeDto node,
            Integer parentId,
            Map<Integer, String> currentPathById,
            Set<String> currentPaths,
            Map<Integer, List<CodePathsNodeDto>> currentChildren,
            Map<String, CodePathsNodeDto> baseByPath,
            Map<Integer, String> basePathById,
            Map<String, List<CodePathsNodeDto>> baseChildrenByParentPath,
            boolean baselineNodesTruncated,
            int maxDepth,
            int[] nextSyntheticId,
            List<DraftNode> out) {
        if (node.depth() > maxDepth) {
            return;
        }
        String path = currentPathById.get(node.id());
        CodePathsNodeDto baseNode = baseByPath.get(path);
        CodePathsNodeDiffDto diff =
                baseNode == null ? (baselineNodesTruncated ? null : newNodeDiff(node)) : compareNode(baseNode, node);
        out.add(DraftNode.fromCurrent(node, parentId, diff));

        for (CodePathsNodeDto child : currentChildren.getOrDefault(node.id(), List.of())) {
            emitCurrent(
                    child,
                    node.id(),
                    currentPathById,
                    currentPaths,
                    currentChildren,
                    baseByPath,
                    basePathById,
                    baseChildrenByParentPath,
                    baselineNodesTruncated,
                    maxDepth,
                    nextSyntheticId,
                    out);
        }

        for (CodePathsNodeDto baseChild : baseChildrenByParentPath.getOrDefault(path, List.of())) {
            String childPath = basePathById.get(baseChild.id());
            if (childPath != null && !currentPaths.contains(childPath)) {
                emitRemoved(
                        baseChild,
                        node.id(),
                        node.depth() + 1,
                        basePathById,
                        baseChildrenByParentPath,
                        currentPaths,
                        maxDepth,
                        nextSyntheticId,
                        out);
            }
        }
    }

    private static void emitRemoved(
            CodePathsNodeDto baseNode,
            int parentId,
            int depth,
            Map<Integer, String> basePathById,
            Map<String, List<CodePathsNodeDto>> baseChildrenByParentPath,
            Set<String> currentPaths,
            int maxDepth,
            int[] nextSyntheticId,
            List<DraftNode> out) {
        if (depth > maxDepth) {
            return;
        }
        int id = nextSyntheticId[0]++;
        out.add(DraftNode.removed(id, parentId, depth, baseNode, removedNodeDiff(baseNode)));
        String path = basePathById.get(baseNode.id());
        for (CodePathsNodeDto baseChild : baseChildrenByParentPath.getOrDefault(path, List.of())) {
            String childPath = basePathById.get(baseChild.id());
            if (childPath != null && !currentPaths.contains(childPath)) {
                emitRemoved(
                        baseChild,
                        id,
                        depth + 1,
                        basePathById,
                        baseChildrenByParentPath,
                        currentPaths,
                        maxDepth,
                        nextSyntheticId,
                        out);
            }
        }
    }

    private static List<CodePathsNodeDto> removedTree(List<CodePathsNodeDto> baseNodes, int maxDepth) {
        List<CodePathsNodeDto> filtered =
                baseNodes.stream().filter(node -> node.depth() <= maxDepth).toList();
        Set<Integer> included = new LinkedHashSet<>();
        for (CodePathsNodeDto node : filtered) {
            included.add(node.id());
        }
        Map<Integer, Integer> childCounts = new HashMap<>();
        for (CodePathsNodeDto node : filtered) {
            if (node.parent() != null && included.contains(node.parent())) {
                childCounts.merge(node.parent(), 1, Integer::sum);
            }
        }
        List<CodePathsNodeDto> out = new ArrayList<>(filtered.size());
        for (CodePathsNodeDto base : filtered) {
            out.add(DraftNode.removed(base.id(), base.parent(), base.depth(), base, removedNodeDiff(base))
                    .toDto(childCounts.getOrDefault(base.id(), 0)));
        }
        return out;
    }

    private static List<CodePathsMethodDto> mergeMethods(
            List<CodePathsMethodDto> currentMethods,
            List<CodePathsNodeDto> mergedNodes,
            RouteSnapshot baseRoute,
            Snapshot fullBaseline) {
        Map<String, CodePathsMethodDto> byMethod = new LinkedHashMap<>();
        for (CodePathsMethodDto method : currentMethods) {
            byMethod.put(method.method(), method);
        }
        Map<Integer, CodePathsNodeDto> baseById = new HashMap<>();
        for (CodePathsNodeDto node : baseRoute.nodes()) {
            baseById.put(node.id(), node);
        }
        for (CodePathsNodeDto node : mergedNodes) {
            if (!"METHOD".equals(node.kind()) || node.method() == null || byMethod.containsKey(node.method())) {
                continue;
            }
            Set<String> callers = new LinkedHashSet<>();
            for (CodePathsNodeDto baseNode : baseRoute.nodes()) {
                if (node.method().equals(baseNode.method()) && baseNode.parent() != null) {
                    CodePathsNodeDto parent = baseById.get(baseNode.parent());
                    if (parent != null) {
                        callers.add(
                                "METHOD".equals(parent.kind()) && parent.method() != null
                                        ? parent.method()
                                        : parent.kind());
                    }
                }
            }
            Set<String> routes = new LinkedHashSet<>();
            if (fullBaseline != null) {
                for (Map.Entry<String, RouteSnapshot> entry :
                        fullBaseline.routes().entrySet()) {
                    boolean present = entry.getValue().nodes().stream()
                            .anyMatch(candidate -> node.method().equals(candidate.method()));
                    if (present && routes.size() < CodePathsViews.MAX_ROUTES) {
                        routes.add(entry.getKey());
                    }
                }
            }
            byMethod.put(
                    node.method(), new CodePathsMethodDto(node.method(), List.copyOf(callers), List.copyOf(routes)));
        }
        return List.copyOf(byMethod.values());
    }

    static CodePathsNodeDiffDto compareNode(CodePathsNodeDto base, CodePathsNodeDto current) {
        double dCalls = round2(current.callsPerRequest() - base.callsPerRequest());
        double dTotal = round2(current.totalMillis() - base.totalMillis());
        Double pctTotal = percentDelta(base.totalMillis(), current.totalMillis());
        double dOwn = round2(current.ownMillis() - base.ownMillis());
        Double pctOwn = percentDelta(base.ownMillis(), current.ownMillis());
        double dSelf = round2(current.selfMillis() - base.selfMillis());
        Double pctSelf = percentDelta(base.selfMillis(), current.selfMillis());
        // Root REQUEST uses total time; method nodes classify on own/self time so pass-through callers do not carry
        // false-alarm badges when only a callee changed, while Total (ms) still displays the total-time delta.
        String status = "REQUEST".equals(current.kind())
                ? classify(base.totalMillis(), dTotal, pctTotal, base.selfMillis(), dSelf, pctSelf)
                : classify(base.ownMillis(), dOwn, pctOwn, base.selfMillis(), dSelf, pctSelf);
        return new CodePathsNodeDiffDto(
                status,
                base.callsPerRequest(),
                dCalls,
                base.totalMillis(),
                dTotal,
                pctTotal,
                base.ownMillis(),
                dOwn,
                pctOwn,
                base.selfMillis(),
                dSelf,
                pctSelf);
    }

    private static CodePathsNodeDiffDto newNodeDiff(CodePathsNodeDto current) {
        return new CodePathsNodeDiffDto(
                NEW,
                null,
                current.callsPerRequest(),
                null,
                current.totalMillis(),
                null,
                null,
                current.ownMillis(),
                null,
                null,
                current.selfMillis(),
                null);
    }

    private static CodePathsNodeDiffDto removedNodeDiff(CodePathsNodeDto base) {
        return new CodePathsNodeDiffDto(
                REMOVED,
                base.callsPerRequest(),
                round2(-base.callsPerRequest()),
                base.totalMillis(),
                round2(-base.totalMillis()),
                base.totalMillis() > 0 ? -100.0 : 0.0,
                base.ownMillis(),
                round2(-base.ownMillis()),
                base.ownMillis() > 0 ? -100.0 : 0.0,
                base.selfMillis(),
                round2(-base.selfMillis()),
                base.selfMillis() > 0 ? -100.0 : 0.0);
    }

    private static String classify(
            double primaryBase,
            double primaryDelta,
            Double primaryPercent,
            double secondaryBase,
            double secondaryDelta,
            Double secondaryPercent) {
        boolean primarySlower = isSlower(primaryBase, primaryDelta, primaryPercent);
        boolean primaryFaster = isFaster(primaryDelta, primaryPercent);
        boolean secondarySlower = isSlower(secondaryBase, secondaryDelta, secondaryPercent);
        boolean secondaryFaster = isFaster(secondaryDelta, secondaryPercent);
        if (primarySlower) {
            return SLOWER;
        }
        if (primaryFaster && !secondarySlower) {
            return FASTER;
        }
        if (secondarySlower) {
            return SLOWER;
        }
        if (secondaryFaster) {
            return FASTER;
        }
        return UNCHANGED;
    }

    private static boolean isSlower(double base, double delta, Double percent) {
        return delta >= MIN_DELTA_MILLIS && (base <= 0.0 || (percent != null && percent >= MIN_DELTA_PERCENT));
    }

    private static boolean isFaster(double delta, Double percent) {
        return delta <= -MIN_DELTA_MILLIS && percent != null && percent <= -MIN_DELTA_PERCENT;
    }

    static Double percentDelta(double baseline, double current) {
        if (baseline <= 0.0) {
            return current == 0.0 ? 0.0 : null;
        }
        return Math.round((current - baseline) * 1_000.0 / baseline) / 10.0;
    }

    static double round2(double value) {
        double rounded = Math.round(value * 100.0) / 100.0;
        return rounded == 0.0 ? 0.0 : rounded;
    }

    static Map<Integer, String> pathKeys(List<CodePathsNodeDto> nodes) {
        Map<Integer, String> keys = new HashMap<>();
        for (CodePathsNodeDto node : nodes) {
            String parent = node.parent() == null ? "" : keys.getOrDefault(node.parent(), "#" + node.parent());
            keys.put(
                    node.id(),
                    parent
                            + "/"
                            + node.kind()
                            + ":"
                            + (node.method() == null ? "" : node.method())
                            + ":"
                            + (node.phase() == null ? "" : node.phase())
                            + (node.async() ? ":async" : ""));
        }
        return keys;
    }

    private static Map<Integer, List<CodePathsNodeDto>> childrenByParent(List<CodePathsNodeDto> nodes) {
        Map<Integer, List<CodePathsNodeDto>> children = new HashMap<>();
        for (CodePathsNodeDto node : nodes) {
            if (node.parent() != null) {
                children.computeIfAbsent(node.parent(), ignored -> new ArrayList<>())
                        .add(node);
            }
        }
        return children;
    }

    private static CodePathsRouteDto withDiff(CodePathsRouteDto route, CodePathsRouteDiffDto diff) {
        return new CodePathsRouteDto(
                route.route(),
                route.warmRequests(),
                route.firstRequestMillis(),
                route.p50Millis(),
                route.p95Millis(),
                route.meanMillis(),
                route.asyncMillis(),
                route.assemblyOnly(),
                route.nodes(),
                route.topMethods(),
                diff);
    }

    private static CodePathsNodeDto withNodeDiff(CodePathsNodeDto node, int children, CodePathsNodeDiffDto diff) {
        return new CodePathsNodeDto(
                node.id(),
                node.parent(),
                node.depth(),
                node.kind(),
                node.method(),
                node.className(),
                node.methodName(),
                node.phase(),
                node.async(),
                node.requests(),
                node.callsPerRequest(),
                node.totalMillis(),
                node.selfMillis(),
                node.share(),
                node.p50Millis(),
                node.p95Millis(),
                children,
                node.calls(),
                node.ownMillis(),
                diff);
    }

    record MergedTree(List<CodePathsNodeDto> nodes, List<CodePathsMethodDto> methods) {}

    private record DraftNode(
            int id,
            Integer parent,
            int depth,
            String kind,
            String method,
            String className,
            String methodName,
            String phase,
            boolean async,
            long requests,
            double callsPerRequest,
            double totalMillis,
            double selfMillis,
            Double share,
            Double p50Millis,
            Double p95Millis,
            List<io.github.jdubois.bootui.core.dto.CodePathsCallsDto> calls,
            double ownMillis,
            CodePathsNodeDiffDto diff) {

        static DraftNode fromCurrent(CodePathsNodeDto node, Integer parentId, CodePathsNodeDiffDto diff) {
            return new DraftNode(
                    node.id(),
                    parentId,
                    node.depth(),
                    node.kind(),
                    node.method(),
                    node.className(),
                    node.methodName(),
                    node.phase(),
                    node.async(),
                    node.requests(),
                    node.callsPerRequest(),
                    node.totalMillis(),
                    node.selfMillis(),
                    node.share(),
                    node.p50Millis(),
                    node.p95Millis(),
                    node.calls(),
                    node.ownMillis(),
                    diff);
        }

        static DraftNode removed(
                int id, Integer parentId, int depth, CodePathsNodeDto base, CodePathsNodeDiffDto diff) {
            return new DraftNode(
                    id,
                    parentId,
                    depth,
                    base.kind(),
                    base.method(),
                    base.className(),
                    base.methodName(),
                    base.phase(),
                    base.async(),
                    0L,
                    0.0,
                    0.0,
                    0.0,
                    null,
                    null,
                    null,
                    List.of(),
                    0.0,
                    diff);
        }

        CodePathsNodeDto toDto(int children) {
            return new CodePathsNodeDto(
                    id,
                    parent,
                    depth,
                    kind,
                    method,
                    className,
                    methodName,
                    phase,
                    async,
                    requests,
                    callsPerRequest,
                    totalMillis,
                    selfMillis,
                    share,
                    p50Millis,
                    p95Millis,
                    children,
                    calls,
                    ownMillis,
                    diff);
        }
    }
}
