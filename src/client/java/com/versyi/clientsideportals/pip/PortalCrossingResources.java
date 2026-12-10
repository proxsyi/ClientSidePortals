package com.versyi.clientsideportals.pip;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Pins a previously presented PIP subtree during an existing verified arrival lease. It
 * neither discovers routes nor decides whether the server or GPU has confirmed a result.
 * Callers serialize updates on the render thread and close borrows after submitting draws.
 */
public final class PortalCrossingResources<S, P, R, K, C, T> implements AutoCloseable {
    /** One producer owns retirement; consumers may pin while that owner is present. */
    public static final class Resource<V> {
        private final V value;
        private final Consumer<Runnable> fence;
        private final Runnable destroy;
        private boolean retired;
        private int pins;

        public Resource(V value, Consumer<Runnable> fence, Runnable destroy) {
            this.value = Objects.requireNonNull(value);
            this.fence = Objects.requireNonNull(fence);
            this.destroy = Objects.requireNonNull(destroy);
        }

        public V value() { return value; }

        private Pin<V> acquire() {
            if (retired) return null;
            return retain();
        }

        private Pin<V> retain() {
            pins++;
            return new Pin<>(this);
        }

        /** No more first-use acquisitions; existing pins may still fork draw borrows. */
        public void retire() {
            if (retired) return;
            retired = true;
            if (pins == 0) fence.accept(destroy);
        }

        private void release() {
            if (--pins == 0 && retired) fence.accept(destroy);
        }
    }

    private static final class Pin<V> implements AutoCloseable {
        private Resource<V> owner;
        Pin(Resource<V> owner) { this.owner = owner; }
        Pin<V> fork() { return owner.retain(); }
        @Override public void close() {
            if (owner == null) return;
            var owned = owner;
            owner = null;
            owned.release();
        }
    }

    /** A scene pin includes resident mesh ownership. A target has a separate pin for sharpening. */
    public record Presented<K, C, T>(K view, Resource<C> scene, Resource<T> target) {
        public Presented {
            Objects.requireNonNull(view);
            Objects.requireNonNull(scene);
            Objects.requireNonNull(target);
        }
    }
    public record Draw<K, C, T>(K view, C scene, T target) {}

    /** A single whole-frame borrow preserves a compatible revision of every visible branch. */
    public static final class Frame<K, C, T> implements AutoCloseable {
        private final List<Draw<K, C, T>> draws;
        private PinSet<K, C, T> pins;
        private Frame(PinSet<K, C, T> pins) {
            this.pins = pins;
            draws = pins.members.values().stream().map(n -> new Draw<>(n.view, n.scene.owner.value(),
                    n.target.owner.value())).toList();
        }
        public List<Draw<K, C, T>> draws() {
            if (pins == null) throw new IllegalStateException("Released crossing frame");
            return draws;
        }
        @Override public void close() {
            if (pins == null) return;
            var held = pins;
            pins = null;
            held.close();
        }
    }

    private record Member<K, C, T>(K view, Pin<C> scene, Pin<T> target) implements AutoCloseable {
        Member<K, C, T> fork() { return new Member<>(view, scene.fork(), target.fork()); }
        @Override public void close() { target.close(); scene.close(); }
    }

    private static final class PinSet<K, C, T> implements AutoCloseable {
        final LinkedHashMap<K, Member<K, C, T>> members = new LinkedHashMap<>();
        @Override public void close() { members.values().forEach(Member::close); }
    }

    private final PortalLease<S, P, R, Boolean> lease;
    private PinSet<K, C, T> current;
    private long publication;

    private PortalCrossingResources(PortalLease.Identity<S, P, R> identity, PinSet<K, C, T> pinned,
                                    long publication) {
        current = pinned;
        this.publication = publication;
        lease = new PortalLease<>(identity, true);
        if (!lease.retain(identity, true)) throw new IllegalStateException("New crossing was not retained");
    }

    /** Called only for the subtree that was actually submitted through the proven outer aperture. */
    public static <S, P, R, K, C, T> Optional<PortalCrossingResources<S, P, R, K, C, T>> retainPresented(
            PortalLease.Identity<S, P, R> expected, PortalLease.Identity<S, P, R> observed,
            List<Presented<K, C, T>> submitted, long publication, boolean actuallyPresented) {
        if (!actuallyPresented || !expected.equals(observed) || submitted.isEmpty() || publication <= 0)
            return Optional.empty();
        var pinned = new PinSet<K, C, T>();
        for (var view : submitted) {
            if (pinned.members.containsKey(view.view())) {
                pinned.close();
                return Optional.empty();
            }
            var scene = view.scene().acquire();
            var target = view.target().acquire();
            if (scene == null || target == null) {
                if (scene != null) scene.close();
                if (target != null) target.close();
                pinned.close();
                return Optional.empty();
            }
            pinned.members.put(view.view(), new Member<>(view.view(), scene, target));
        }
        return Optional.of(new PortalCrossingResources<>(expected, pinned, publication));
    }

    public PortalLease.State state() { return lease.state(); }

    public boolean adoptLive(PortalLease.Identity<S, P, R> live, boolean exactAuthoritativeLanding,
                             boolean exactLoadedFirstChild) {
        return lease.rebind(live, exactAuthoritativeLanding, exactLoadedFirstChild);
    }

    /** Null/unproven/offscreen state is not evidence of a new world or an invalid route. */
    public void retireIfInvalid(PortalLease.Identity<S, P, R> observed, boolean unloaded,
                                boolean geometryProvenDifferent) {
        if (lease.retireIfInvalid(observed, unloaded, geometryProvenDifferent).isPresent()) release();
    }

    public Optional<Frame<K, C, T>> borrow(boolean visible) {
        if (!visible || current == null) return Optional.empty();
        var borrow = new PinSet<K, C, T>();
        current.members.forEach((key, node) -> borrow.members.put(key, node.fork()));
        return Optional.of(new Frame<>(borrow));
    }

    /**
     * Stage each already-ready replacement for this same scene/revision. Publish all
     * requested targets together; no partially sharpened frame can escape on a failure.
     */
    public boolean sharpen(PortalLease.Identity<S, P, R> observed, long nextPublication,
                           Map<K, Resource<T>> readyReplacements) {
        if (current == null || !lease.identity().equals(observed) || nextPublication <= publication
                || readyReplacements.isEmpty() || !current.members.keySet().containsAll(readyReplacements.keySet()))
            return false;
        var next = new PinSet<K, C, T>();
        for (var node : current.members.values()) {
            Pin<T> target;
            if (readyReplacements.containsKey(node.view)) {
                var replacement = readyReplacements.get(node.view);
                target = replacement == null ? null : replacement.acquire();
            } else target = node.target.fork();
            if (target == null) {
                next.close();
                return false;
            }
            next.members.put(node.view, new Member<>(node.view, node.scene.fork(), target));
        }
        var previous = current;
        current = next;
        publication = nextPublication;
        previous.close();
        return true;
    }

    @Override public void close() {
        lease.retire();
        release();
    }

    private void release() {
        if (current == null) return;
        var held = current;
        current = null;
        held.close();
    }
}
