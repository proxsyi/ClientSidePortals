# Development environment

Keep local agent configuration and private project notes outside the published repository.

- Minecraft 26.3, Fabric Loader 0.20.1, Fabric API 0.169.0+26.3, Loom 1.19.7, Gradle Wrapper 9.8.2.
- Java 25; use the bundled IntelliJ JetBrains Runtime 25 for enhanced class redefinition on macOS. Use an OS/architecture-appropriate JBR on other machines.
- Local run mods: Sodium 0.9.4, Hotwire 0.9.7.3 beta, Hotwire MCP 1.0.0, Mod Menu 21.0.2, and its dependency Text Placeholder API 3.2.0+26.3. See `dev-mods.lock.json` for artifact provenance. They are not release dependencies.
- Rust/Cargo 1.94.0 available locally. `native/` has a dependency-free geometry core and standalone tests. Gradle builds and bundles the Rust visibility library for the current host by default.
- The per-project `run/` folder is isolated from personal gameplay. Use a disposable save. Keep `run/`, `.mcp.json`, and credentials out of Git. Player preferences belong only in the local run directory; do not copy saves, server lists, account data, pack assets, or other mods from a gameplay profile.

Example on macOS with IntelliJ installed, from the repository root:

```bash
export JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew --console=plain build
cargo test --manifest-path native/Cargo.toml
./gradlew --console=plain -PportalEnhancedReload runClient
```

Leave the dev client running while editing Java. In another terminal, use the same JAVA_HOME and run `./gradlew --console=plain classes clientClasses`. Open the Hotwire menu with its configured key or `/hotwire` to see applied builds and diagnostics. Native libraries are not assumed to hot-reload.

## Agent handoff

Read the project’s development rules, inspect the working tree, and reuse the current dev client if healthy. Hotwire MCP provides authenticated Streamable HTTP on loopback while the client runs. Read the current port and bearer token locally from `run/config/hotwire-mcp.json` without printing them. Keep the ignored project-root `.mcp.json` set to `{"mcpServers":{}}` to prevent Hotwire from auto-registering with an agent. Create this placeholder before the first launch if it is missing; preserve any unrelated server entries. Do not register a client by default. On an explicitly approved agent handoff, verify the receiving client supports the transport and follow its project-scoped connection procedure. Never put secrets in agent memory, chat, source control, or Notion.

First meaningful check: launch an isolated world, confirm the scaffold appears in the client log, and verify a benign code change reloads in place. The baseline is not proof of portal behavior.

Verified locally: Gradle builds, the Sodium client gametests, and the Rust unit suite pass. The loopback Hotwire MCP responded and a Java build reloaded without a client restart. The client game test checks the Rust section broad phase against an independent eight-corner oracle.

## Native visibility

Java prepares the camera and aperture planes from Minecraft inputs; Rust checks terrain sections against those planes and the exit plane. Visible resident selection batches up to 64 candidates in one native call, retaining the packed inputs while geometry, camera chunk, and render distance are unchanged. Sparse admission checks still use scalar Rust. Builds include the Rust library for the host OS and CPU. A host build is not a universal artifact; use per-platform builds until a multi-platform binary bundle is verified. Unsupported packages, invalid overrides, and ABI mismatches leave portals vanilla and log a diagnostic once, rather than duplicating visibility math in Java.

Normally no override is needed. To test a separately built local library, pass its absolute path with `-PportalNativeGeometry=/absolute/path/to/library`. Gradle enables Java 25 native access in its client runs. This is local client code only; no server resource or world data supplies the library.

The CPU parity check runs with `build`. To measure the complete resident-selection step (including range filtering, packing when needed, the native call, and ordered output), run `./gradlew --offline -PportalBenchmarkVisibility checkPortalResidentVisibility`. It compares Java reference, scalar Rust, and batched Rust, including a cold repack and a mixed case. This is not a game FPS or GPU benchmark.

## Nether snapshot checks

Run `./gradlew checkPortalSnapshots` for a headless Minecraft palette and block-light check. It tests negative coordinates, known empty sections vs. missing chunks, bad portal keys, duplicate/out-of-range sections, old schemas, and light across a captured chunk boundary. For a live fixture, add `-PportalSnapshotDir=/path/to/save/client-side-portals` to validate the queried save's captures without changing them.

Use a disposable Creative world with an ordinary lit Nether portal. Cross, spend long enough outside the exit to clear vanilla's cooldown, then cross back. The dev log should report an opening confirmed in each direction; the save holds one compressed cache entry for viewing from each observed opening. These caches are local test artifacts, not source files. Do not use accelerated tick sprint as the baseline for observing crossings.

The viewer key is the world save directory plus dimension, aperture corner, axis, and size. Once the exit is confirmed, the reverse preview prepares directly from the departing client’s copied snapshot while the validated disk cache writes separately. A stale cache read cannot replace the fresh capture. Snapshots distinguish absent columns from loaded empty sections. Vanilla timing and rendering remain unchanged. The light adapter reconstructs native block light and Overworld skylight from detached block state. The detached light values matched six live block/skylight samples across a roof and a chunk boundary in the fixture. Saved biome tint also matched the fixture. Full visual parity across dimensions, lighting conditions, and packs is not established.

## Detached preview prototype

Run `./gradlew runClientGameTest` to test real Minecraft section meshing and offscreen composition in an isolated test world under `build/portal-client-test/`. For the Sodium compatibility pass, place the pinned Sodium JAR from `dev-mods.lock.json` in that test directory's `mods/` before launch. The dedicated test launch mutes Minecraft master volume in that fixture directory (also for Iris). Mute any manually launched disposable clients in their own game directory before launch, never the player’s QA instance. Do not copy personal saves or account data. The test checks native mesh output, isolated color/depth targets, aperture clipping, foreground occlusion, actual in-world pixel changes, and immediate invalidation when the source opening is broken.

In a regular dev build, cross a linked Nether portal in both directions, then look at the opening from nearby. The preview activates automatically from the saved destination once prepared. Use `/cspmesh preview` to force the nearest linked preview for debugging, `/cspmesh stop` to turn it off, or `/cspmesh auto` to re-enable detection. This proof starts with the exit section, then considers the full saved terrain and incrementally meshes sections within the view and a hidden look-ahead margin. The resident cache limits sections and GPU buffers independently; Nether openings can use either aligned or rotated axes. The developer beta also tests unequal openings without scaling either frame. It retains vanilla portal behavior, runs in development only, and is not a release feature. Sodium tests cover rapid turns, real rotate/relink paths, portal depth and clipping, block/sky light comparisons, and representative biome tint. Broad fluid and shader fidelity and frame-exact transition parity remain unverified.

### Nether crossing proof

In Survival, the vanilla countdown runs only as Minecraft permits. Near a usable Nether preview, the same depth-tested aperture mixes in Minecraft’s animated purple portal texture at no more than 14% opacity. The cue fades with distance and is off during Creative crossings and physical walk-through dissolves. Walking through or retreating before the transfer commits does not start destination loading. A short aperture dissolve reveals the actual source world as the player walks out; entering again after clearance uses the new approach side. The pre-commit dissolve is separate from the snapshot-to-live arrival fade. On a confirmed local Nether crossing, **Mods → Client Side Portals → Configure → Snapshot arrival** is on by default. The destination snapshot is rendered from the actual moving camera while live terrain meshes finish. Movement still uses live collision and begins only after the server has confirmed the arrival and the nearby collision chunks are present. Once live terrain is ready, a short eased handoff reveals nearby newly loaded terrain and entities together from the current camera. A genuinely timed Survival transfer uses the faint violet pixel breakaway; its clock starts on the first visible destination snapshot, so synchronous renderer initialization cannot consume the effect before a frame exists. Instant transfers use the plain fade. Neither effect adds extra waiting or holds player input. Fast scene updates near the player can delay the start briefly, but cannot restart a fade already in progress; new objects after the handoff render normally. If the scene still has not stabilized 2.5 seconds after input becomes available, the overlay yields to the native view rather than showing stale data indefinitely. Turning the setting off uses native arrival loading without the cached overlay. Missing or mismatched captures go straight to vanilla loading without a decorative wait. A validated snapshot only shows a small loading cue if genuine preparation lasts long enough; it does not put a blocking message over playable terrain. The snapshot may show stale blocks briefly and does not support interactive world changes independently of the live server. Dedicated-server transitions do not use this mode. A previously observed stock End transfer in a private integrated game uses the same arrival pipeline if the exact portal tile, destination, landing position and orientation match the observed transfer and its first position packet. It uses the plain fade instead of the timed peel. The first End exit credits, unknown routes and changed spawn points remain native. Hiding the HUD does not skip or prolong a valid snapshot fade and does not show the optional finishing text.

### End route proof

The isolated client test crosses an End entrance and an eight-tile return opening with a bedrock hole. End previews use the exact lit source tiles and the observed arrival position and direction, not an assumed matching frame. A fixed destination camera uses the successful landing position and the vanilla packet’s absolute/relative angle rules. A stock entrance preserves the player’s current pitch and uses west yaw; the exit keeps the last server-confirmed respawn facing. The scene is sampled by world-positioned, perspective-correct UVs, so walking sideways changes the shape of the window, not which terrain each tile shows. A changed server-side respawn point is unknown until another real transfer. The shared asynchronous native section compiler and visible coverage check hold a cold End preview until its saved view is ready; after that, only known unready terrain is masked while full-detail meshes upload. Vanilla is retained until the route is available and after a tile changes. To try it in a throwaway dev save, visit the End, return normally, then look down into the entrance from above. The first return still uses the normal credits flow. Use `./gradlew -PportalEndFixtureOnly runClientGameTest` for the focused route, including the coverage barrier and close oblique return. To exercise retained arrival in the same muted disposable fixture, set `JAVA_TOOL_OPTIONS="-DclientSidePortals.testEndHeldArrival=true -DclientSidePortals.testSnapshotArrival=true"` for that command. The focused test checks HUD-visible and F1-hidden held presentation and fade completion, first native credits, zero timed peel, and a valid changed respawn using zero stale held frames. This is not live remote terrain or a released feature.

The detached terrain pass keeps Minecraft’s solid, cutout, and translucency layers separate. Fast leaves render opaque; enabling Cutout Leaves keeps the native holes. For an already visible preview, a settings change rebuilds affected leaf meshes rather than replacing the whole aperture with vanilla film. Glass and cutout plants keep their own masks. Translucent quads are sorted and depth-tested without writing depth; the Sodium test checks actual stained-glass GPU pixels against the same scene without glass. Large overlapping translucent scenes, fluids, and shader packs still need separate checks.

### Experimental Nether pixels

Run `/cspmesh pixels` in the dev instance to toggle an optional Nether overlay. It gives sampled texels depth using a single instanced cube draw and the currently animated vanilla portal sprite. The grid is scaled and capped for large openings. The effect is off by default; profiling it and checking more viewing angles and renderer combinations are still open.

A prepared Nether crossing predicts vanilla's landing position and yaw from the source and saved destination opening. If the actual placement disagrees, it discards that view and leaves vanilla loading in control. The aligned Survival fixture now links to a real, separately built vanilla destination. A covering dissolve is not proof of frame-exact continuity, especially for rotated or relinked routes.

Run `/cspmesh stats` once to start a bounded timing sample and again to stop and see p95 CPU time for the preview render submission (before the optional overlay), incremental section compilation, and pixel effect. It does not wait for the GPU or measure overall frame time. Use comparable views and separately test larger snapshots, multiple visible openings, and the effect off/on before setting a release budget.

### Vanilla loopback and gameplay capture

The optional dedicated-server fixture runs an unmodified 26.3 server on `127.0.0.1` only. Supply the official server JAR from a versioned Minecraft installation with its sibling `libraries/` directory, and a vanilla `eula.txt` the operator has personally accepted. The runner launches the server main class with that installation's dependency JARs on the classpath:

```sh
python3 docs/scripts/vanilla_loopback.py --server-jar /path/to/minecraft/versions/26.3/server-26.3.jar --eula /path/to/minecraft/eula.txt --persistent-cache
```

It allows only the synthetic test player, uses a disposable world under `build/`, and stops both processes on exit. The client tests real Survival transfers, persists only locally observed snapshots, and checks a return preview. No server plugin, custom portal packets, or peer sharing is used. With `--persistent-cache`, the fixture asserts that the client selected the ordinary persistent server scope under `<game directory>/clientsideportals/servers/` and reopens the same snapshot files after reconnecting to the same endpoint and seed. The production key is derived from the normalized configured endpoint, port, and server-provided seed fingerprint. A replacement world with the same endpoint and seed is not distinguishable at lookup time and may reuse stale local snapshots until new captures replace them. No world identity or snapshot data is sent to the server or other clients. For a delayed run, add `--one-way-delay-ms 150 --offline` to the same command. This inserts roughly 300 ms round trip on a loopback-only TCP relay without changing bytes or server code. The pinned Sodium client and stock 26.3 server passed real Survival transfers and rendered both locally confirmed return views in this delayed case. It does not cover authentication, Internet jitter/loss, multiplayer proxies, or production online server cache support.

Use `-PportalMediaDir=run/showcase` with the isolated client gametest to record actual PNG frames for short clips. The capture is off by default and must never be pointed at a personal save. The optional pixel effect now shares the preview submission; `/cspmesh stats` distinguishes CPU figures with and without it.

### Known End aperture discovery

The ordinary sparse sight rays remain the first path. When they miss,
the developer client can use up to sixteen confirmed End openings in
the current exact cache scope. It only checks already loaded, matching
tiles above the portal plane and within the existing 20-block draw range.
An exact clipped tile supplies an aimed witness ray; loaded-world terrain
occlusion and the complete current opening must agree before the existing
cache reader is used. This fallback projects at most 36 tiles and traces
at most four witness rays per discovery pass, with no new worker, mesh
budget, or draw mode. Fresh sessions without a witnessed opening still use
normal discovery. A cold destination may still wait for its existing
mesh coverage guard; this does not certify first-frame rendering or
change the facing, crossing transition, or normal launcher behavior.

### Snapshot decorations

Cached drops with available item-atlas sprites render as bounded, depth-tested billboards. The preview does not instantiate or tick any entity. Captured block entities retain only type and position. A regular single chest with a matching saved block state uses the native closed model and atlas texture. Dynamic models, open lids, inventories, and text are not restored. Unknown item models fall back to omission rather than invented geometry. The Survival return fixture verifies live apple/chest capture and offscreen readbacks verify the apple and native closed chest pixels.

Stationary previews reuse their detached terrain texture for up to 48 ms, while composing the aperture and optional animated swirl every frame. Camera, clipping, target-size, or loaded-mesh changes bypass reuse. The bounded refresh allows native atlas textures to keep updating. The two-visible-portal regression compares full wall-clock render intervals with one preview and with no previews; those intervals include display pacing and GPU waits, not isolated GPU timing.

The larger stationary fixture uses 631 saved sections and builds a view-dependent subset. Changing Minecraft’s render distance can admit new sections without opening the entire capture. The offscreen terrain pass uses a conservative raster window and checks identical final pixels for a 512×288 asymmetric aperture. Combined wall-frame results vary across runs; these tests do not guarantee refresh-rate or GPU timing on other systems.


### Confirmed Nether link prewarm

A bounded list remembers confirmed Nether links in the current world session.
With no visible or nearby match, an already-loaded, still-lit opening can
prepare its saved terrain before the player turns toward it. A distant
approach prioritizes a closer predicted view; the actual camera still
governs the full-resolution draw mask and exact first-frame readiness.
A remembered link uses a non-rendering slot until an ordinary clear sight
ray hits the exact local opening. It cannot draw, suppress the native portal
outline, or coexist with another active preview. This does not discover
unknown links, load chunks, or widen the draw range.

The opt-in measurement lives on the isolated benchmark checkout at
`822ecc5`, not in the playable build. With the pinned Sodium test JAR installed,
run `./gradlew --offline --console=plain runClientGameTest -PportalHostDrawMeasurement`
there. One Apple M5 run using the same 8×6 approach and final pose reported
520 ms to the exact 854×480 frame without remembered-link discovery and
112 ms with it (0 versus 184 resident sections while looking away). Both
cases drew zero off-range apertures. Those historical timings predate the
non-rendering slot and do not characterize the combined build. The ordinary
Sodium regression also checks that a remembered opening can warm behind an
opaque wall without drawing, then draws only after removal.

## Developer beta fixtures

Use `./gradlew --console=plain runClientGameTest -PportalBetaFixtureOnly` to run the focused unequal-frame and projectile test. Omit that flag for the full regression. The beta fixture makes a real Survival round trip between differently sized portals. Both masks keep their local dimensions; the far obsidian cut face and violet dust are drawn without moving any blocks.

The local projectile cue works from the common Minecraft projectile type, not an entity allowlist. It submits a renderer-owned visual state to the detached aperture; unsupported render paths are omitted rather than turned into new entities. This is an aperture-clipped, brief visual prediction, not proof that a projectile arrived or an exact native model for every projectile. It creates no entity, collision, damage, or network traffic. The fixture covers an arrow model, thrown items, a Wither skull custom render path, and rejection of obstructed and out-of-aperture predictions.

Stock 26.3 owns real projectile transfers. A headless vanilla loopback check found the same exact UUID for an arrow and a snowball near the Nether exit after each left the source. The source client only receives the normal removal notification when tracking stops: it has IDs, not a cause, destination, hit, or new coordinates. Never interpret that packet as confirmation or simulate effects in the unseen level. When a player enters the destination and the server actually tracks the projectile there, native rendering and impacts take over.

### Manual preview quality checks

- The detached target matches the main framebuffer size. The screen-space scissor limits where it draws; it does not downscale the view. Test at windowed and high-DPI sizes when comparing quality and frame pacing.
- Both Nether portal directions use full native detail only. Start preparing an already-observed route up to 32 blocks away; draw within 20. Compile the current view first, then the hidden view margin and nearby geometry on both faces. Three CPU workers can prepare exact meshes without calling the GPU; upload the ready buffers on the render thread. Never show a lower-detail proxy or present an incomplete set of visible saved geometry as the destination. A cold cache can still show the vanilla film while exact geometry is prepared. After a linked portal shows a complete preview, coverage gaps keep drawing the current camera. Depth-limited neutral covers mark unready saved sections without exposing distant holes or hiding nearer known geometry. No flat frame is reused and the established aperture does not fall back to full vanilla film during ordinary movement. Exact current sections have scheduling priority, including slots not used by speculative work. New cached sessions seed nearby predictions before the next draw. Background preparation queues the predicted main view and the exact opposite-face view before narrow guards, wider margins, or distance-only work; speculative uploads preserve the opposite guard while it is relevant. The Nether coverage proof measures only aperture polygons surviving the same GPU near plane; invisible faces cannot require extra geometry. Mesh readiness does not change native fog.
- Fresh captures include the destination's native sky, fog and lighting inputs. In local singleplayer, the Overworld preview samples the integrated server's actual destination environment over time, so keeping the camera still does not freeze day/night lighting. Without that authority, use the cached environment rather than inferring a clock. The Overworld uses Minecraft’s sun and moon textures, actual moon phases, native stars, and the destination’s weather inputs on that same clock. Weather particles are visual only and opt-in, as described below. The End retains Minecraft’s own End sky texture; the Nether has no celestial layer.
- The detached mesh retains animated block and fluid sprite IDs and keeps the native texture animation live with Sodium's visible-only setting. On atlas reload, rebuild from the saved block states rather than reusing old sprite coordinates. The disposable full-suite resource-pack test changes a real texture, compares cached portal pixels, and restores the default fixture pack without another crossing. No block entity simulation is run for snapshots.

### Recorded visual regression review

With Java 25 and FFmpeg (libx264) available, run `./tools/record-portal-regression.sh --offline` from the repo root. It uses the same disposable client fixtures and preserves screenshots, frame sequences, MP4s, contact sheets, logs, and exit codes under `build/visual-regressions/`. For the targeted quality suite, add `-PportalBetaFixtureOnly`. Maven/Fabric prerequisites and the optional local Sodium JAR are the same as for `runClientGameTest`.

The full suite alternates exact readiness and forced gaps while changing the camera position, yaw, and pitch in the established aperture. It checks current-frame terrain colors and rejects the vanilla film even during sustained gaps. The `portal-flash-stress` clip contains the same 24 scripted poses for visual review; they are not real-time gameplay footage. Keep this fixture in the full suite when changing aperture selection, terrain scheduling, or crossing behavior. The detached terrain GPU check uses the same red marker behind clear and stained glass, foliage, a bottom slab, and a solid control. The marker must survive the transparent layers, appear through leaf gaps and above the slab only, and disappear behind the full block. A separate captured-snapshot roof fixture checks native skylight above and beneath a solid roof, moves a glowstone lamp from west to east, and compares actual GPU samples at noon and midnight. A disk round trip also verifies a powered redstone lamp stays lit and illuminates nearby terrain when the entire chunk with its power source is excluded from the capture. This is saved-state lighting, not remote redstone simulation or shader-pack cast shadows.

Review the generated clips and original frames for visible seams, patches of missing terrain, movement or animation jumps, wrong sky colors, and black frames, even when assertions pass. Capture performs GPU readback and frame sampling; it is **not** a frame-pacing benchmark or a lossless real-time replay. Run the standard suite separately for timings. Partial recordings are retained when a test fails. Never aim the recorder at a personal save or commit generated output.

### Close-frame motion and destination props

- Nether apertures composite both native film planes at host depth. Matching frames bridge the inner obsidian surfaces up to the detached clip plane with the native atlas and destination lighting; unequal frames retain the separate trimmed behavior. Grazing view angles no longer pick one film plane by perpendicular distance alone. The detached pass uses the same effective projection as the live scene, including Minecraft’s view bob and screen tilt. Walking around the frame or jumping the camera is not a crossing; physical passage inside the aperture still uses the deliberate dissolve. Inside the lit film only, an aperture-sized recovery mask covers the blind spot when the GPU near plane clips both physical faces. A preview from the previous level cannot render on the new level after respawn.
- Local singleplayer previews may sample native dropped items and boat state in an already-loaded destination within 24 blocks. The sampler never requests a chunk, spawns an entity, or sends cross-client data. A successful empty sample replaces old props; when the destination unloads the last observed placement is visual only. A new crossing saves updated placement.
- Item bob/spin and ordinary 3D item/boat models use Minecraft's own render state in the detached pass. Special item passes such as glint, boat passengers, and live multiplayer entity sharing are not covered. Old cache files without boat records remain readable.
- The focused visual recorder exercises physical strafing as well as close camera poses, and records a newly observed destination item and boat in the same lit opening.

### Grazing-angle and snapshot coverage

- Capture the complete saved height of each already-loaded column in the client’s render radius. Extreme section-budget limits retain nearer complete columns and omit whole farther columns; they never turn partial columns into air.
- The aperture scheduler clips near-camera quads before perspective division, rejects sections wholly behind the destination plane, and builds in-aperture sections before the look-ahead band. Top-level previews retain at most 960 GPU meshes under a 112 MiB vertex budget; known empty meshes cost no GPU slot. Nested previews use their own smaller budget. No forced chunk loads are issued.
- Preserve native quad winding and block-atlas mipmaps for cutout terrain, including double-sided crossed plants. Disable only the vanilla block-selection outline on an active Nether portal film, not outlines on obsidian or other blocks.
- The detached boat path uses Minecraft’s normals and separate packed destination sky and block light samples. Terrain and boats use the destination lightmap when a profile is available. The dropped-item path is separate.

### LOD compatibility gates (not yet supported)

Keep these separate from the installed Sodium playtest. After the Iris smoke check, start with [Voxy 0.2.21 beta](https://modrinth.com/mod/voxy/version/5tsTC1sY) and Sodium 0.9.4 without Iris on a native OpenGL 4.6 GPU. That Voxy build declares Iris 1.12 and newer incompatible, so do not force a shared loader profile. Apple's bundled Voxy natives do not change macOS's OpenGL version; treat the optional [GLA bridge](https://modrinth.com/mod/gla/version/3y0lo8dU) as a separate experiment. Use [Distant Horizons 3.4.1 for 26.3](https://modrinth.com/mod/distanthorizons/version/IhoXrCRh) independently, starting without shaders.

Check a disposable confirmed portal pair with a near occluder and a landmark beyond native view distance but within the LOD distance. First prove the provider is drawing outside the aperture. Then look for the far marker inside the aperture from multiple poses, without a leak, frame freeze, or lower-detail replacement of the original snapshot. Host coexistence is not proof of destination LOD. Test each provider separately before trying a combined profile; don't claim a mode that the provider disabled.

## Destination precipitation

On by default when no preference has been saved. Turn off **Destination precipitation** in Mod Menu → Client Side Portals → Settings to opt out. In a development instance, `./gradlew -PportalPreviewWeather runClient` can force it on without changing the saved setting. Cross from the Overworld during precipitation to record the departure region again: snapshots made before weather support or with the option off do not retroactively gain weather. A last-observed dry or missing observation stays dry, as do the Nether and End. The preview draws the observed rain/snow intensity and type using Minecraft's native weather column geometry, animation and textures, but adds no impacts, sounds, lightning or world changes. Changes after snapshot capture are not synchronized.

`./gradlew -PportalWeatherFixtureOnly runClientGameTest` selects the focused weather fixture without forcing the weather option on. In a fresh test directory it samples actual Overworld precipitation and roof heights; checks animation, clipping, detached terrain depth and daylight against weather-off controls; verifies the final composite remains inside the aperture; and crosses into the Nether to check the actual return aperture draws its saved precipitation.

`./gradlew --offline runClientGameTest -PportalCustomDimensionFixtureOnly` runs two real stock End routes to custom IDs using the default registries. The dry Nether-type control checks detached biome/fog/skylight, exact landing and orange aperture pixels. The Overworld-type control saves dry plains precipitation columns, then measures native midnight and verifies actual rain renders from the exact private integrated destination while the End host stays dry. It does not imply custom-weather packet support on remote servers or arbitrary custom shaders.


### Cached preview preparation at join

In a private local save, the developer client starts looking for a nearby
known portal after the authoritative join position instead of waiting for
the rendered camera's regular discovery interval. It only inspects
already loaded source chunks and reuses the confirmed disk route and
renderer. The early lane makes at most four scans in the first twenty
client ticks after login, starts at most one cache job, and rechecks the
same level, nearby position, full opening, and file stamp before use.
It does not gate login, claim an unready view, or suppress the stock
portal for missing, changed, or late data. The existing cache read,
mesh and draw readiness may still miss the first visible frame; a muted
disposable rejoin test is required to measure that frame.

Ordinary multiplayer connections have no enabled persistent disk scope.
A later server implementation needs a reliable server/world identity
through reconnect and resets, trustworthy nearby portal geometry after
the position and chunk packets, and a destination snapshot previously
observed by this client. Address alone is not a safe cache key. This
change adds neither ordinary remote cache persistence nor new packets.
The opt-in development loopback fixture uses a fresh local cache directory
per login, so an unverifiable route from a prior session remains vanilla.
