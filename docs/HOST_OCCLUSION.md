# Source terrain behind a portal

The detached renderer already culls **destination** sections using the actual
aperture. Suppressing **source** terrain commands could save additional work,
but the two decisions are not interchangeable. No source-terrain submission,
visibility graph, depth, or shadow pass is changed by this beta.

## Why the current renderer leaves source terrain on

- The Fabric `END_MAIN` preview builds after host terrain submission. It can
  reject the current frame (near plane, missing mesh, stale atlas, portal
  removed, renderer failure), and the crossing dissolve intentionally discards
  aperture pixels. An earlier draw-list filter cannot assume the final overlay
  will cover these pixels from yesterday's frame, a center ray, or a loaded
  cache.
- A useful vanilla/Sodium candidate must prove that the **entire real draw
  bounds**, including model overhang, lie behind a hole-free, opaque aperture
  for the exact camera, with room around the rim. Only the opaque camera pass
  may be considered. Keep translucent/auxiliary passes and world section
  ownership unchanged. Do not apply the bounding rectangle of an irregular
  End portal, or combine multiple unproven partial masks.
- Iris's visible result may read other passes. The tested development packs
  provide concrete examples in their shipped shader source: Sildur's Enhanced
  Default Fast has off-pixel depth rays in `shaders/composite.fsh`, reads
  adjacent depths/colors in `shaders/composite1.fsh`, and samples shadow maps
  in `shaders/gbuffers_textured.fsh`. Complementary Reimagined includes
  neighboring reflection/refraction depth/color reads in
  `shaders/program/composite.glsl` and
  `shaders/lib/materials/materialMethods/refraction.glsl`, and independent
  shadow sampling in `shaders/lib/lighting/shadowSampling.glsl`. These source
  paths are examples of dependencies a pack can use, not a claim that all
  options are enabled together. Visibility in the final camera alone cannot
  justify removing a caster or a G-buffer input. Post-resolution subtraction
  cannot recover GPU time already spent.

## Proof required before enabling

For a pinned renderer with a supported camera-only filtering hook, prove the
real batch bounds, commit a hole-free opaque aperture for that same frame,
and retain all draws if the commitment or raster coverage cannot be made.
Compare outside-aperture and foreground pixels, first-visible frames, and
p95/p99 CPU/GPU wall times. Use close, far, oblique, moving, warm and cold
scenes, ordinary 2×3 and large apertures, and check the excluded fallback and
dissolve paths explicitly. Leave arbitrary shader packs unmodified unless a
pass contract and native comparisons establish equivalent output. Evidence
from an offline cone classifier or a reduced JVM processor count alone does
not establish GPU savings or support on old hardware.

## Reproduction

`./gradlew --offline -PportalMaximumFixtureOnly runClientGameTest` uses
Minecraft's native maximum interior size, 21×21 in 26.3 (23×23 including the
frame), lights the openings with real fire, and measures native GPU output in
both dimensions. Add `-PportalMaximumRotated` to use X and Z openings in the
same pair. It checks the destination color in four projected corner tiles and
the center, with two outside controls, and logs stationary on/off/on wall
frame pacing without a hardware performance threshold.
`-PportalFixtureProcessors=2` limits processor count visible
to the JVM to make its worker selection reproducible; it does not emulate an
older CPU or GPU. The same switch applies to focused first-visible return
runs. For the no-approach-preloading cold return in both directions, use
`-PportalTurnbackFixtureOnly -PportalTurnbackWithoutApproachPreload`; it rejects
vanilla-fallback frames and requires a compositor draw within four client
ticks. The separate residency fixture checks the exact first directed render
callback. Use the pinned Sodium artifact and mute disposable clients as in
[the development guide](DEV_ENV.md).
