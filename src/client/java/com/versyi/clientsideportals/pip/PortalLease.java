package com.versyi.clientsideportals.pip;

import java.util.Objects;
import java.util.Optional;

/** Ownership policy only: never closes, builds or examines a framebuffer/mesh. One consumer thread. */
public final class PortalLease<S, P, R, H> {
    public enum State { RESIDENT, HELD, LIVE, RETIRED }

    public record Identity<S, P, R>(S worldScope, P source, P destination, R revision) {
        public Identity {
            Objects.requireNonNull(worldScope);
            Objects.requireNonNull(source);
            Objects.requireNonNull(destination);
            Objects.requireNonNull(revision);
        }
    }

    private final Identity<S, P, R> identity;
    private H resource;
    private State state = State.RESIDENT;

    public PortalLease(Identity<S, P, R> identity, H resource) {
        this.identity = Objects.requireNonNull(identity);
        this.resource = Objects.requireNonNull(resource);
    }

    public State state() { return state; }
    public Identity<S, P, R> identity() { return identity; }
    public Optional<H> resource() { return Optional.ofNullable(resource); }

    /** Retain already-drawn work as the parent starts a verified arrival. */
    public boolean retain(Identity<S, P, R> projected, boolean actuallyPresented) {
        if (state != State.RESIDENT || !actuallyPresented || !identity.equals(projected)) return false;
        state = State.HELD;
        return true;
    }

    /** A caller witnesses authoritative landing and exact loaded aperture, without inferring either. */
    public boolean rebind(Identity<S, P, R> live, boolean authoritativeLanding, boolean exactLoadedOpening) {
        if (state != State.HELD || !authoritativeLanding || !exactLoadedOpening || !identity.equals(live)) return false;
        state = State.LIVE;
        return true;
    }

    /**
     * Only release when displaced or proven incompatible. Unknown/temporarily offscreen
     * returns nothing so the already resident GPU resource is not replaced on a turn.
     */
    public Optional<H> retireIfInvalid(Identity<S, P, R> observed, boolean unloaded, boolean geometryProvenDifferent) {
        if (!unloaded && !geometryProvenDifferent && (observed == null || identity.equals(observed)))
            return Optional.empty();
        return retire();
    }

    public Optional<H> retire() {
        var previous = resource;
        state = State.RETIRED;
        resource = null;
        return Optional.ofNullable(previous);
    }
}
