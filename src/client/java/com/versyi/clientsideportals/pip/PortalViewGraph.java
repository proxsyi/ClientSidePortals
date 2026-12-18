package com.versyi.clientsideportals.pip;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ToIntFunction;

/** Builds one renderer-neutral graph from exact, clipped, already confirmed views. */
public final class PortalViewGraph {
    private PortalViewGraph() {}

    public enum Availability { RESIDENT, PREPARING, UNKNOWN }
    public enum Decision {
        RENDER, REUSE, RETAIN, NOT_VISIBLE, DEFERRED_LINK, DEFERRED_BUDGET, DEFERRED_FEEDBACK
    }

    /**
     * Immutable equality witness for equivalent work. Include world scope, exact source/destination
     * route, snapshot/scene revision, complete camera, clipped-mask shape and environment configuration/revisions.
     * It is not just a portal ID. Coverage and chosen render target are also checked by the scheduler.
     */
    public record Projection<K>(K work, PortalPixelPolicy.Mask mask, Availability availability) {
        public Projection {
            Objects.requireNonNull(work);
            Objects.requireNonNull(mask);
            Objects.requireNonNull(availability);
        }
    }

    /**
     * Only the projection adapter knows what a detached scene actually contains. The adapter clips
     * child masks to parent visibility and should enumerate lazily. No query loads chunks or starts I/O.
     */
    @FunctionalInterface public interface Children<K> {
        Iterable<Projection<K>> of(Occurrence<K> parent);
    }

    /**
     * Queried only when a node's reference-resolution target does not fit the remaining render-
     * pixel budget AND no bounded-adaptive degrade above the usable floor fits either. Must answer
     * based on this exact branch's own prior, still-valid content -- same work key, same mask, same
     * pose/geometry/snapshot/session as whatever was last actually rendered for it. Returning true
     * for stale or cross-branch content is a correctness bug, not a budget tradeoff.
     */
    @FunctionalInterface public interface Retain<K> {
        boolean valid(Projection<K> projection);
    }

    public record Budget(long renderPixels, int discoveryUnits) {
        public Budget {
            if (renderPixels < 0 || discoveryUnits < 0) throw new IllegalArgumentException("Negative budget");
        }
    }

    /** Parent/source indices identify occurrences, not necessarily distinct rendered work. */
    public record Occurrence<K>(int id, int parent, int depth, Projection<K> view,
                                PortalPixelPolicy.Target target, Decision decision, int source) {
        public boolean terminal() { return decision == Decision.NOT_VISIBLE; }
    }

    public record Plan<K>(List<Occurrence<K>> occurrences, List<Occurrence<K>> renderOrder,
                          long renderedPixels, int examined, boolean discoveryDeferred) {}

    /**
     * Bounded refresh-turn fairness for a second admission guard whose budget is shared by all
     * rendered occurrences at a depth, even when they have different parents. Rotation is limited
     * to equal-demand groups so distinct real-extent priorities retain their original order. It
     * reorders only already-RENDER slots; roots, non-render decisions, parent links, depth order, and
     * masks are unchanged. Each contended depth has a caller-owned cursor.
     */
    public static <K> List<Occurrence<K>> fairDepthAdmissionOrder(List<Occurrence<K>> occurrences,
            ToIntFunction<Integer> nextDepthCursor,
            java.util.function.ToLongFunction<Occurrence<K>> stableOrder,
            java.util.function.ToLongFunction<Occurrence<K>> admissionPixels) {
        Objects.requireNonNull(occurrences);
        Objects.requireNonNull(nextDepthCursor);
        Objects.requireNonNull(stableOrder);
        Objects.requireNonNull(admissionPixels);
        var byDepth = new LinkedHashMap<Integer, List<Integer>>();
        for (int i = 0; i < occurrences.size(); i++) {
            var occurrence = occurrences.get(i);
            if (occurrence.decision() == Decision.RENDER && occurrence.parent() >= 0)
                byDepth.computeIfAbsent(occurrence.depth(), ignored -> new ArrayList<>()).add(i);
        }
        if (byDepth.isEmpty()) return occurrences;
        var result = new ArrayList<>(occurrences);
        for (var entry : byDepth.entrySet()) {
            var slots = entry.getValue();
            if (slots.size() < 2) continue;
            var slotsByDemand = new LinkedHashMap<Long, List<Integer>>();
            for (int slot : slots) {
                long demand = admissionPixels.applyAsLong(occurrences.get(slot));
                slotsByDemand.computeIfAbsent(demand, ignored -> new ArrayList<>()).add(slot);
            }
            if (slotsByDemand.values().stream().noneMatch(group -> group.size() > 1)) continue;
            // Advance once per depth, not once per demand group: tied groups each rotate by one
            // turn without coupling their phase to the number of other cost groups at this depth.
            int cursor = nextDepthCursor.applyAsInt(entry.getKey());
            for (var equalDemandSlots : slotsByDemand.values()) {
                if (equalDemandSlots.size() < 2) continue;
                int rotation = Math.floorMod(cursor, equalDemandSlots.size());
                var candidates = new ArrayList<Occurrence<K>>(equalDemandSlots.size());
                for (int slot : equalDemandSlots) candidates.add(occurrences.get(slot));
                // Discovery order can drift between frames. Sort each equal-demand group by a
                // persistent edge identity before applying the per-depth cursor; otherwise that
                // drift can cancel the cursor and keep the same branch winning.
                candidates.sort(Comparator.comparingLong(stableOrder::applyAsLong));
                Collections.rotate(candidates, -rotation);
                for (int i = 0; i < equalDemandSlots.size(); i++)
                    result.set(equalDemandSlots.get(i), candidates.get(i));
            }
        }
        return List.copyOf(result);
    }

    /**
     * Bounded, deterministic refresh-turn fairness for a second admission guard that re-checks a
     * budget this graph already approved. Contended siblings under one parent rotate together using
     * the caller's stable parent identity and cursor. Non-render nodes and roots are unchanged.
     */
    public static <K> List<Occurrence<K>> fairAdmissionOrder(List<Occurrence<K>> occurrences,
            IntFunction<Object> parentIdentity, ToIntFunction<Object> nextCursor) {
        Objects.requireNonNull(occurrences);
        Objects.requireNonNull(parentIdentity);
        Objects.requireNonNull(nextCursor);
        var byParent = new LinkedHashMap<Integer, List<Occurrence<K>>>();
        for (var occurrence : occurrences) {
            if (occurrence.decision() != Decision.RENDER || occurrence.parent() < 0) continue;
            byParent.computeIfAbsent(occurrence.parent(), ignored -> new ArrayList<>()).add(occurrence);
        }
        if (byParent.isEmpty()) return occurrences;
        var rotated = new HashMap<Integer, List<Occurrence<K>>>();
        for (var entry : byParent.entrySet()) {
            var siblings = entry.getValue();
            if (siblings.size() < 2) {
                rotated.put(entry.getKey(), siblings);
                continue;
            }
            Object identity = parentIdentity.apply(entry.getKey());
            if (identity == null) {
                rotated.put(entry.getKey(), siblings); // no stable key -- leave this group's order alone
                continue;
            }
            var copy = new ArrayList<>(siblings);
            int cursor = Math.floorMod(nextCursor.applyAsInt(identity), copy.size());
            if (cursor != 0) Collections.rotate(copy, -cursor);
            rotated.put(entry.getKey(), copy);
        }
        var slot = new HashMap<Integer, Integer>();
        var result = new ArrayList<Occurrence<K>>(occurrences.size());
        for (var occurrence : occurrences) {
            if (occurrence.decision() != Decision.RENDER || occurrence.parent() < 0) {
                result.add(occurrence);
                continue;
            }
            int index = slot.merge(occurrence.parent(), 1, Integer::sum) - 1;
            result.add(rotated.get(occurrence.parent()).get(index));
        }
        return List.copyOf(result);
    }

    private record QueueEntry<K>(int parent, int depth, int order, Projection<K> projection) {}
    private record Work<K>(K key, PortalPixelPolicy.Mask mask) {}

    public static <K> Plan<K> build(PortalPixelPolicy.Framebuffer framebuffer, Budget budget,
                                    Iterable<Projection<K>> roots, Children<K> children) {
        return build(framebuffer, budget, roots, children, null);
    }

    /**
     * {@code retain} is strictly opt-in: pass {@code null} for the original, unconditional
     * DEFERRED_BUDGET-on-overflow behavior (every other existing caller). Only a caller that
     * actually supplies a retain predicate gets bounded-adaptive degrade and same-branch retained-
     * frame fallback instead of a hard drop once the render-pixel budget is exceeded.
     */
    public static <K> Plan<K> build(PortalPixelPolicy.Framebuffer framebuffer, Budget budget,
                                    Iterable<Projection<K>> roots, Children<K> children, Retain<K> retain) {
        return build(framebuffer, budget, roots, children, retain, occurrence -> null, identity -> 0);
    }

    /**
     * Bounded, deterministic refresh-turn fairness at THIS graph's own discovery/admission stage
     * -- the first of the two admission guards (the second is the caller's own, separate re-check
     * of a tighter real/full-extent budget; see {@link #fairAdmissionOrder}). Exactly as there,
     * "equal-depth siblings under the same node" are the children produced by one single
     * {@code children.of(parent)} call; when this graph's own discovery-unit cap or render-pixel
     * budget is contended among them, the fixed discovery/coverage/insertion order would let the
     * same subset always win (a RENDER here, a DEFERRED_BUDGET there) identically forever on an
     * unchanged scene -- including the literal root's own direct children, which have no cached
     * edge of their own to key on and so need their OWNER'S stable scene identity instead.
     * <p>
     * {@code siblingIdentity} resolves a PARENT occurrence (about to have its children enqueued,
     * including the literal root occurrence itself) to a stable, frame-persistent identity -- a
     * cached per-branch object for a non-root parent, or the owning scene itself for the literal
     * root; {@code null} opts that parent's children out of rotation (no identity yet) and leaves
     * them in natural discovery order, never crashes. {@code nextCursor} returns and advances a
     * small persisted counter keyed by that identity -- the caller owns the storage. Passing this
     * SAME identity to both this method and {@link #fairAdmissionOrder} is intentional (one
     * identity per branch); passing the SAME underlying counter/storage for both is NOT -- each
     * guard must advance its own independent cursor, or their rotations correlate (e.g. two same-
     * parity advances per frame on an even-sized group would only ever visit half the group's
     * rotation offsets at each guard, re-starving the other half exactly as this was meant to
     * fix). The caller is responsible for keeping the two cursors separate.
     * <p>
     * Rotation only ever reorders WHICH already-pulled child occupies which already-decided queue
     * slot inside one parent's own batch; it never pulls more children from {@code children.of}
     * than the unchanged discovery-unit budget already allowed (no discovery work is expanded),
     * never changes a child's own depth or coverage (so depth- and coverage-based priority over
     * genuinely different-sized siblings is unaffected -- rotation only breaks TIES), and never
     * moves a child into a different parent's batch (so clipping, which is checked per child
     * against its own actual parent regardless of order, is unaffected).
     */
    public static <K> Plan<K> build(PortalPixelPolicy.Framebuffer framebuffer, Budget budget,
                                    Iterable<Projection<K>> roots, Children<K> children, Retain<K> retain,
                                    Function<Occurrence<K>, Object> siblingIdentity, ToIntFunction<Object> nextCursor) {
        Objects.requireNonNull(framebuffer);
        Objects.requireNonNull(budget);
        Objects.requireNonNull(roots);
        Objects.requireNonNull(children);
        Objects.requireNonNull(siblingIdentity);
        Objects.requireNonNull(nextCursor);
        boolean adaptive = retain != null;
        var queue = new PriorityQueue<QueueEntry<K>>(Comparator.<QueueEntry<K>>comparingInt(QueueEntry::depth)
                .thenComparing(Comparator.comparingDouble((QueueEntry<K> entry) ->
                        entry.projection.mask.coveredPixels()).reversed()).thenComparingInt(QueueEntry::order));
        var nodes = new ArrayList<Occurrence<K>>();
        var rendered = new ArrayList<Occurrence<K>>();
        var equivalent = new HashMap<Work<K>, Integer>();
        var rootBatch = enqueue(queue, roots, null, 1, 0, budget.discoveryUnits, null, nextCursor);
        int examined = rootBatch.next;
        boolean deferredDiscovery = rootBatch.deferred;
        long pixels = 0;
        while (!queue.isEmpty()) {
            var next = queue.remove();
            var projection = next.projection;
            var target = PortalPixelPolicy.target(framebuffer, projection.mask, next.depth);
            int id = nodes.size();
            int source = -1;
            Decision decision;
            if (target == null) decision = Decision.NOT_VISIBLE;
            else if (projection.availability != Availability.RESIDENT) decision = Decision.DEFERRED_LINK;
            else {
                var work = new Work<>(projection.work, projection.mask);
                Integer duplicate = equivalent.get(work);
                if (duplicate != null) {
                    // Shallower work with identical projected coverage has equal or better pixel density.
                    source = duplicate;
                    decision = Decision.REUSE;
                } else {
                    long remaining = budget.renderPixels - pixels;
                    if (target.pixels() <= remaining) {
                        equivalent.put(work, id);
                        pixels += target.pixels();
                        source = id;
                        decision = Decision.RENDER;
                    } else if (!adaptive) {
                        decision = Decision.DEFERRED_BUDGET;
                    } else {
                        // Reserve what already-admitted ancestors/siblings hold; a late-ordered node
                        // never forces them out. Instead, degrade its own resolution to whatever
                        // remains (bounded, never below a usable floor), or if even that floor does
                        // not fit, fall back to this exact branch's own still-valid prior content
                        // rather than a blank -- never another branch's, never stale.
                        var degraded = target.scaledToFit(Math.max(0, remaining));
                        if (remaining >= PortalPixelPolicy.Target.MIN_USABLE_PIXELS
                                && degraded.pixels() >= PortalPixelPolicy.Target.MIN_USABLE_PIXELS) {
                            target = degraded;
                            equivalent.put(work, id);
                            pixels += target.pixels();
                            source = id;
                            decision = Decision.RENDER;
                        } else if (retain.valid(projection)) {
                            source = id;
                            decision = Decision.RETAIN; // zero marginal pixel cost -- not added to `pixels`
                        } else {
                            decision = Decision.DEFERRED_BUDGET;
                        }
                    }
                }
            }
            var node = new Occurrence<>(id, next.parent, next.depth, projection, target, decision, source);
            nodes.add(node);
            if (decision != Decision.RENDER && decision != Decision.RETAIN) continue;
            rendered.add(node);
            // A retained node shows its own last-proven content as-is this frame; it does not get a
            // fresh discovery/render turn to explore further, so it cannot out-compete its own
            // siblings for the very budget it was just excused from.
            if (decision == Decision.RETAIN) continue;
            // A scheduled node may have cached children even if no new discovery slots remain.
            // Do not consult its supplier once exhausted; renderer can keep prior proven coverage.
            if (examined == budget.discoveryUnits) {
                deferredDiscovery = true;
                continue;
            }
            var batch = enqueue(queue, Objects.requireNonNull(children.of(node)), node, next.depth + 1,
                    examined, budget.discoveryUnits, siblingIdentity.apply(node), nextCursor);
            examined = batch.next;
            deferredDiscovery |= batch.deferred;
        }
        // A shared view may be needed by a different same-depth branch. Dependencies are not
        // necessarily depth-ordered, so produce a true iterative child-before-parent order.
        var order = compositingOrder(nodes, rendered);
        return new Plan<>(List.copyOf(nodes), order, pixels, examined, deferredDiscovery);
    }

    private record Batch(int next, boolean deferred) {}

    private static <K> Batch enqueue(PriorityQueue<QueueEntry<K>> queue, Iterable<Projection<K>> projections,
                                      Occurrence<K> parent, int depth, int used, int limit,
                                      Object siblingIdentityKey, ToIntFunction<Object> nextCursor) {
        int room = limit - used;
        List<Projection<K>> batch;
        boolean deferred;
        if (parent != null && projections instanceof List<?> fixed && !fixed.isEmpty()) {
            // The production supplier (branchChildren) already returns ONE finite, already-
            // materialized, already-bounded List -- its own size is known for free, with zero
            // extra iteration. Previously this method still only ever pulled that List's fixed
            // [0, room) PREFIX: any eligible sibling at or past index `room` could never enter the
            // graph at all under sustained discovery pressure, no matter how many calls passed --
            // not a lost tie, a permanent blind spot. A bounded circular WINDOW of the unchanged
            // size `room` (never larger -- no discovery-unit cost change), starting at a cursor
            // kept by the same stable parent/root scene identity used elsewhere, sweeps across the
            // full list over successive calls so every index eventually falls inside some window,
            // while never inspecting a non-List/lazy supplier this way (see the branch below) and
            // never reading more of this List than its own already-known, already-finite size.
            @SuppressWarnings("unchecked") // the Children<K> contract guarantees Projection<K> elements
            var list = (List<Projection<K>>) fixed;
            int n = list.size();
            int windowSize = Math.max(0, Math.min(room, n));
            int start = siblingIdentityKey == null ? 0 : Math.floorMod(nextCursor.applyAsInt(siblingIdentityKey), n);
            var window = new ArrayList<Projection<K>>(windowSize);
            for (int i = 0; i < windowSize; i++) window.add(Objects.requireNonNull(list.get((start + i) % n)));
            batch = window;
            deferred = windowSize < n;
        } else {
            // A genuinely lazy/unbounded supplier (or the literal-root batch, parent == null):
            // pull exactly the bounded prefix the discovery-unit cap allows, never more, and never
            // probe ahead to learn a size that may not exist -- the original, lazy-safe behavior.
            var iterator = projections.iterator();
            var prefix = new ArrayList<Projection<K>>(Math.max(0, room));
            while (prefix.size() < room && iterator.hasNext()) prefix.add(Objects.requireNonNull(iterator.next()));
            deferred = prefix.size() == room && iterator.hasNext();
            if (parent != null && prefix.size() > 1 && siblingIdentityKey != null) {
                int cursor = Math.floorMod(nextCursor.applyAsInt(siblingIdentityKey), prefix.size());
                if (cursor != 0) Collections.rotate(prefix, -cursor);
            }
            batch = prefix;
        }
        for (var projected : batch) {
            if (parent != null && !isWithin(projected.mask, parent.view.mask))
                throw new IllegalArgumentException("Child mask was not clipped to its parent");
            queue.add(new QueueEntry<>(parent == null ? -1 : parent.id, depth, used, projected));
            used++;
        }
        return new Batch(used, deferred);
    }

    private static boolean isWithin(PortalPixelPolicy.Mask child, PortalPixelPolicy.Mask parent) {
        if (child.coveredPixels() == 0) return true;
        double tolerance = 1e-7;
        return child.left() >= parent.left() - tolerance && child.top() >= parent.top() - tolerance
                && child.right() <= parent.right() + tolerance && child.bottom() <= parent.bottom() + tolerance
                && child.coveredPixels() <= parent.coveredPixels() + tolerance;
    }

    private static <K> List<Occurrence<K>> compositingOrder(List<Occurrence<K>> nodes, List<Occurrence<K>> rendered) {
        var order = topological(nodes, rendered);
        if (order.size() == rendered.size()) return order;
        // Remove only aliases in a strongly-connected component. A third branch
        // that depends on a resolved draw from a cycle still keeps its valid alias.
        int[] groups = feedbackGroups(nodes);
        for (int i = 0; i < nodes.size(); i++) {
            var node = nodes.get(i);
            if (node.decision == Decision.REUSE && node.parent >= 0 && groups[node.parent] == groups[node.source])
                nodes.set(i, new Occurrence<>(node.id, node.parent, node.depth, node.view, node.target,
                        Decision.DEFERRED_FEEDBACK, -1));
        }
        return topological(nodes, rendered);
    }

    private static int[] feedbackGroups(List<? extends Occurrence<?>> nodes) {
        // Iterative Kosaraju; only dependency identity matters here, never depth or size.
        var forward = new ArrayList<List<Integer>>(nodes.size());
        var backward = new ArrayList<List<Integer>>(nodes.size());
        for (int i = 0; i < nodes.size(); i++) {
            forward.add(new ArrayList<>());
            backward.add(new ArrayList<>());
        }
        for (var node : nodes) {
            if (node.parent < 0 || node.source < 0) continue;
            forward.get(node.parent).add(node.source);
            backward.get(node.source).add(node.parent);
        }
        var stack = new ArrayDeque<Integer>();
        var completed = new ArrayList<Integer>();
        var seen = new boolean[nodes.size()];
        for (var node : nodes) {
            if (seen[node.id]) continue;
            stack.push(node.id);
            while (!stack.isEmpty()) {
                int next = stack.pop();
                if (next < 0) {
                    completed.add(~next);
                } else if (!seen[next]) {
                    seen[next] = true;
                    stack.push(~next);
                    for (int child : forward.get(next)) if (!seen[child]) stack.push(child);
                }
            }
        }
        var component = new int[nodes.size()];
        Arrays.fill(component, -1);
        for (int i = completed.size() - 1; i >= 0; i--) {
            int next = completed.get(i);
            if (component[next] != -1) continue;
            component[next] = next;
            stack.push(next);
            while (!stack.isEmpty()) {
                for (int parent : backward.get(stack.pop())) if (component[parent] == -1) {
                    component[parent] = next;
                    stack.push(parent);
                }
            }
        }
        return component;
    }

    private static <K> List<Occurrence<K>> topological(List<Occurrence<K>> nodes, List<Occurrence<K>> rendered) {
        var parents = new ArrayList<List<Integer>>(nodes.size());
        var dependencies = new int[nodes.size()];
        for (int i = 0; i < nodes.size(); i++) parents.add(new ArrayList<>());
        for (var node : nodes) {
            if (node.parent < 0 || node.source < 0) continue;
            parents.get(node.source).add(node.parent);
            dependencies[node.parent]++;
        }
        var ready = new PriorityQueue<Occurrence<K>>(Comparator.<Occurrence<K>>comparingInt(Occurrence::depth)
                .reversed().thenComparingInt(Occurrence::id));
        for (var node : rendered) if (dependencies[node.id] == 0) ready.add(node);
        var result = new ArrayList<Occurrence<K>>(rendered.size());
        while (!ready.isEmpty()) {
            var node = ready.remove();
            result.add(node);
            for (int parent : parents.get(node.id)) if (--dependencies[parent] == 0) ready.add(nodes.get(parent));
        }
        return List.copyOf(result);
    }
}
