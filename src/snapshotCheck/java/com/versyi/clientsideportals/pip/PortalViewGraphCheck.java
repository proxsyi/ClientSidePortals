package com.versyi.clientsideportals.pip;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.versyi.clientsideportals.pip.PortalViewGraph.Availability.*;
import static com.versyi.clientsideportals.pip.PortalViewGraph.Decision.*;

public final class PortalViewGraphCheck {
    private static final PortalPixelPolicy.Framebuffer UHD = new PortalPixelPolicy.Framebuffer(3840, 2160);
    private static final PortalPixelPolicy.Mask FULL = mask(3840, 2160);

    public static void main(String[] args) {
        ladders();
        clipping();
        branches();
        cycles();
        budgets();
        leases();
        fairness();
        rootFairness();
        crossParentFairness();
        bothGuardsTogether();
        discoveryTailWindow();
        System.out.println("PIP policy passed: native/deep resolution, 3/5/8 and 2048 levels, clipped masks, branches, feedback, budgets, exact leases and fair refresh turns");
    }

    private static void ladders() {
        int[] expected = {2160, 2160, 1440, 1080, 720, 540, 360, 270};
        for (int count : new int[] {3, 5, 8}) {
            var plan = PortalViewGraph.build(UHD, new PortalViewGraph.Budget(100_000_000, 64),
                    List.of(view(1, FULL)), parent -> parent.depth() < count
                            ? List.of(view(parent.depth() + 1, FULL)) : List.of());
            require(plan.occurrences().size() == count && plan.renderOrder().size() == count,
                    "all physically visible levels represented, no fixed 3/5/8 limit");
            for (int i = 0; i < count; i++) {
                var node = plan.occurrences().get(i);
                require(node.target().height() == expected[i] && node.decision() == RENDER
                        && plan.renderOrder().get(count - 1 - i).id() == node.id(), "ladder and postorder at " + i);
            }
        }
        var hd = new PortalPixelPolicy.Framebuffer(1920, 1080);
        require(PortalPixelPolicy.target(hd, mask(1920, 1080), 3).equals(new PortalPixelPolicy.Target(1280, 720))
                && PortalPixelPolicy.target(hd, mask(1920, 1080), 5).height() == 360, "ladder scales to physical viewport");
        var tiny = new PortalPixelPolicy.Framebuffer(32, 32);
        var deep = PortalViewGraph.build(tiny, new PortalViewGraph.Budget(100_000, 4096),
                List.of(view(1, mask(32, 32))), parent -> parent.depth() < 2048
                        ? List.of(view(parent.depth() + 1, mask(32, 32))) : List.of());
        require(deep.renderOrder().size() == 2048 && deep.renderOrder().getFirst().target().pixels() == 1,
                "visible deep work remains eligible even after scaling below one target pixel without Java recursion");
    }

    private static void clipping() {
        var fractional = new PortalPixelPolicy.Mask(175.75, 38.1, 220.2, 60.8, 630);
        require(PortalPixelPolicy.target(UHD, fractional, 1).equals(new PortalPixelPolicy.Target(46, 23))
                && PortalPixelPolicy.target(UHD, fractional, 2).equals(new PortalPixelPolicy.Target(46, 23)),
                "first two use physical pixel cells touched by the projected clip");
        require(PortalPixelPolicy.target(UHD, fractional, 7).equals(new PortalPixelPolicy.Target(46, 23)),
                "already small clipped view is not made blurry merely because it is deep");
        var holes = new PortalPixelPolicy.Mask(3, 3, 90, 90, .9);
        require(PortalPixelPolicy.target(UHD, holes, 2) == null, "projected coverage, not extent, decides subpixel");
        var clearlyVisibleSliver = new PortalPixelPolicy.Mask(0, 0, .4, 11, 3.5);
        require(PortalPixelPolicy.target(UHD, clearlyVisibleSliver, 2).width() == 1, "visible thin sliver survives");
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(20_000, 10),
                List.of(view("parent", mask(20, 20))), parent -> parent.depth() == 1
                        ? List.of(view("invisible", holes(20, 20)), view("surface", mask(2, 2)),
                        new PortalViewGraph.Projection<>("loading", mask(1, 2), PREPARING)) : List.of());
        require(plan.occurrences().stream().filter(PortalViewGraph.Occurrence::terminal).count() == 1
                && plan.occurrences().stream().anyMatch(n -> n.decision() == DEFERRED_LINK && !n.terminal()),
                "unready visible links are deferred, not terminal");
        try {
            PortalViewGraph.build(frame, new PortalViewGraph.Budget(20_000, 10),
                    List.of(view("parent", mask(20, 20))), parent -> List.of(view("bad child", mask(40, 40))));
            throw new AssertionError("Unclipped child was accepted");
        } catch (IllegalArgumentException expected) { }
    }

    private static void branches() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var projected = mask(100, 100);
        var shared = mask(50, 40);
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(100_000, 20),
                List.of(view("a", projected), view("b", projected)), node -> switch (node.view().work()) {
                    case "a", "b" -> List.of(view("shared", shared));
                    case "shared" -> List.of(view("leaf", mask(29, 15)));
                    default -> List.of();
                });
        require(plan.renderOrder().size() == 4 && plan.occurrences().size() == 5
                && plan.occurrences().stream().filter(node -> node.decision() == REUSE).count() == 1,
                "two independent branches share strictly identical projected work");
        require(plan.renderOrder().subList(0, 2).stream().map(n -> n.view().work()).toList()
                .equals(List.of("leaf", "shared")), "child composites before both parents");
        require(Set.copyOf(plan.renderOrder().subList(2, 4).stream().map(n -> n.view().work()).toList())
                .equals(Set.of("a", "b")), "both independent parents remain present");
    }

    private static void cycles() {
        var frame = new PortalPixelPolicy.Framebuffer(32, 32);
        var visible = mask(20, 20);
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(10_000, 100_000),
                List.of(view("a", visible), view("b", visible)), n -> List.of(
                        view(n.view().work().equals("a") ? "b" : "a", visible)));
        require(plan.renderOrder().size() == 2 && plan.occurrences().size() == 4
                && plan.occurrences().stream().filter(n -> n.decision() == DEFERRED_FEEDBACK && !n.terminal()).count() == 2,
                "cross-branch self-dependencies defer both unsafe alias edges, with no traversal cutoff");
        var leaf = PortalViewGraph.build(frame, new PortalViewGraph.Budget(10_000, 100),
                List.of(view("a", visible), view("b", visible), view("unrelated viewer", visible)),
                n -> List.of(view(n.view().work().equals("a") ? "b" : "a", visible)));
        require(leaf.occurrences().stream().filter(n -> n.decision() == REUSE).count() == 1
                && leaf.renderOrder().getLast().view().work().equals("unrelated viewer"),
                "a valid consumer outside the cycle retains its alias and compositing order");
        var self = PortalViewGraph.build(frame, new PortalViewGraph.Budget(10_000, 100_000),
                List.of(view("self", visible)), ignored -> List.of(view("self", visible)));
        require(self.examined() == 2 && self.renderedPixels() == 400
                && self.occurrences().getLast().decision() == DEFERRED_FEEDBACK, "exact ancestor cycle bounded to one draw");
        var shrinking = PortalViewGraph.build(frame, new PortalViewGraph.Budget(10_000, 20),
                List.of(view("same geometry, different projected clip", visible)), parent -> {
                    double side = parent.view().mask().right() * .49;
                    return List.of(view("same geometry, different projected clip", mask(side, side)));
                });
        require(shrinking.renderOrder().size() >= 4 && shrinking.occurrences().getLast().terminal(),
                "a shrinking recursion stays eligible until its supplied coverage is genuinely subpixel");
    }

    private static void budgets() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(200, 10),
                List.of(view("a", mask(10, 10)), view("b", mask(10, 10))), ignored -> List.of(view("cheap", mask(4, 4))));
        require(plan.renderedPixels() == 200 && plan.renderOrder().size() == 2
                && plan.occurrences().stream().filter(n -> n.decision() == DEFERRED_BUDGET && !n.terminal()).count() == 2,
                "strict per-frame pixel budget defers smaller/deeper work rather than blurring near work");
        var pulls = new AtomicInteger();
        Iterable<PortalViewGraph.Projection<Integer>> endless = () -> new java.util.Iterator<>() {
            @Override public boolean hasNext() { return true; }
            @Override public PortalViewGraph.Projection<Integer> next() { return view(pulls.incrementAndGet(), mask(1, 1)); }
        };
        var bounded = PortalViewGraph.build(frame, new PortalViewGraph.Budget(100, 27), endless, ignored -> List.of());
        require(bounded.examined() == 27 && pulls.get() == 27 && bounded.discoveryDeferred(),
                "lazy discovery is capped by its per-frame budget even for a malicious/unending supplier");
    }

    private static void fairness() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var midMask = mask(40, 40);
        var laneMask = mask(10, 10);
        // One depth-2 node hosting 4 identical depth-3 siblings -- exactly the demonstrated bug's
        // shape: several equal-depth siblings under the same node, all genuinely visible and
        // within THIS graph's own (generous) discovery/pixel budget, so every one is a real
        // RENDER decision here -- contention lives entirely in a second, tighter guard outside
        // this graph (a caller re-measuring real/full extent), which is exactly what
        // fairAdmissionOrder exists to coordinate.
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 100),
                List.of(view("root", mask(100, 100))), parent -> switch (parent.view().work()) {
                    case "root" -> List.of(view("mid", midMask));
                    case "mid" -> List.of(view("lane-0", laneMask), view("lane-1", laneMask),
                            view("lane-2", laneMask), view("lane-3", laneMask));
                    default -> List.of();
                });
        require(plan.occurrences().stream().filter(n -> n.decision() == RENDER).count() == 6,
                "root, mid and all four lanes are genuine RENDER decisions in this graph's own budget");

        // Simulate a second, tighter guard that can only admit 3 of the 4 lanes per call (the
        // exact "fourth lane" shape, over successive calls on an unchanged scene -- the graph is
        // built once above and never rebuilt, matching "under unchanged camera/scene state").
        // Without fairAdmissionOrder, the graph's own fixed priority order always drops the same
        // lane forever. With it, a persisted cursor keyed by a stable parent identity must rotate
        // who is dropped so every lane is admitted within a bounded number of calls.
        var midIdentity = new Object(); // stands in for a real, frame-stable cached edge/identity
        var cursors = new java.util.HashMap<Object, Integer>();
        java.util.function.IntFunction<Object> parentIdentity = parentId ->
                "mid".equals(plan.occurrences().get(parentId).view().work()) ? midIdentity : null;
        java.util.function.ToIntFunction<Object> nextCursor = identity ->
                cursors.merge(identity, 1, Integer::sum) - 1;

        var everAdmitted = new java.util.HashSet<Object>();
        var droppedEachCall = new java.util.ArrayList<Object>();
        for (int tick = 0; tick < 8; tick++) {
            var order = PortalViewGraph.fairAdmissionOrder(plan.occurrences(), parentIdentity, nextCursor);
            var lanes = order.stream().filter(n -> n.parent() >= 0
                    && "mid".equals(plan.occurrences().get(n.parent()).view().work())).toList();
            require(lanes.size() == 4, "all four lanes still present, only reordered -- none invented, none lost");
            require(Set.copyOf(lanes.stream().map(n -> n.view().work()).toList())
                    .equals(Set.of("lane-0", "lane-1", "lane-2", "lane-3")),
                    "the rotated set is exactly the original four lanes -- no neighbor-tile substitution");
            for (int i = 0; i < 3; i++) everAdmitted.add(lanes.get(i).view().work());
            droppedEachCall.add(lanes.get(3).view().work());
        }
        require(everAdmitted.size() == 4, "every equal-depth sibling under the same node got a refresh "
                + "turn within a bounded number of calls -- the fourth-lane-never-renders gap is closed");
        require(java.util.Set.copyOf(droppedEachCall).size() > 1,
                "the dropped slot itself rotates -- it is not the same lane losing identically forever");

        // An uncontended group (root's own single "mid" child) or a group whose parent has no
        // stable identity yet must pass straight through unchanged -- never touched, never crash.
        var singleChild = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 100),
                List.of(view("solo-root", mask(100, 100))), parent -> "solo-root".equals(parent.view().work())
                        ? List.of(view("only-child", laneMask)) : List.of());
        var untouched = PortalViewGraph.fairAdmissionOrder(singleChild.occurrences(), ignored -> null, ignored -> 0);
        require(untouched.equals(singleChild.occurrences()),
                "an uncontended group or an unresolvable parent identity passes through byte-for-byte unchanged");
    }

    private static void rootFairness() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var rootMask = mask(10, 10);
        var laneMask = mask(10, 10);
        // Four equal depth-2 lanes directly under the LITERAL root -- the exact residual gap this
        // round closes: the root occurrence has no cached per-branch edge of its own, so its own
        // children need a stable SCENE identity supplied by the caller instead of an occurrence-
        // local one. This graph's own render-pixel budget (100 root + 3*100 lanes = 400) fits
        // exactly three of the four lanes -- the first admission guard, contended on its own,
        // with no second guard involved at all.
        Object rootScene = new Object(); // stands in for a real, frame-stable root Active identity
        var cursors = new java.util.HashMap<Object, Integer>();
        java.util.function.Function<PortalViewGraph.Occurrence<String>, Object> identity =
                occurrence -> occurrence.depth() == 1 ? rootScene : null;
        java.util.function.ToIntFunction<Object> nextCursor = key -> cursors.merge(key, 1, Integer::sum) - 1;
        PortalViewGraph.Children<String> fourLanes = parent -> "root".equals(parent.view().work())
                ? List.of(view("lane-0", laneMask), view("lane-1", laneMask),
                        view("lane-2", laneMask), view("lane-3", laneMask))
                : List.of();

        var everRendered = new java.util.HashSet<String>();
        for (int tick = 0; tick < 8; tick++) {
            var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(400, 100),
                    List.of(view("root", rootMask)), fourLanes, null, identity, nextCursor);
            var lanes = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
            require(lanes.size() == 4, "all four root-level lanes are still discovered every single build");
            var rendered = lanes.stream().filter(n -> n.decision() == RENDER).map(n -> n.view().work()).toList();
            require(rendered.size() == 3, "exactly three of the four fit this graph's own tight render budget");
            everRendered.addAll(rendered);
        }
        require(everRendered.size() == 4, "every literal-root sibling lane got a refresh turn within a "
                + "bounded number of builds -- root-level starvation, the depth-three fix's own named "
                + "residual gap, is closed");

        // Without a resolvable identity (the unmodified 5-arg overload never supplies one), the
        // SAME scenario keeps deterministically starving the SAME lane forever -- proving the
        // rotation above, not some unrelated change, is what actually closes the gap.
        var withoutIdentity = new java.util.HashSet<String>();
        for (int tick = 0; tick < 8; tick++) {
            var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(400, 100),
                    List.of(view("root", rootMask)), fourLanes);
            withoutIdentity.addAll(plan.occurrences().stream()
                    .filter(n -> n.parent() == 0 && n.decision() == RENDER).map(n -> n.view().work()).toList());
        }
        require(withoutIdentity.size() == 3, "the graph's original, unmodified overload (no fairness "
                + "opt-in) keeps starving the identical lane forever every single build");
    }

    private static void crossParentFairness() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var laneMask = mask(10, 10);
        var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 100),
                List.of(view("root", mask(100, 100))), parent -> switch ((String) parent.view().work()) {
                    case "root" -> List.of(view("parent-0", laneMask), view("parent-1", laneMask),
                            view("parent-2", laneMask), view("parent-3", laneMask));
                    case "parent-0" -> List.of(view("child-0", laneMask));
                    case "parent-1" -> List.of(view("child-1", laneMask));
                    case "parent-2" -> List.of(view("child-2", laneMask));
                    case "parent-3" -> List.of(view("child-3", laneMask));
                    default -> List.of();
                });
        var children = plan.occurrences().stream().filter(n -> n.depth() == 3).toList();
        require(children.size() == 4 && children.stream().map(PortalViewGraph.Occurrence::parent).distinct().count() == 4,
                "the four contending depth-three views belong to four different admitted parents");

        var cursors = new java.util.HashMap<Integer, Integer>();
        java.util.function.ToIntFunction<Integer> nextCursor = depth -> cursors.merge(depth, 1, Integer::sum) - 1;
        var stableOrder = (java.util.function.ToLongFunction<PortalViewGraph.Occurrence<String>>) occurrence ->
                Long.parseLong(((String) occurrence.view().work()).substring(
                        ((String) occurrence.view().work()).lastIndexOf('-') + 1));
        var equalCost = (java.util.function.ToLongFunction<PortalViewGraph.Occurrence<String>>) ignored -> 100L;
        var everAdmitted = new java.util.HashSet<String>();
        for (int tick = 0; tick < 8; tick++) {
            var frameOccurrences = new java.util.ArrayList<>(plan.occurrences());
            if ((tick & 1) != 0) java.util.Collections.reverse(frameOccurrences); // discovery order can drift per frame
            var order = PortalViewGraph.fairDepthAdmissionOrder(frameOccurrences, nextCursor, stableOrder, equalCost);
            var orderedChildren = order.stream().filter(n -> n.depth() == 3).toList();
            require(orderedChildren.size() == 4
                    && Set.copyOf(orderedChildren.stream().map(n -> n.view().work()).toList())
                            .equals(Set.of("child-0", "child-1", "child-2", "child-3")),
                    "cross-parent rotation changes order only; all original child occurrences remain");
            // Model the observed real-extent guard: only one depth-three child fits each frame.
            everAdmitted.add((String) orderedChildren.getFirst().view().work());
        }
        require(everAdmitted.size() == 4,
                "each equal-depth child across distinct parents eventually wins the real-extent budget");

        var untouched = PortalViewGraph.fairDepthAdmissionOrder(plan.occurrences(), ignored -> 0, stableOrder, equalCost);
        require(untouched.equals(plan.occurrences()), "zero-cursor ordering remains deterministic");
        var unevenCosts = PortalViewGraph.fairDepthAdmissionOrder(plan.occurrences(), ignored -> 0,
                stableOrder, stableOrder);
        require(unevenCosts.equals(plan.occurrences()),
                "cross-parent fairness leaves unequal real-extent priorities in their original order");

        // Mixed demand at one shared depth must rotate the tied pair within its original slots
        // while leaving every distinct-demand candidate exactly where it was. A single unequal
        // candidate must not disable fairness for an otherwise-starved equal-demand pair.
        var mixedDemandCursors = new java.util.HashMap<Integer, Integer>();
        java.util.function.ToIntFunction<Integer> nextMixedDemandCursor = depth ->
                mixedDemandCursors.merge(depth, 1, Integer::sum) - 1;
        var mixedDemand = (java.util.function.ToLongFunction<PortalViewGraph.Occurrence<String>>) occurrence ->
                switch ((String) occurrence.view().work()) {
                    case "child-0", "child-2" -> 100L;
                    case "child-1" -> 200L;
                    case "child-3" -> 300L;
                    default -> throw new AssertionError("Unexpected mixed-demand candidate: " + occurrence.view().work());
                };
        var firstMixedOrder = PortalViewGraph.fairDepthAdmissionOrder(children, nextMixedDemandCursor,
                stableOrder, mixedDemand).stream().map(n -> n.view().work()).toList();
        var secondMixedOrder = PortalViewGraph.fairDepthAdmissionOrder(children, nextMixedDemandCursor,
                stableOrder, mixedDemand).stream().map(n -> n.view().work()).toList();
        require(firstMixedOrder.equals(List.of("child-0", "child-1", "child-2", "child-3"))
                        && secondMixedOrder.equals(List.of("child-2", "child-1", "child-0", "child-3")),
                "same-depth equal-demand pair rotates within its original slots without moving unequal demands: "
                        + firstMixedOrder + " -> " + secondMixedOrder);
    }

    private static void bothGuardsTogether() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var rootMask = mask(10, 10);
        var laneMask = mask(10, 10);
        PortalViewGraph.Children<String> fourLanes = parent -> "root".equals(parent.view().work())
                ? List.of(view("lane-0", laneMask), view("lane-1", laneMask),
                        view("lane-2", laneMask), view("lane-3", laneMask))
                : List.of();
        Object identity = new Object(); // one shared stable identity for the one sibling group,
                                         // exactly as production keys both guards off the same edge/scene
        var discoveryCursors = new java.util.HashMap<Object, Integer>();
        var admitCursors = new java.util.HashMap<Object, Integer>();
        java.util.function.ToIntFunction<Object> nextDiscoveryCursor =
                key -> discoveryCursors.merge(key, 1, Integer::sum) - 1;
        java.util.function.ToIntFunction<Object> nextAdmitCursor = key -> admitCursors.merge(key, 1, Integer::sum) - 1;

        // Correct production shape: two INDEPENDENT cursors for the same identity, one per guard,
        // both guards genuinely contended on the identical sibling group in the identical tick.
        var discoveryAdmitted = new java.util.HashSet<String>();
        var secondGuardAdmitted = new java.util.HashSet<String>();
        for (int tick = 0; tick < 8; tick++) {
            // First guard: this graph's own render-pixel budget fits only three of the four.
            var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(400, 100),
                    List.of(view("root", rootMask)), fourLanes, null,
                    occurrence -> occurrence.depth() == 1 ? identity : null, nextDiscoveryCursor);
            var firstGuardRendered = plan.occurrences().stream()
                    .filter(n -> n.parent() == 0 && n.decision() == RENDER).map(n -> n.view().work()).toList();
            require(firstGuardRendered.size() == 3, "first guard's own tight render budget still only fits three");
            discoveryAdmitted.addAll(firstGuardRendered);

            // Second guard, same tick, same stable identity, its OWN independent cursor: a
            // generous graph-level budget (all four are genuine RENDER decisions here) with a
            // separate, tighter simulated real-extent budget admitting only three -- exactly the
            // "both guards hit in the same tick, same sibling group" shape.
            var secondGuardPlan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 100),
                    List.of(view("root", rootMask)), fourLanes);
            var order = PortalViewGraph.fairAdmissionOrder(secondGuardPlan.occurrences(),
                    id -> id == 0 ? identity : null, nextAdmitCursor);
            var lanes = order.stream().filter(n -> n.parent() == 0).toList();
            secondGuardAdmitted.addAll(lanes.stream().limit(3).map(n -> n.view().work()).toList());
        }
        require(discoveryAdmitted.size() == 4, "first guard gives every lane a refresh turn even while "
                + "the second guard is simultaneously contended on the identical sibling group");
        require(secondGuardAdmitted.size() == 4, "second guard gives every lane a refresh turn too -- "
                + "neither guard's rotation is starved by the other sharing the same parent identity");

        // Negative control: proves WHY the two cursors must stay independent, not merely asserts
        // it. If both guards wrongly shared one counter for the same identity, each tick advances
        // it twice; on this even-sized (4) group that only ever visits its two EVEN rotation
        // offsets, so half the group can never lead either guard, exactly re-creating starvation.
        var staticPlan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 100),
                List.of(view("root", rootMask)), fourLanes);
        var sharedCursors = new java.util.HashMap<Object, Integer>();
        java.util.function.ToIntFunction<Object> sharedCursor = key -> sharedCursors.merge(key, 1, Integer::sum) - 1;
        var leadersWithSharedCursor = new java.util.HashSet<String>();
        for (int tick = 0; tick < 8; tick++) {
            PortalViewGraph.fairAdmissionOrder(staticPlan.occurrences(), id -> id == 0 ? identity : null, sharedCursor);
            var order = PortalViewGraph.fairAdmissionOrder(staticPlan.occurrences(),
                    id -> id == 0 ? identity : null, sharedCursor);
            leadersWithSharedCursor.add(order.stream().filter(n -> n.parent() == 0)
                    .findFirst().orElseThrow().view().work());
        }
        require(leadersWithSharedCursor.size() < 4, "sharing one cursor between two guards on the same "
                + "even-sized group demonstrably re-correlates and starves half the group -- proves why "
                + "production keeps the two cursors independent, not merely asserts it");
    }

    private static void discoveryTailWindow() {
        var frame = new PortalPixelPolicy.Framebuffer(100, 100);
        var rootMask = mask(10, 10); // depth 1, costs 1 discovery unit, tiny render-pixel cost
        var tiedMask = mask(5, 5); // every sibling below tied on coverage -- pure index/order defect

        // The exact named shape: ONE remaining discovery slot per call ("one remaining slot never
        // advances"), a real production-shaped bounded List of FOUR eligible siblings -- longer
        // than that one slot. Before this fix, enqueue() only ever pulled the list's fixed [0,1)
        // prefix: sibling indices 1, 2 and 3 could never even enter the graph, no matter how many
        // calls passed, under this exact sustained one-slot-per-call pressure.
        {
            Object identity = new Object();
            var cursors = new java.util.HashMap<Object, Integer>();
            java.util.function.ToIntFunction<Object> nextCursor = key -> cursors.merge(key, 1, Integer::sum) - 1;
            PortalViewGraph.Children<String> fourTied = parent -> "root".equals(parent.view().work())
                    ? List.of(view("s0", tiedMask), view("s1", tiedMask), view("s2", tiedMask), view("s3", tiedMask))
                    : List.of();
            var everDiscovered = new java.util.HashSet<String>();
            for (int tick = 0; tick < 8; tick++) {
                // discoveryUnits=2: 1 for the root itself, exactly 1 remaining slot for its children.
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 2),
                        List.of(view("root", rootMask)), fourTied, null,
                        occurrence -> occurrence.depth() == 1 ? identity : null, nextCursor);
                var siblings = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
                require(siblings.size() == 1, "one discovery slot per call still enqueues exactly one sibling");
                everDiscovered.addAll(siblings.stream().map(n -> n.view().work()).toList());
            }
            require(everDiscovered.size() == 4, "all four siblings are eventually discovered across "
                    + "successive one-slot-per-call builds -- the demonstrated prefix blind spot is closed");

            // Without a resolvable identity (the plain, unmodified overload), the ORIGINAL fixed-
            // prefix behavior is unchanged: the same single sibling (list index 0) is the only one
            // ever discovered, forever -- proving the window above, not an unrelated change, closed it.
            var withoutIdentity = new java.util.HashSet<String>();
            for (int tick = 0; tick < 8; tick++) {
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 2),
                        List.of(view("root", rootMask)), fourTied);
                withoutIdentity.addAll(plan.occurrences().stream()
                        .filter(n -> n.parent() == 0).map(n -> n.view().work()).toList());
            }
            require(withoutIdentity.size() == 1, "the unmodified overload keeps discovering only the "
                    + "identical first-index sibling forever -- confirms the window is what closed the gap");
        }

        // A cap smaller than the list but wider than one slot (room=2, six eligible siblings) --
        // the general case, not just the one-slot edge.
        {
            Object identity = new Object();
            var cursors = new java.util.HashMap<Object, Integer>();
            java.util.function.ToIntFunction<Object> nextCursor = key -> cursors.merge(key, 1, Integer::sum) - 1;
            PortalViewGraph.Children<String> sixTied = parent -> "root".equals(parent.view().work())
                    ? List.of(view("s0", tiedMask), view("s1", tiedMask), view("s2", tiedMask),
                            view("s3", tiedMask), view("s4", tiedMask), view("s5", tiedMask))
                    : List.of();
            var everDiscovered = new java.util.HashSet<String>();
            for (int tick = 0; tick < 8; tick++) {
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 3),
                        List.of(view("root", rootMask)), sixTied, null,
                        occurrence -> occurrence.depth() == 1 ? identity : null, nextCursor);
                var siblings = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
                require(siblings.size() == 2, "two remaining discovery slots per call still enqueue exactly two");
                everDiscovered.addAll(siblings.stream().map(n -> n.view().work()).toList());
            }
            require(everDiscovered.size() == 6, "all six siblings are eventually discovered within a "
                    + "bounded number of two-slot-per-call builds");
        }

        // Successive membership changes: the underlying list's own size and content change across
        // calls (as a real visible set does), on the SAME identity/cursor. Must never crash, never
        // exceed the per-call cap regardless of the current list's size, and still make eventual
        // progress across whichever members are actually present on a given call.
        {
            Object identity = new Object();
            var cursors = new java.util.HashMap<Object, Integer>();
            java.util.function.ToIntFunction<Object> nextCursor = key -> cursors.merge(key, 1, Integer::sum) - 1;
            var shrunk = List.of(view("m0", tiedMask), view("m1", tiedMask), view("m2", tiedMask));
            var grown = List.of(view("m0", tiedMask), view("m1", tiedMask), view("m2", tiedMask),
                    view("m3", tiedMask), view("m4", tiedMask));
            var everDiscovered = new java.util.HashSet<String>();
            for (int tick = 0; tick < 10; tick++) {
                var current = tick % 2 == 0 ? shrunk : grown;
                PortalViewGraph.Children<String> changing = parent -> "root".equals(parent.view().work())
                        ? current : List.of();
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 3),
                        List.of(view("root", rootMask)), changing, null,
                        occurrence -> occurrence.depth() == 1 ? identity : null, nextCursor);
                var siblings = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
                require(siblings.size() == 2, "the per-call cap is respected regardless of the "
                        + "current list's own size shrinking or growing between calls");
                everDiscovered.addAll(siblings.stream().map(n -> n.view().work()).toList());
            }
            require(everDiscovered.containsAll(Set.of("m0", "m1", "m2")),
                    "every member present on every call is eventually discovered despite the list changing size");
        }

        // Priority for different depths, and within a swept window, is unaffected: a genuinely
        // higher-coverage sibling among those actually pulled into a window still wins render-
        // budget admission over its tied-or-lower neighbors, and a shallower, unrelated depth-1
        // node is still admitted strictly before any depth-2 child regardless of window position.
        {
            Object identity = new Object();
            var cursors = new java.util.HashMap<Object, Integer>();
            java.util.function.ToIntFunction<Object> nextCursor = key -> cursors.merge(key, 1, Integer::sum) - 1;
            var bigMask = mask(9, 9); // strictly more coverage than tiedMask (5x5)
            PortalViewGraph.Children<String> mixed = parent -> "root".equals(parent.view().work())
                    ? List.of(view("small-0", tiedMask), view("small-1", tiedMask),
                            view("big", bigMask), view("small-2", tiedMask))
                    : List.of();
            boolean sawBigWithASibling = false;
            for (int tick = 0; tick < 8 && !sawBigWithASibling; tick++) {
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 3),
                        List.of(view("root", rootMask)), mixed, null,
                        occurrence -> occurrence.depth() == 1 ? identity : null, nextCursor);
                require(plan.occurrences().get(0).depth() == 1 && plan.occurrences().get(0).view().work().equals("root"),
                        "the literal root is still admitted before any of its children regardless of window position");
                var siblings = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
                require(siblings.size() == 2, "the cap still only enqueues two of the four this call");
                if (siblings.stream().anyMatch(n -> n.view().work().equals("big"))) {
                    sawBigWithASibling = true;
                    require(siblings.get(0).view().work().equals("big"),
                            "once pulled into a window, strictly higher coverage still wins the queue's own "
                                    + "depth-then-coverage order over a tied/lower sibling -- windowing never "
                                    + "overrides the comparator, it only changes who is even offered to it");
                }
            }
            require(sawBigWithASibling, "the higher-coverage sibling is eventually swept into a window "
                    + "within a bounded number of calls, so its priority could actually be exercised");
        }

        // Both guards together, with a list LONGER than the first guard's own per-call room: the
        // second guard (fairAdmissionOrder) only ever sees whatever the first guard's window let
        // through on a given call, and still fairly rotates admission among exactly that subset.
        {
            Object identity = new Object();
            var discoveryCursors = new java.util.HashMap<Object, Integer>();
            var admitCursors = new java.util.HashMap<Object, Integer>();
            java.util.function.ToIntFunction<Object> nextDiscoveryCursor =
                    key -> discoveryCursors.merge(key, 1, Integer::sum) - 1;
            java.util.function.ToIntFunction<Object> nextAdmitCursor =
                    key -> admitCursors.merge(key, 1, Integer::sum) - 1;
            PortalViewGraph.Children<String> sixTied = parent -> "root".equals(parent.view().work())
                    ? List.of(view("t0", tiedMask), view("t1", tiedMask), view("t2", tiedMask),
                            view("t3", tiedMask), view("t4", tiedMask), view("t5", tiedMask))
                    : List.of();
            var discoveredEver = new java.util.HashSet<String>();
            var admittedEver = new java.util.HashSet<String>();
            for (int tick = 0; tick < 8; tick++) {
                var plan = PortalViewGraph.build(frame, new PortalViewGraph.Budget(1_000_000, 3),
                        List.of(view("root", rootMask)), sixTied, null,
                        occurrence -> occurrence.depth() == 1 ? identity : null, nextDiscoveryCursor);
                var discoveredThisTick = plan.occurrences().stream().filter(n -> n.parent() == 0).toList();
                discoveredEver.addAll(discoveredThisTick.stream().map(n -> n.view().work()).toList());
                var order = PortalViewGraph.fairAdmissionOrder(plan.occurrences(),
                        parentId -> parentId == 0 ? identity : null, nextAdmitCursor);
                var admittedThisTick = order.stream().filter(n -> n.parent() == 0).toList();
                require(admittedThisTick.size() == discoveredThisTick.size(),
                        "the second guard never sees more siblings than the first guard's window discovered");
                admittedEver.addAll(admittedThisTick.stream().map(n -> n.view().work()).toList());
            }
            require(discoveredEver.size() == 6, "first guard's window reaches every sibling across ticks");
            require(admittedEver.size() == 6, "second guard rotates fairly over whichever subset each "
                    + "tick's window produced, and across ticks still reaches every sibling too");
        }
    }

    private static void leases() {
        var identity = new PortalLease.Identity<>("world-instance", "overworld:exact tiles", "nether:exact tiles", "snapshot-r5");
        Object resource = new Object();
        var lease = new PortalLease<>(identity, resource);
        require(!lease.retain(identity, false) && lease.retain(identity, true), "only a presented exact scene is held");
        require(lease.retireIfInvalid(null, false, false).isEmpty() && lease.resource().orElseThrow() == resource,
                "an unknown or offscreen aperture does not evict");
        require(!lease.rebind(identity, false, true) && !lease.rebind(identity, true, false)
                && !lease.rebind(new PortalLease.Identity<>("other world", identity.source(), identity.destination(),
                        identity.revision()), true, true)
                && !lease.rebind(new PortalLease.Identity<>(identity.worldScope(), identity.source(), identity.destination(),
                        "snapshot-r6"), true, true),
                "scope, revision, authoritative arrival and known exact live geometry constrain rebind");
        require(lease.rebind(identity, true, true) && lease.resource().orElseThrow() == resource
                && lease.state() == PortalLease.State.LIVE, "successful hold and rebind preserve resource identity");
        require(lease.retireIfInvalid(identity, false, true).orElseThrow() == resource
                && lease.retire().isEmpty(), "retire returns native ownership once for deferred cleanup");
    }

    private static PortalPixelPolicy.Mask mask(double width, double height) {
        return new PortalPixelPolicy.Mask(0, 0, width, height, width * height);
    }

    private static PortalPixelPolicy.Mask holes(double width, double height) {
        return new PortalPixelPolicy.Mask(0, 0, width, height, .49);
    }

    private static <K> PortalViewGraph.Projection<K> view(K key, PortalPixelPolicy.Mask mask) {
        return new PortalViewGraph.Projection<>(key, mask, RESIDENT);
    }

    private static void require(boolean condition, String invariant) {
        if (!condition) throw new AssertionError(invariant);
    }
}
