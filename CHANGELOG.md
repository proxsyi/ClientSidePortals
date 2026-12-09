# Changelog

## Unreleased

- Set up the Minecraft 26.3 Fabric client and Rust library scaffolds.
- Documented reproducible local development with Sodium, Hotwire, and Mod Menu.
- Capture local Nether crossing snapshots in both directions and validate their version, block palettes, and portal identity before replacing the cache.
- Verify detached Minecraft block-light propagation and standalone Rust portal clipping geometry.
- Prototype a developer-only preview that meshes a bounded group of saved Nether sections with native block models and composites it into an aligned portal with depth clipping.
- Automatic preview selection, full-region rendering, crossing effects, and multiplayer are not implemented yet.
