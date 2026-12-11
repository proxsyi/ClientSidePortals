# Horizontal End aperture camera: wired, pending live qualification

The current root End preview samples a texture pinned to source tiles
but renders from one fixed destination eye. Its destination facing is
recomputed from the source player's current look on entrance routes;
the usual absolute return facing stays fixed. A pitch-only movement
can therefore pan the entrance texture, while walking around a return
doesn't move its destination camera.

The candidate aperture policy maps source east/north/down into the recorded
landing camera's right/up/forward basis. For a centered eye at the reference
height implied by the native fixed view's field of view, eye and projection
match that recorded landing card. An off-axis projection through the same
fixed destination plane keeps its UV mapping stable as the physical eye
moves. Nearby and far geometry parallax differently; source head rotation
only changes presentation of the source tiles. Both live-root previews and
nested End camera requests use the same policy. They retain the same
source clipping/mask and destination readiness. Held nested publication
records the actual submitted preview eye, without changing resource
ownership, pins, or the packet-authoritative landing/arrival camera.

Before promoting this candidate, test natural above-plane crossings in both directions
in a disposable world. Use a genuine saved End arrival and Overworld
return, visible close/far landmarks, a non-square aperture with a hole,
and both stationary head pitch/yaw and actual lateral movement. Verify
the upright platform and landmarks with real depth: the same physical
tile must resolve the same mapped plane coordinate, nearer/farther objects
must shift as predicted with translation, fixed-eye head movement must
not move the detached target's content, and foreground terrain must
occlude the portal. Test neutral/reference alignment, ground-level
approach from different sides and steep angles, missing/stale cache and
at/below-plane controls. Keep actual respawn orientation and hold based
on native packet, and reverify nested views plus handoff if wired later.
The updated stock-route fixture compares genuine target pixels at a
stationary reference, fixed-eye head pitch, and real strafe input in both
directions. It preserves the independently verified old tests for packet
facing, terrain coverage, replaced routes, and live arrival. It has compiled
but has not run yet; no runtime promotion or visual pass is claimed.
