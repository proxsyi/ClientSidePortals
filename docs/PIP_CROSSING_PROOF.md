# Portal in Portal: crossing lifetime proof

This is a runtime integration and verification plan. Its ownership contract is covered by
`checkPortalSnapshots`; the multi-depth in-game crossing has not been verified.

## Wiring contract

1. Bridge an already submitted PIP publication, not a discovered opening or a prefetched
   snapshot. Key it by the current world scope, actual outer source opening, witnessed landing
   plus exact expected first-child opening, and verified snapshot/settings revision. Retain
   each visible descendant keyed by its view path, including repeated routes seen under
   different viewpoints. Do not use an aperture's physical ID as the entire view key.
2. Connect the graph's producer lifetime to `Resource.retire()`. Separate a scene/its resident
   native meshes from each publication's target texture; a freed or resized `Active` must
   no longer destroy either directly when a consumer can still borrow it. Use the existing
   `RenderSystem.queueFencedTask` after the last render-thread borrower submits its commands.
   Shared/loop-alias paints should borrow the same owning resource, not duplicate a disposer.
3. The verified arrival handoff may borrow the same child and descendants while the outer
   destination is held. It must adopt them in the live location only after native landing
   confirmation and agreement with the exact currently loaded child opening. A missing
   column is still unknown; a different known route, landing, scope, revision or settings
   invalidates it. For an unverified crossing preserve the existing native path.
4. Looking away omits draws, not ownership. Keep the same resource identities on a turn
   back until normal portal unload/residency or hard invalidation. To sharpen, stage and
   fully render replacement targets for the same scene/revision. Call `sharpen()` only when
   the replacement set is ready to publish as one frame; old frame borrows remain valid
   through submission. This never changes the scene or mesh objects just to resize a target.
5. Use one render-thread borrower per command submission, closed after submit including
   early exit/failure. Cancellation during crossing retires future borrows without tearing
   down targets still referenced by encoded work.

## Muted Sodium acceptance run (disposable only)

- Combine the existing real End arrival/held handoff fixture with the mixed aperture
  fixture's independently colored native witnesses: outer End, exact first child and at
  least one deeper (prefer unequal width/aspect or another portal orientation). Establish
  routes via native transfers first, then wait for all exact painted masks/pixel witnesses,
  not just readiness counters. Log source scope, view path, route generation, published
  texture identity, native scene identity, and one resident mesh identity per depth.
- Cross the actual End opening and capture the last pre-crossing, first held, first
  playable, blend and first post-blend frames. In each applicable phase verify deeper
  colored landmarks only within their masks and compare the exact object identities.
  Preserve the instant route's no-timed-peel control. Turn away and then back with the
  portal still resident; verify no draw offscreen, no rebuild/reload, and the same scene,
  mesh and pre-sharpen target identity on the first visible frame.
- Force a legal demo-target size upgrade while both levels are visible. Delay the next
  target publication via a fixture readiness gate (do not sleep on render thread);
  establish old child/grandchild pixels remain, then release both and verify one atomic
  publication and no intervening blank/vanilla-film frame. Verify old textures are queued
  only after the relevant encoded draw is submitted; scene/mesh identities stay fixed.
- Repeat after a changed respawn or changed loaded first-child opening, and after leaving
  range/unloading. Assert no live adoption nor leaked stale deeper pixels, no late async
  publication of the old revision, and exactly one fenced retirement per owner. Keep a
  vanilla/no-cache baseline, arbitrary third-party servers and shader packs don't count
  as verified by this stock isolated fixture.

## Authoritative descendant generation control

An exact loaded first child is not enough to retain an earlier branch: every submitted child route and deeper route must still have the recorded path, filesystem identity, length, and modification stamp. The native End retention entry point deduplicates those checks, rejects more than eight distinct assets, stops trying additional local metadata reads when its time budget expires, and refuses adoption on any mismatch or unavailable identity. It never reopens a payload or rechecks files during render/tick. A metadata check is not a hard real-time guarantee on abnormal storage.

On exact `e9fbafd`, the muted Sodium negative changed only the nested **grandchild** cache's inode with its original size+mtime, immediately before native End contact. Baseline had carried 78 held frames, 101 live frames and two pins. The corrected run completed the native landing with zero stale frames and zero pins; the single metadata pass rejected after one stat (551 µs). The unchanged control used one successful two-stat pass (278 µs) and kept both exact graph resources with 7,744 / 7,744 / 5,330 before / first-held / first-live deep pixels. These are measured samples on the tested Mac, not maximum times.

## Stock Nether outer with child and grandchild

The isolated `-PportalPipNetherHandoffFixtureOnly` client learns all three routes through actual stock Nether transfers, then walks forward into the root portal. The existing native dispatcher must match the real landing to the cached target before it requests a retained preview. The runtime reuses the existing graph publication, protected owner lifetimes, and descendant metadata check. The original development/default separation is unchanged.

Exact muted Sodium `ab49c8b` produced 1,965 / 3,002 / 3,003 deep lime pixels before / first-held / first-live. Live readback was restricted to the actual ~38,045-pixel affected aperture. Both child and grandchild kept their scene, native mesh and target identities; looking away skipped paint, relooking reused them, and changed live geometry retired the lease. Unchanged-path metadata was one invocation and two stats (328 µs).

With `-PportalPipNetherStaleControl`, a same-size/same-mtime replacement of the deeper cache still allowed the verified stock landing. One stat rejected the stale branch (471 µs), with 0 held / 0 live PIP frames / 0 pins and no lime in the actual ~41,480-pixel affected aperture. An earlier intentionally mismatched vanilla destination also fell back with zero metadata checks or pins. The controlled tests cover instant stock single-player Nether travel only, not timed/remote/shader modes or general sibling graph adoption.

## Timed and dedicated acceptance extension (design only)

### Stock timed single-player Survival

Reuse the instant Nether fixture's actual three native observations, aligned portal placement, projected child masks, strict lime palette, independent owner/stamp checks and vanilla endpoint comparison. After teaching the same routes, set the disposable player to Survival and explicitly set the regular vanilla Nether time to a nonzero known duration. Enter and remain in contact using forward input, with no last-minute teleport, client-driven transition trigger, packet mocks, or alternate camera gate.

Add the phase witness, not another implementation: record the first confirmed source submission, finite timed film progress, successful normal stock destination commit with `instant=false`, every completed held/blending frame through the first live exposure, and several subsequent live frames. Compare the existing exact scene/mesh/target references at each phase and sample the actual projected deeper footprint. Assert tangible timed dissolve progress, no repeated instant overlay/snapshot fallback, no blank/default image in an eligible frame, and no missed visual samples. Repeat the existing same-size/same-mtime stale-descendant negative and preserve no-double-retirement and no per-frame metadata checks. If eligible native timing fails, inspect the existing world readiness, camera, and transition counters before changing any behavior: duration should already select the stock timed branch and does not require a new graph or ownership path.

### Stock dedicated fallback

Run an unmodified dedicated server with the same world geometry, first loopback without latency and then the existing bounded latency harness. Connect only the ordinary client. Use the same movement and existing snapshot capture/confirmed cache controls, with legitimate server-provided chunk/entity/time/weather data. Never use the integrated-witness path, a plugin, a second peer, guessed routes, nonstock packets, or a playback relay. Verify actual transfer, native loading and playable landing under both normal and mismatched/unknown observations. Expect no experimental held/live PIP pins, no pre-landing metadata-retention attempt, and normal unmodified reveal; after landing, a genuinely observed cache may become an ordinary portal view. Client cache PIP rendering and initial held travel are different claims.

The current dedicated path correctly cannot authoritatively know the real destination pose at the pre-detach point from the stock respawn alone. Preserve that fallback, not an approximation based on the local portal's scale or a packet placeholder. An eventual dedicated held feature would need a separately qualified real position-packet bind after arrival and a bounded tentative lifetime; it is not part of this test or a server-side recommendation.

### Complexity and performance

Prefer one reusable route-evidence → complete submitted graph → bounded retain → verified live-owner chain for local instant and timed paths. Let timing choose only the film/reveal policy, never a duplicate portal graph or recorder. The shared renderer keeps child meshes and their targets eligible by the same projected masks and draws the effect only when visible; the shared ownership path validates each exact asset once at actual retain. Do not add frame-loop metadata scans, quality changes, new speculative prewarming, or a crop coordinate system until a measured fixture demonstrates the specific bottleneck. Keep CPU work and small bounded frame captures out of user QA.

An isolated timed fixture is staged by adding `-PportalPipNetherTimed` to the stock Nether handoff selector. It teaches the same routes using the already tested setup, then uses true forward input to enter and stay inside a Survival portal with 30 vanilla ticks of delay. A fixture-only visibility hold keeps the genuine arrival overlay observable for several completed frames, without changing the server timer. Test-only observers record actual submitted overlay alpha and peel progress and read every eligible final projected Nether frame through six live frames. They require the same two resources and the strict green threshold throughout. Add `-PportalPipNetherStaleControl` for the timed stale mate. These are offline-built fixtures only, not timed or dedicated sign-off.

For the separate dedicated proof, reuse `LoopbackServerTest` with `-PportalVanillaPort=<isolated server port>` and its existing unmodified server setup instead of combining that selector with an integrated-Nether fixture. An extension would observe the same outcome counters and exact projected masks on the client after native transfer, while requiring zero experimental arrival lease attempts across the stock server hop.

The actual timed trace initially failed the untinted final-marker classifier while retaining both correct resources. Matched phase samples on `3d3426f` locate the deep marker without any offset: held/blend luminance correlations at zero shift were .917/.921; vertically mirrored .077/.092. All 320/305 strong selected material boundary pairs had the same-sign final luminance step ≥15/255. Non-marker world controls predict observed marker color after the screen tint: held median predicted (78,90,60) versus observed (76,90,58), from (68,107,16) in the attachment. Vanilla 26.3 draws a full-screen Nether sprite when its portal effect remains nonzero; the separate local timed peel has at most 12% alpha. These are compositor layers, not extra dimension fog or missing terrain.

The follow-up fixture keeps the original strict **untinted source material** threshold. For every eligible final frame it uses the actual selected held attachment, actual pre-HUD native scene, selected alpha effect, and independent non-marker controls to calibrate a registered comparison. It then checks positive matching exact-coordinate material edges, a dark/green contrast rather than a replacement color, zero qualified marker evidence outside the projected aperture within the relevant scene region, and no frame/phase gap through six final live frames. A test-only hook observes the actual native Nether sprite alpha, independently of the timed peel. This follow-up needs GPU qualification; no runtime color, fog, alpha, or mask was modified.
