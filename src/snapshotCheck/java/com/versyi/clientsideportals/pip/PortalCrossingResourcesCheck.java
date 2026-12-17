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
                    lease.retireIfInvalid(null, false, true);
                    require(lease.state() == PortalLease.State.RETIRED && lease.borrow(true).isEmpty() && fence.isEmpty(),
                            "disappeared child portal retires future draws while in-flight borrowers finish");
                }
                require(fence.size() == 2, "sharpened targets fence only after last frame using them");
            }
            require(fence.size() == 2, "old published targets still held by in-flight first frame");
        }
        require(fence.size() == 6 && destroyed.isEmpty(), "all six resources fenced exactly once, none destroyed early");
        lease.close(); child.retire(); childTarget.retire();
        while (!fence.isEmpty()) fence.remove().run();
        require(destroyed.stream().distinct().count() == 6, "fence retires exact six independent objects once");
        verifyDimensionChange(scope);

        // Feature-off closes only the retained nested graph. A submitted nested frame
        // stays pinned until its fence, while the separate ordinary direct view remains borrowable.
        var lifecycleFence = new ArrayDeque<Runnable>();
        var lifecycleDestroyed = new ArrayList<String>();
        var directIdentity = new PortalLease.Identity<>(scope, "direct-view", "direct-destination", 1L);
        var nestedIdentity = new PortalLease.Identity<>(scope, "nested-view", "nested-destination", 1L);
        var directScene = resource("direct-scene", lifecycleFence, lifecycleDestroyed);
        var directTarget = resource("direct-target", lifecycleFence, lifecycleDestroyed);
        var nestedScene = resource("nested-scene", lifecycleFence, lifecycleDestroyed);
        var nestedTarget = resource("nested-target", lifecycleFence, lifecycleDestroyed);
        var direct = PortalCrossingResources.retainPresented(directIdentity, directIdentity,
                List.of(new Presented<>("direct", directScene, directTarget)), 1L, true).orElseThrow();
        var nested = PortalCrossingResources.retainPresented(nestedIdentity, nestedIdentity,
                List.of(new Presented<>("nested", nestedScene, nestedTarget)), 1L, true).orElseThrow();
        try (var directFrame = direct.borrow(true).orElseThrow(); var nestedFrame = nested.borrow(true).orElseThrow()) {
            nested.close();
            // The active PipChain is the producer; disabling it retires these owners too.
            nestedScene.retire();
            nestedTarget.retire();
            require(nested.borrow(true).isEmpty() && !nested.adoptLive(nestedIdentity, true, true),
                    "feature-off cannot draw or reattach a closed nested graph");
            require(nestedFrame.draws().size() == 1 && lifecycleFence.isEmpty(),
                    "already-submitted nested frame remains pinned until its fence");
            try (var stillDirect = direct.borrow(true).orElseThrow()) {
                require(directFrame.draws().getFirst().view().equals("direct")
                                && stillDirect.draws().getFirst().target() == directTarget.value(),
                        "nested teardown leaves the ordinary direct view borrowable");
            }
        }
        require(lifecycleFence.size() == 2, "nested resources retire only after the in-flight frame closes");
        direct.close();
        directScene.retire();
        directTarget.retire();
        while (!lifecycleFence.isEmpty()) lifecycleFence.remove().run();
        require(lifecycleDestroyed.stream().distinct().count() == 4,
                "nested and direct resources each retire once under independent ownership");
        System.out.println("PIP crossing pins exact child/grandchild through held/live/look-away; atomic sharpen and fenced retirement verified");
        System.out.println("PIP feature-off closes nested lease without disabling direct-view borrows; in-flight frame remains fenced");
    }

    private static void verifyDimensionChange(Object scope) {
        var fence = new ArrayDeque<Runnable>();
        var destroyed = new ArrayList<String>();
        var nether = new PortalLease.Identity<>(scope, "outer", "minecraft:the_nether child", 1L);
        var overworld = new PortalLease.Identity<>(scope, "outer", "minecraft:overworld child", 1L);
        var scene = resource("dimension-child-scene", fence, destroyed);
        var target = resource("dimension-child-target", fence, destroyed);
        var held = PortalCrossingResources.retainPresented(nether, nether,
                List.of(new Presented<>("child", scene, target)), 1L, true).orElseThrow();
        try (var inFlight = held.borrow(true).orElseThrow()) {
            held.retireIfInvalid(overworld, false, false);
            require(held.state() == PortalLease.State.RETIRED && held.borrow(true).isEmpty()
                            && !held.adoptLive(overworld, true, true),
                    "dimension change retires the stale child and rejects reattachment");
            scene.retire();
            target.retire();
            require(fence.isEmpty() && inFlight.draws().size() == 1,
                    "dimension teardown preserves resources only for the submitted frame");
        }
        require(fence.size() == 2, "dimension-stale resources fence after the final in-flight draw");
        while (!fence.isEmpty()) fence.remove().run();
        require(destroyed.stream().distinct().count() == 2, "dimension-stale scene and target each retire once");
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
