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
