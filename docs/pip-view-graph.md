# PIP: Portal in Portal view graph

This is a CPU policy layer, not a new in-game rendering path. The installed mod still uses its existing nested preview and arrival behavior.

- Route/projection adapters pass exact view identities plus physical framebuffer masks already clipped against the parent chain and visible terrain. A rectangle and covered-pixel estimate describe coverage; the identity must also distinguish the actual mask shape, camera, world/route, saved-scene generation and environment. The graph does not read a world, infer clipping from depth or open cache files.
- Schedule shallow views first, then favor the larger visible area among peers. Use native framebuffer density for the first two visible portal levels. From depth three, the scale caps correspond to 1440p, 1080p, 720p, 540p, 360p, etc. at 4K, proportionally smaller with other framebuffers. Never upscale a smaller clipped view or turn a still-visible deep opening into a terminal node just because of its depth.
- A mask with less than one pixel of projected coverage is terminal. The pixel and discovery work limits instead *defer* visible work; a compositor can preserve a compatible resident result instead of blanking it. There is no fixed maximum visible portal count or depth.
- Exact identical projected work can share a result. The graph orders real child draws before their parents and defers only alias dependencies that could sample themselves. Recurrences with different visible projections stay eligible; the total per-frame work limits bound them.
- The lease holds opaque assets without graphics dependencies. Rebind requires authoritative arrival, exact loaded aperture, and matching world/route/revision identity. Unknown/offscreen does not itself retire a resource; an unload or proven difference does.

Run `tools/check-pip.sh` with the project JDK for deterministic CPU tests. No graphics client or save is opened. A renderer bridge, cache readiness integration, stable recomposition under a real GPU budget, and in-game 3/5/8-level and multi-branch witnesses are separate gates before this can replace the default path.

## Isolated vertical fixture

`./gradlew --offline runClientGameTest -PportalPipVerticalFixtureOnly` selects a muted, development-only test and enables the bridge for that launch. The contract is four visible aperture depths (three entire nested links), using exact scoped snapshot records with stock Nether transforms. The fixture expects red, blue, yellow and lime readbacks from the successive scenes and reports each actual framebuffer extent. Level 1 and level 2 retain native physical density with scissor; their full-frame allocations are not cropped. Level 3 and level 4 use explicit smaller full-view targets to preserve normalized sampling without modifying the aperture shader.

This slice follows one visible candidate at each depth. It does not yet wire mixed End UV projections, arbitrary multiple child branches, in-game rebind of the new PIP graph, production activation or shader parity. The fixture is prepared, but its pixel and sizing assertions remain unverified until a graphics run is authorized.
