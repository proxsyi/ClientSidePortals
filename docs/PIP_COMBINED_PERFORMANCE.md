# Combined full-view PIP regression fixture

This is a same-feature repeat workload, not an A/B of equivalent work at two
resolutions. Both render extents use the same graph, seed, snapshots,
visibility/foreground and camera positions, three required color witnesses,
two visible JVM processors, Sodium pin, and the current full/scissor runtime.
No existing toggle isolates the module's scissor or preflight safely; the PIP
and renderer controls would change the actual content or feature path.

Run `PIP_SODIUM_JAR=… PIP_PERF_OUT=/private/log/dir scripts/qualify-combined-pip-perf.sh`
in the isolated worktree. Default runs 480/720, then 720/480. The physical
drawable must match the expected native scale separately from the internal
854×480 / 1280×720 render target. Defaults pin 1708×960 and 2560×1440 on the
known 2× Retina display; on another display explicitly pin corresponding
values via `PIP_DRAWABLE_480` / `PIP_DRAWABLE_720`. Do not call a different
render target 480p/720p. Keep clients muted, no overlapping tests, no user QA.

Within one run: cold observed root/three branches; initial warm 80 intervals;
100 ticks with a sibling and its descendant turned offscreen but the remaining
sibling still alive; then return to the exact three original target objects,
revalidate marker colors, and collect a second 80 intervals. The fixture
requires no new attachment allocations in stationary windows and stable
live attachment payload while parked. It reports logical color/depth bytes,
not total VRAM. Retention is tested over 100 idle ticks, not indefinite and
not under a forced eviction/memory pressure budget.

Frame p95/p99 is wall-clock render callback pacing (including waits), CPU
portal-draw p95/p99 is instrumented render-thread time, neither is GPU-only.
No claim about physically older hardware: two advertised processors does
not reproduce slower CPU/GPU, VRAM or storage. Prior isolated evidence points
first at avoiding redundant root/branch redraw and snapshot section selection,
then verifying with same-geometry stationary camera/return and counters; not
at more native math rewrites or at the unqualified physical texture crop.

## Root cache dirtiness audit (no raised TTL)

The existing `TerrainFrameCache` refreshes after 48 ms even when its
matrices, visible layer references and scissor still match. Those references
prove whether the same uploaded geometry can be reused, not whether the
rendered pixels stay immutable. They do not serve as an atlas generation,
sky/clock/prop/particle or shader epoch. The stationary camera comparison also
allows tiny pose differences. The branch work equality is stronger for its
captured geometry, includes the observed visual inputs and propagates each
child publication; it does not turn those publications into an independent
root render target. Streaming/upload/rebuild, changing camera/window, textures,
lighting, resource reload and a child's next publication all still need their
own invalidation. A resource/provider may change without a mesh queue event.

Append `-PportalPipDirtinessAudit` to the existing combined fixture invocation
to explain the actual work without changing the pass or cache behavior. One
exclusive reason is counted per root frame. `AGE_ONLY` means all **other
existing** controls passed, and is further broken down into overlapping
sources of animation/unknown immutability. Changes to exact branch paint,
extent, geometry list, environment, timed effects and child's published
version have separately overlapping counters. Audited timings include these
checks and are not equivalent to the unaudited performance numbers.
Only consider extending the age for a positively identified static scene
generation after native movement, shader, atlas/reload, props, sky/weather,
and look-back controls pass. Optimizing by reducing graph/section work or
separating dynamic child composition can avoid conflating a time-varying
child with static root terrain, but needs evidence and a real memory budget.
