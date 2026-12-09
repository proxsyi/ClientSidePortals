# Client Side Portals

A Fabric mod in development for Minecraft Java Edition. The goal is to make Nether and End portals see-through using cached views, without requiring a server-side mod for those previews.

**Status:** Developer prototype. The Sodium test world shows saved Nether and End terrain through portals and verifies a Survival Nether pixel dissolve. An unmodified local server also passed the round trip using only client-local snapshots. The developer beta tests unequal frame sizes, violet seams, and a local render-only arrow cue. Remote peer sync, shader support, and releases are not available.

## Development

The first target is Minecraft Java 26.3 on Fabric with Sodium. See the [developer setup](docs/DEV_ENV.md) for tool versions and build commands, [Adding Dimensions](Adding%20Dimensions.md) for supported routes and how to extend them, and the [changelog](CHANGELOG.md) for project progress.

## Attribution

The build scaffold is based on the [Fabric example mod](https://github.com/FabricMC/fabric-example-mod/tree/2ae3675a718835ca03da63c7d5da92766e26ddbb). Its [CC0 notice](LICENSES/Fabric-example-mod-CC0.txt) applies to that upstream material. A license for original project code has not been selected yet.
