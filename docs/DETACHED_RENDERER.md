# Detached portal rendering boundary

`com.versyi.clientsideportals.render` owns the full-resolution offscreen
color/depth target wrapper, the conservative raster window, and the native
aperture pipeline. It records color/depth-tested compositing, screen-aligned
or stable per-vertex UVs, film material, and the existing dissolve. A caller
passes an already-prepared, immutable `PortalDrawRequest`: the clip matrix
and packed vertices are copied; texture targets and film textures are
borrowed only until render-thread submission. Destination visuals are
opaque rendered color/depth here, not a dimension lookup or shader-pack
selection.

For this extraction, the existing native terrain backend still prepares its
layers, lightmap, props, sky and weather in `snapshot`. Scene owners still
decide when a frame can draw, how long it stays resident, when GPU fences
allow release, and what order scene, child, mask, seam, and particle passes
are submitted. Renderer code does not query capture, cache, portal routes,
server state, the dimension registry or a nesting graph. The current
integration passes the exact same source/host targets, scene readiness,
clip math, shader, sample mode, UV layout, film and depth state as before.

PMP and dimension-provider code should supply a prepared render request,
not add route methods to the renderer. A later optional backend can supply
the prepared frame if it can prove equivalent isolated GPU resources and
retirement; this seam does not run destination Iris shader programs.
Move the native terrain backend separately when its prepared visual payload
can be passed without the renderer depending on an environment observer.

The headless check asserts exact uniform/vertex upload values, copied input
independence, triangle winding, UV modes, raster fallback and mask bounds.
Game fixtures still call the same native draw path for clip, depth, weather
and film readback. Build/CPU checks do not by themselves establish GPU pixel
or performance parity.
