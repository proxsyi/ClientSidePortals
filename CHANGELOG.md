# Changelog

## Unreleased

## 0.1.0 - 2026-12-16

- Render any native entity, effect, or projectile type through one bounded preview path instead of per-type special casing.
- Gate preview/snapshot startup on the level loading screen clearing, with the related toggles exposed through Mod Menu.
- Let a portal view graph node that does not fit its remaining render-pixel budget fall back to its own prior same-branch content, or a bounded adaptive degrade, before giving up its slot.
- Fix equal-depth PIP siblings that could go hundreds of ticks without ever rendering: rotate contended sibling groups fairly at both admission guards (including the literal root's own direct children), with independent cursors per guard so they cannot jointly re-starve the same branch.
- Fix a production sibling list longer than the remaining per-call discovery budget only ever exposing its fixed prefix to the view graph; sweep a same-size circular window across the list instead, at no extra discovery-unit cost.
- Show saved Overworld rain and snow through portals by default, while preserving the explicit opt-out.

- Reuse unchanged section draw lists and animated-sprite sets after exact portal culling, while moving views still render at their current camera pose.
- Rebuild cached portal meshes against the current resource pack after a reload, without requiring another crossing.
- Preview nearby Minecraft projectile types through one bounded renderer. Prefer native item sprites and use a neutral trace when no matching sprite is available.



- Set up the Minecraft 26.3 Fabric client and Rust library scaffolds.
- Documented reproducible local development with Sodium, Hotwire, and Mod Menu.
- Capture local Nether crossing snapshots in both directions and validate their version, block palettes, and portal identity before replacing the cache.
- Verify detached Minecraft block-light propagation and standalone Rust portal clipping geometry.
- Prototype a developer-only preview that meshes a bounded group of saved Nether sections with native block models and composites it into an aligned portal with depth clipping.
- Detect visible linked Nether portals automatically in dev builds, with safe fallback for missing or occluded views.
- Preview equal-size openings with either aligned or rotated axes, and rebuild detached Overworld skylight.
- Add a reversible preview dissolve when walking through a Nether portal without committing to a transfer.
- Add horizontal End entrance and return previews using exact source tiles and the observed landing.
- Verify a real unmodified loopback server without sending or receiving portal data from peers.
- Render known dropped item sprites and regular closed single chests from safe snapshot metadata.
- Bound terrain selection by camera coverage and Minecraft's current render distance; skip settled scans and reuse stationary frames between native texture ticks.
- Preserve the source view on a pre-commit turn. Hold the arrival dissolve until Minecraft reports the destination ready; show native progress text during longer waits.
- Preserve local view dimensions across unequal Nether portals and add violet rims with native obsidian cut faces.
- Prototype a short render-only continuation for a locally observed arrow. It cannot spawn an entity, change hits, or imply remote arrival.
- Match Nether preview fog and dimension lighting more closely to Minecraft, and use native terrain sampling to reduce cutout foliage shimmer.
- Follow the integrated server’s Overworld clock for detached sky, fog, and lighting. Render the native sun, moon phases, stars, and sunrise or sunset from the same destination environment.
- Warm saved portal sections ahead of visible movement and hold the first reveal for coherent saved coverage within the resident mesh budget.
- Keep portal fog independent of mesh availability; use the destination atmosphere and native view-distance falloff.
- Avoid holding an incomplete cached full-screen image on an Overworld portal arrival.
- Keep incomplete saved Overworld terrain out of portal composites, including after a camera turn.
- Cover the thin near-plane gap inside a lit Nether opening without expanding the portal footprint.
- Render only native full-detail saved geometry for both Nether portal directions. Prepare visible sections on workers, warm the hidden margins, and confirm coverage after each turn.
- Prioritize exact sections from the moving camera and prewarm nearby opposite approaches. Keep the current camera live across an established portal; mark only genuinely unready depth rather than flashing the vanilla film or holding an older frame.
- Correct diagonal paths around the obsidian frame so the preview switches to the newly visible side.
- Bridge matching obsidian frames with native inner-face textures without widening the portal view.
- Render the saved Nether-route destination around the real moving camera during confirmed local arrivals, then blend into the live view. A default-on Mod Menu setting controls this arrival-only feature.
- Prepare the return preview from the scene just left, without waiting on disk or reusing an obsolete saved view.
- Respect Minecraft’s opaque or cutout leaf setting in cached portal views and smoothly fade nearby live objects into the arrival scene.
- Keep the Survival portal countdown separate from committed loading. Continue the dissolve past the visible portal film, and use vanilla loading instead of a generated veil when no matching arrival snapshot is ready.
- Peel the translucent violet film away at a timed dimension switch, independently of the later moving-snapshot fade into live terrain. Instant crossings retain the plain scene fade.
- Show a faint native animated shimmer inside the cached Survival portal aperture without hiding the destination.
- Peer synchronization, shader support, and release packaging remain out of scope for these changes.
