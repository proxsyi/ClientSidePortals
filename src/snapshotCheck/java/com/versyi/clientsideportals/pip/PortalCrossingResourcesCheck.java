package com.versyi.clientsideportals.pip;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.versyi.clientsideportals.pip.PortalCrossingResources.Presented;
import static com.versyi.clientsideportals.pip.PortalCrossingResources.Resource;

public final class PortalCrossingResourcesCheck {
    private PortalCrossingResourcesCheck() {}

    public static void verify() {
        var fence = new ArrayDeque<Runnable>();
        var destroyed = new ArrayList<String>();
        var scope = new Object();
        var exact = new PortalLease.Identity<>(scope, "outer exact tiles", "native spawn and child tiles", 8L);
        var dirty = new PortalLease.Identity<>(scope, exact.source(), exact.destination(), 9L);
        var wrong = new PortalLease.Identity<>(scope, exact.source(), "changed spawn or same-name different tiles", 8L);
        var other = new PortalLease.Identity<>(new Object(), exact.source(), exact.destination(), 8L);
        var child = resource("child-scene/meshes", fence, destroyed);
        var grand = resource("grandchild-scene/meshes", fence, destroyed);
        var childTarget = resource("child-target", fence, destroyed);
        var grandTarget = resource("grandchild-target", fence, destroyed);
        var childSharp = resource("child-sharp-target", fence, destroyed);
        var grandSharp = resource("grandchild-sharp-target", fence, destroyed);
        // Same physical portal ID, different path / derived camera state.
        var submitted = List.of(new Presented<>("first:portal-A", child, childTarget),
                new Presented<>("first/second/third:portal-A", grand, grandTarget));
        require(PortalCrossingResources.retainPresented(exact, exact, submitted, 4L, false).isEmpty()
                        && PortalCrossingResources.retainPresented(exact, dirty, submitted, 4L, true).isEmpty(),
                "never retain an unshown or wrong generation subtree");
        var lease = PortalCrossingResources.retainPresented(exact, exact, submitted, 4L, true).orElseThrow();
        require(lease.state() == PortalLease.State.HELD, "actually presented resources became held");
        try (var heldFrame = lease.borrow(true).orElseThrow()) {
            var held = heldFrame.draws();
            // Owner of the old detached branch retires right after command submission.
            child.retire(); grand.retire(); childTarget.retire(); grandTarget.retire();
            require(fence.isEmpty(), "outer retirement cannot close pinned meshes or targets");
            lease.retireIfInvalid(null, false, false);
            require(lease.borrow(false).isEmpty() && !lease.adoptLive(wrong, true, true)
                            && !lease.adoptLive(other, true, true) && !lease.adoptLive(dirty, true, true)
                            && !lease.adoptLive(exact, false, true) && !lease.adoptLive(exact, true, false),
                    "look-away is not retirement and stale spawn/route/scope/unknown cannot adopt");
            require(lease.adoptLive(exact, true, true), "exact game-witnessed live first child adopted");
            try (var liveFrame = lease.borrow(true).orElseThrow()) {
                equalIdentity(held, liveFrame.draws(), "look-back and real live phase use same child and deeper resources");
                require(!lease.sharpen(dirty, 5L, Map.of(submitted.getFirst().view(), childSharp)),
                        "wrong generation cannot publish a sharper target");
                var pending = new HashMap<String, Resource<Object>>();
                pending.put(submitted.getFirst().view(), childSharp);
                pending.put(submitted.getLast().view(), null);
                require(!lease.sharpen(exact, 5L, pending), "not-ready grandchild prevents partial frame swap");
                try (var oldFrame = lease.borrow(true).orElseThrow()) {
                    equalIdentity(held, oldFrame.draws(), "failed early upgrade left old framebuffer pair unchanged");
                }
                require(lease.sharpen(exact, 5L, Map.of(submitted.getFirst().view(), childSharp,
                        submitted.getLast().view(), grandSharp)), "both sharper targets published together");
                childSharp.retire(); grandSharp.retire();
                try (var sharpFrame = lease.borrow(true).orElseThrow()) {
                    var sharp = sharpFrame.draws();
                    for (int i = 0; i < held.size(); i++)
                        require(sharp.get(i).scene() == held.get(i).scene() && sharp.get(i).target() != held.get(i).target(),
                                "only finished texture changed; exact scene meshes remained");
                    lease.retireIfInvalid(wrong, false, true);
                    require(lease.state() == PortalLease.State.RETIRED && lease.borrow(true).isEmpty() && fence.isEmpty(),
                            "changed loaded geometry retires future draws after in-flight borrowers finish");
                }
                require(fence.size() == 2, "sharpened targets fence only after last frame using them");
            }
            require(fence.size() == 2, "old published targets still held by in-flight first frame");
        }
        require(fence.size() == 6 && destroyed.isEmpty(), "all six resources fenced exactly once, none destroyed early");
        lease.close(); child.retire(); childTarget.retire();
        while (!fence.isEmpty()) fence.remove().run();
        require(destroyed.stream().distinct().count() == 6, "fence retires exact six independent objects once");
        System.out.println("PIP crossing pins exact child/grandchild through held/live/look-away; atomic sharpen and fenced retirement verified");
    }

    private static void equalIdentity(List<PortalCrossingResources.Draw<String, Object, Object>> first,
                                      List<PortalCrossingResources.Draw<String, Object, Object>> second,
                                      String message) {
        require(first.size() == 2 && second.size() == first.size(), message);
        for (int i = 0; i < first.size(); i++) {
            var a = first.get(i);
            var b = second.get(i);
            require(a.view().equals(b.view()) && a.scene() == b.scene() && a.target() == b.target(), message);
        }
    }

    private static Resource<Object> resource(String name, ArrayDeque<Runnable> fence, List<String> destroyed) {
        return new Resource<>(new Object(), fence::add, () -> destroyed.add(name));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
