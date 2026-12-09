# Terrain behind a portal

The existing destination aperture culling keeps detached preview work down. This
experiment is different: it asks whether rendering **source-world** terrain
that the final portal image will completely cover can be skipped.

## Current status

The Rust `HostOcclusion` predicate is an offline, unwired prototype. An
axis-aligned, rectangular opening with an inset defines a perspective cone.
A draw batch is a candidate only if its entire conservative bounding box lies
strictly inside the cone and strictly beyond the portal plane. Ambiguous,
boundary, and near-plane cases stay rendered. This proof never replaces the
aperture/depth mask or changes chunk visibility, loading, lighting or snapshots.
It is not a frame-time improvement yet.

## Integration boundaries

- Reuse the exact physical plane, visible side and camera transform used by the
  compositor, not a screen-space bounding rectangle. The renderer must promise
  that it will composite an opaque, ready preview covering the entire inset
  this frame. Skip the optimization during incomplete loads, fallback, crossing
  dissolves, partial coverage, near-plane intersections and when uncertain.
  Do not use the bounding rectangle of a holed End portal. Prove each
  hole-free rectangle separately if that mask is supported later.
- Use actual conservative draw bounds. Nominal section bounds can be too small
  for overhanging or custom geometry. Exclude unknown or displaced bounds
  rather than clipping on a guess.
- Without a shader pack, try a measurement-only check at the host opaque
  camera draw list, then a feature-gated omission. Minecraft 26.3 builds
  direct and indirect terrain batches in `LevelRenderer.prepareChunkRenders`
  and `prepareChunkRendersIndirect`; Sodium 0.9.4 fills per-pass render
  commands in `DefaultChunkRenderer`. Do not alter either renderer's shared
  visibility graph, asynchronous render lists, section compilation, or chunk
  subscriptions. Keep translucent surfaces, entities, block entities, and
  all non-camera passes intact. A depth-only aperture prepass might save
  shading at sufficient screen coverage, but costs an extra pass and does
  not itself omit draw batches.
- For Iris, a post-resolve overlay protects the visible portal image but cannot
  save GPU work that has already happened. A source fragment hidden in the
  final camera image can still affect visible pixels through shadows, held-out
  depth/color, reflections, motion history, or pack-specific passes. Keep
  arbitrary shader-pack terrain submission unchanged. If a shader-facing
  dependency contract makes a camera-only pass provably independent, test
  its per-pass command filtering in isolation; do not guess from a shader's
  name, assume its main pass is independent, or alter shadow draw lists.

## Verification gate

Start with skipped-command counts and total classification cost, off/on in
the same deterministic terrain and camera trace. Compare native framebuffer
pixels, including foreground depth and pixels around the rim, and p50/p95/p99
CPU and GPU frame time for close, far, and oblique views, no ready preview,
opposite-side views, and movement across a coverage boundary. Repeat for
Vanilla, Sodium, and separately for any explicitly supported Iris contract.
Keep the feature off unless there is measurable payoff without lost visible
pixels. A passing Rust geometric oracle cannot substitute for these checks.

## Synthetic section budget

Run `cargo run --release --manifest-path native/Cargo.toml --example host_occlusion_budget`.
It counts conservatively covered 16-block section bounds in a fixed forward
grid out to 128 blocks, with half a block of extra bounds margin and two
section-grid alignments. Only its running time on the synthetic data is
measured; it does not measure skipped real scene draws, GPU work or FPS.

| Opening | Covered at 4 blocks | At 8 blocks | At 16 blocks |
| --- | ---: | ---: | ---: |
| 2×3 | 17–20 | 0–3 | 0 |
| 8×6 | 304–316 | 68–78 | 10–12 |
| 21×21 | 586–644 | 523–552 | 230–240 |

The classification pass took about 1–3 µs per synthetic view on the
development Mac, excluding engine integration. Start live measurement
with a large, close aperture and compare against an ordinary 2×3 opening
before adding another pass. The counts are candidates, not guaranteed
savings: many might be empty, already invisible or submitted to a pass
whose other consumers still need their geometry.
