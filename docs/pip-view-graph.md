# PIP: Portal in Portal view graph

The view graph is a CPU policy layer. Two opt-in game fixtures exercise separate renderer bridges; the installed mod still uses its existing nested preview and arrival behavior.

- Route/projection adapters pass exact view identities plus physical framebuffer masks already clipped against the parent chain and visible terrain. A rectangle and covered-pixel estimate describe coverage; the identity must also distinguish the actual mask shape, camera, world/route, saved-scene generation and environment. The graph does not read a world, infer clipping from depth or open cache files.
- Schedule shallow views first, then favor the larger visible area among peers. Use native framebuffer density for the first two visible portal levels. From depth three, the scale caps correspond to 1440p, 1080p, 720p, 540p, 360p, etc. at 4K, proportionally smaller with other framebuffers. Never upscale a smaller clipped view or turn a still-visible deep opening into a terminal node just because of its depth.
- A mask with less than one pixel of projected coverage is terminal. The pixel and discovery work limits instead *defer* visible work; a compositor can preserve a compatible resident result instead of blanking it. There is no fixed maximum visible portal count or depth.
- Exact identical projected work can share a result. The graph orders real child draws before their parents and defers only alias dependencies that could sample themselves. Recurrences with different visible projections stay eligible; the total per-frame work limits bound them.
- The lease holds opaque assets without graphics dependencies. Rebind requires authoritative arrival, exact loaded aperture, and matching world/route/revision identity. Unknown/offscreen does not itself retire a resource; an unload or proven difference does.

Run `tools/check-pip.sh` with the project JDK for deterministic CPU tests. No graphics client or save is opened. A renderer bridge, cache readiness integration, stable recomposition under a real GPU budget, and in-game 3/5/8-level and multi-branch witnesses are separate gates before this can replace the default path.

## Isolated vertical fixture

`./gradlew --offline runClientGameTest -PportalPipVerticalFixtureOnly` selects a muted, development-only test and enables the bridge for that launch. The contract is four visible aperture depths (three entire nested links), using exact scoped snapshot records with stock Nether transforms. The fixture expects red, blue, yellow and lime readbacks from the successive scenes and reports each actual framebuffer extent. Level 1 and level 2 retain native physical density with scissor; their full-frame allocations are not cropped. Level 3 and level 4 use explicit smaller full-view targets to preserve normalized sampling without modifying the aperture shader.

This slice follows one visible candidate at each depth. The separate mixed fixture below covers End UV projections; this bridge does not enable arbitrary multiple child branches, in-game rebind of the new PIP graph, production activation or shader parity. The isolated graphics fixture passed on Minecraft 26.3 with Sodium 0.9.4 at `75db919`. On an 854×480 viewport the four target sizes were 854×480, 854×480, 673×378 and 556×312, with distinct measured colors at each depth. After the scene settled it made no stationary or offscreen child paints, retained all three indexed links after looking back, and revealed 81/81 deepest-color center pixels before a nearer blocker replaced them with 81/81 opaque host pixels and zero palette leaks. This is a test-only witness, not general PIP support.

## Mixed projective fixture

`./gradlew --offline runClientGameTest -PportalPipMixedFixtureOnly` is an independent muted development fixture. It teaches three exact cache links by crossing actual stock portals: Nether outer to Overworld, Overworld End entrance to the End, and the End exit to the Overworld spawn. There is no invented End↔Nether link. The fixture selects an observed indexed aperture at each hop without using the legacy 5×5 sight rays. The index is prepared off-thread from the exact scoped snapshot, and the route still requires the ordinary validated cache before drawing. The existing one-inner and all-Nether fixture discovery paths are unchanged.

The graph uses one homogeneous map per hop to translate clipped local viewport coverage into root screen pixels. A Nether screen view inherits its parent map; a fixed End view composes the map derived from the actual tile-aligned UV plane, including its perspective `w`. Disjoint painted End tiles are intersected separately so a hole cannot admit a child. The renderer still receives its local screen or stable-UV request, without a shader/layout change. CPU checks compare against direct world projection at an oblique camera pose, invert clipped bounds for the actual local sight ray, and compose two stable UV hops. At exact fixture revision `af27421`, the muted Minecraft 26.3 / Sodium 0.9.4 run counted 41,455 red pixels in the outer polygon outside the first End mask, 1,144 cyan pixels inside the first End mask but outside its child, and 104 green pixels inside the deepest projected mask. The actual targets were 854×480, 480×480 and 480×480; the deepest projected footprint in this fixture is small enough to remain at native target density under the framebuffer-scaled cap. The four-depth screen fixture separately demonstrates actual lower target sizes. Arbitrary visible branches, mixed arrivals and Iris are not enabled.

## Experimental branched fixture

`./gradlew --offline runClientGameTest -PportalPipBranchFixtureOnly` uses a disposable prepared topology with two separate child openings and one deeper opening nested through the left child. Exact parent/route bindings own their resources independently; a shared exact rendered view may be borrowed elsewhere without using its source aperture's mask. The planner admits the actual projected regions and draws compatible children before their parents. Ordinary gaze changes do not drop a branch; resource pressure may retire old offscreen work without changing a still-visible sibling.

Muted Minecraft 26.3 / Sodium 0.9.4 at `0472744` counted 5,090 red, 28,057 cyan and 22,951 lime pixels in separate exact root-space regions. Turning the left branch offscreen retained the right branch's identical GPU target, with 27,557 cyan pixels. This remains development-only. Repeated-link gameplay, mixed crossing leases, parity under Iris and full production activation are separate gates.

## Aligned repeated-route fixture

`./gradlew --offline runClientGameTest -PportalPipLoopFixtureOnly` teaches two scoped directed links in a disposable aligned topology. Each return moves the virtual camera farther back, so repeated physical routes make different clipped views instead of aliasing a photograph. Stock framed Nether apertures remain present as the fixture adds colored geometry around them.

The muted Minecraft 26.3 / Sodium 0.9.4 run at `a8bf145` reached eight visible aperture levels. It reopened neither link, and each of the seven nested occurrences had a distinct attachment and strictly smaller non-subpixel projected area. Exact annular red/blue samples at depths 2–7 contained 99,151, 21,888, 8,456, 2,616, 978 and 170 pixels. Depths 7–8 used 702×394 and 608×342 targets; depth 8 still occupied 8,839 root pixels. CPU checks separately reject equivalent dependency feedback. This does not qualify held-arrival resource adoption or Iris.

## Natural End exit crossing fixture

`./gradlew --offline runClientGameTest -PportalPipEndCrossingFixtureOnly` enables an experimental End-root PIP handoff. It records the real stock End exit and two ordinary Nether transfers in a disposable world, then takes the End exit again. The retained graph holds only owners from a successfully submitted aperture. The first live adoption requires the previously verified native landing and the matching loaded portal geometry. Looking away avoids paint without retiring the detached child and its deeper view; proven different geometry retires both.

The muted Minecraft 26.3 / Sodium 0.9.4 run at `5c2d95d` observed 7,744 deep lime pixels before crossing, 7,744 on the first held frame, and 5,330 on the first live child frame. Both child and grandchild retained identical scene, framebuffer and native mesh objects, including after a look away and back. The test also confirmed a changed live aperture retires the lease. The holder samples the saved canonical projection on transition; this verifies initial continuity, not a runtime topology rebuild or atomic camera-dependent sharpening. The existing one-inner default is unchanged.

## Narrow default-on candidate

The existing saved `nestedPortalPreviews` setting keeps its missing-key
default of **On**. For this candidate the normal graphical route uses PIP
rather than the legacy one-inner view on integrated stock singleplayer,
Minecraft 26.3 + Sodium 0.9.4, OpenGL, no loaded Iris, and confirmed stock
Overworld↔Nether/End snapshots. The verified normal-path graph test on the
earlier launch-opt-in branch used real stock transfers and three independent
colors. Re-run that fixture through this exact candidate's **default** before
promotion. Unsupported versions/backends, Iris (including shader-off), custom
pairs and remote servers still use the established one-inner path when On.
Off suppresses normal/held nested views and releases their resources, without
turning off the root or changing the independent snapshot arrival preference.

The private PIP crossing/adoption and sharpening tests still require their
own development flags, as do renderer experiments. This candidate does not
change any weather or sky settings. Destination precipitation already defaults
on and uses validated observations; native arrival-sky matching is still a
separate development-only no-Iris experiment. Full-view/scissor stays active,
not the experimental physical crop.
