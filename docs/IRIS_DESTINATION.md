# Destination shader packs

The optional Java Iris boundary lives in `compat.iris`. It owns the pinned
host-camera probe, End post-resolve scheduling, and the developer-only
native-arrival-cache adapter. These do **not** shade the detached destination
with Iris. No Iris classes are linked on the ordinary runtime classpath by
these adapters; an absent/inactive pack, unsupported ABI or explicit End
post-resolve opt-out keeps the existing native rendering path in charge.
This branch is a separation and a CPU compatibility model, not a new
shader renderer or a separately distributed add-on.

## What the pinned 26.3 implementation actually offers

The shipped Iris 1.11.7 bytecode and upstream 26.3 sources agree:

- Iris first honors the active pack's explicit mapping for the exact
  namespaced dimension ID. Without an exact mapping, the **destination's**
  End/Overworld skybox aliases the respective stock ID. Otherwise it keeps
  the actual ID, including Nether and custom dimensions with no alias.
  The detached context keeps exact identity and observed skybox separately.
- Iris's own `ShaderPack.getProgramSet` chooses an entire mapped override,
  or the pack's base program family (wildcard folder when specified, root
  otherwise). It does not merge omitted passes with the host or a second
  family. Its internal lookup may build a `ProgramSet` and cache it, not
  simply return a filename. Do not copy a pack, reparse its settings, call
  this private-implementation boundary from the host tick, or treat our
  pure key-selection model as a compiled destination frame.
- Iris's public `assignPipeline` maps a Minecraft pipeline to an Iris
  shader role. It cannot supply a destination dimension, a second world
  state, or an independently owned target/history. The shadow API is
  likewise not a destination-rendering scope.
- `PipelineManager.preparePipeline` changes the globally active pipeline
  even for an existing cached dimension. A new pipeline resets global frame
  and elapsed time and can invalidate the host world renderer. Constructing
  `IrisRenderingPipeline` directly also reads the live Minecraft target and
  writes shared renderer settings and material tables. Swapping it back
  afterward cannot undo these side effects, and a second framebuffer alone
  does not give shaders destination inputs.

Source references: [public Iris API](https://github.com/IrisShaders/Iris/blob/26.3/common/src/api/java/net/irisshaders/iris/api/v0/IrisApi.java),
[dimension lookup](https://github.com/IrisShaders/Iris/blob/26.3/common/src/main/java/net/irisshaders/iris/Iris.java),
[program sets](https://github.com/IrisShaders/Iris/blob/26.3/common/src/main/java/net/irisshaders/iris/shaderpack/ShaderPack.java),
[pipeline manager](https://github.com/IrisShaders/Iris/blob/26.3/common/src/main/java/net/irisshaders/iris/pipeline/PipelineManager.java),
[world pipeline](https://github.com/IrisShaders/Iris/blob/26.3/common/src/main/java/net/irisshaders/iris/pipeline/IrisRenderingPipeline.java).

## Smallest safe Iris extension

Iris would expose an optional offscreen view capability, separate from
`preparePipeline`. It takes a validated destination ID and visual profile,
independent camera/matrices and near/far/depth contract, target extent, and
a draw supplier for destination geometry/sky/props in the shader's expected
vertex and material formats. Iris resolves the active pack and program
family, then creates a closable view-scoped pass. The pass independently
owns its frame/depth/color targets, shadow targets, textures, uniforms and
frame history (including time/weather), material translators, and render
queue. It does not modify the host world, pipeline manager, settings,
material IDs or shader history. Any temporary backend binding must be
restored before returning, including failure/resize; a reserved resource
does not mean a render succeeded.

Cache only backend-owned reusable programs by active pack generation,
resolved dimension/program family and immutable layout fingerprint; history
and writable targets are per view. Pack switch, reload, capability changes,
resize and detach must retire old resources on the render thread after
outstanding work finishes. Resolve/render is bounded; never synchronously
compile in the host tick. Inactive/absent Iris, shader-off, unsupported
formats/features, incomplete buffers, over-budget work and errors fall back
to the unchanged native preview. A future implementation must keep source
and destination state separately in main, nested and arrival views.

## Distinct-program acceptance fixture

`test-fixtures/iris-destination-colors` is an original diagnostic shader
pack. Its final programs preserve luminance/geometry while tagging
Overworld red, Nether green, End blue, the explicit custom
`csp_route:custom_view` magenta, and the wildcard base yellow. It is
intentionally a fixture, not a bundled runtime pack. Zip its `shaders`
directory at the pack root or copy the folder into an isolated test
client's shader pack directory. The fixture files and CPU dimension-key
checks do not establish GPU rendering on this branch.

For a future isolated implementation, use real two-way routes and sample
interior and adjacent exterior pixels: an Overworld host remains red, but
its Nether portal must be green with visible destination terrain. Switch
directions; then test End blue, an explicitly mapped custom ID magenta
even when its skybox is Overworld, an unmapped custom End/Overworld skybox
using the matching alias, and a no-alias custom ID using yellow. Include a
nested test with different program families at each depth. Disable the pack
or Iris and verify native fallback. Reload while a view is parked, resize,
and inject a failed allocation/pass; both output and the host's next frame
must remain valid, with no global shader switches or leaked resources.
