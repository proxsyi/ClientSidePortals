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
        System.out.println("PIP policy passed: native/deep resolution, 3/5/8 and 2048 levels, clipped masks, branches, feedback, budgets and exact leases");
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
