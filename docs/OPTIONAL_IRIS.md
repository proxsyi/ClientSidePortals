# Optional Iris compatibility boundary

The `compat.iris` package owns the host camera probe, post-resolve scheduling,
and the developer-only native arrival experiment. It is an optional runtime
adapter in the client module, not an extra required mod. A missing, disabled,
unknown or unavailable Iris/Sodium pair keeps the existing native preview and
ordinary submission timings. This adapter never resolves a destination's
shader programs, enters another world pipeline, or alters the renderer's
native terrain and target ownership.

The existing tested client-development ABI pin is Iris
`1.11.7+mc26.3` with Sodium `0.9.2+mc26.3`. It deliberately does not match
Sodium `0.9.4+mc26.3`, other renderer builds or production mode.
With that pair and shaders on:

- End native post-resolve is enabled by default. Set
  `-DclientSidePortals.probeIrisEndPostResolve=false` to opt out; as before,
  this shared probe switch also prevents the Nether experimental override.
- Nether native post-resolve remains off unless
  `-DclientSidePortals.probeIrisNetherPostResolve=true`. It only changes
  when the same native aperture is composited, not its shading or shadows.
- The separate raw native arrival-cache experiment stays protected by
  `-DclientSidePortals.probeIrisArrivalRawPipeline=true` and is not enabled by
  either resolve switch. A shadow pass never receives the normal host
  aperture when a selected post-resolve path is active.

Destination climate and namespaced identity continue to come from the
existing Dimensions module's `DimensionVisualRegistry.Profile` and
validated snapshot observations. An eventual isolated shader backend must
use that profile (plus observed skybox), not add another capability
registry. Binding the host after resolve remains a native 3D fallback,
not the destination pack's shader output.

## Exact in-game qualification plan

Use disposable muted clients and verify their actual options file plus
artifact hashes. Run the existing pinned End diagnostic on Sildur's
Enhanced Default Fast and Complementary Reimagined with
`-PportalIrisRoute=end -PportalIrisDiagnostic=end -PportalIrisPack=<name>`.
Check interior pixels, compiled foreground depth, reload and return to the
same frame path; compare with the same selector and
`-PportalIrisEndPostResolve=false`. For Nether, use the separately vetted
real two-direction timed/foreground/reload fixture with and without the
explicit Nether Java property (never enable the raw-arrival experiment
as a side effect). Also run ordinary Sodium 0.9.4 without Iris and a
shader-off case; make absence of late Iris calls and native frame parity
explicit controls. This production refactor's headless test checks flag,
ABI, inactive pack, failure and absent dependency behavior, not GPU parity.
