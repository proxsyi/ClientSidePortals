# Changelog

## Unreleased

- Set up the Minecraft 26.3 Fabric client and Rust library scaffolds.
- Documented reproducible local development with Sodium, Hotwire, and Mod Menu.
- Capture local Nether crossing snapshots in both directions and validate their version, block palettes, and portal identity before replacing the cache.
- Verify detached Minecraft block-light propagation and standalone Rust portal clipping geometry.
- Prototype a developer-only preview that meshes a bounded group of saved Nether sections with native block models and composites it into an aligned portal with depth clipping.
- Detect visible linked Nether portals automatically in dev builds, with safe fallback for missing or occluded views.
- Preview equal-size openings with either aligned or rotated axes, and rebuild detached Overworld skylight.
- Add a reversible preview dissolve and a developer-only Survival crossing veil that reveals the destination after it renders.
- Full-region rendering, End portals, and multiplayer are not implemented yet.
