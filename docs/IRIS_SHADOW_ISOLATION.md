# Iris portal-film shadow isolation

## Verified baseline

Sildur’s Enhanced Default 1.20 Fast with Iris 1.11.7 and Sodium 0.9.2 casts a colored shadow from the stock Nether portal film. In the controlled aperture scene, the same floor sample had 4,066 purple pixels with a Client Side Portals preview, 4,066 with the stock portal alone, and zero after disabling only the pack’s Colored Shadows option in the isolated test. The option is restored after the test. Disabling it does not fix the mod: it also disables unrelated colored shadows. The separate, late aperture pass is already isolated from the host pack’s final transform. The proposed work concerns the stock film’s contribution to the earlier shadow map.

## Why the current hook cannot suppress this safely

- Iris’s documented shadow callback submits additional draws after opaque terrain. The pinned Iris implementation still calls `ChunkSectionsToRender.renderGroup(TRANSLUCENT)` later in its shadow pass; the callback cannot filter those existing draws. That pass also includes unrelated glass and other translucency.
- The pinned Sodium implementation batches the translucent quads into region meshes. `TranslucentGeometryCollector` can split and reindex quads for sorting. The final `BuiltSectionMeshParts` retains vertex segments and a buffer, not the owning block or portal opening. `DefaultChunkRenderer` selects either the shared quad index buffer or the regional local index buffer when submitting the batch. Trimming a draw count, filtering an entire section, or changing the regular index allocation can therefore remove glass or corrupt normal camera drawing. Iris already keeps independent shadow and regular draw-batch maps in `MixinRenderRegion`, but the regional geometry/index storage still needs a safe isolated representation.
- Current-frame eligibility is not available when Iris requests caster geometry. Iris swaps the level render state’s camera matrices to the shadow view inside `ShadowRenderer.renderShadows`. Our `HostProjectionMixin` draws the portal after `LevelRenderer.render` returns, and `PreviewSession.draw` resolves the current pose, section selection, mesh readiness, and dissolve behavior only then. The previous frame’s complete preview, a merely warm cache, or the shadow camera pose is not proof that a preview can be submitted for this frame. A camera turn, pending snapshot, dimension change, or resource reload can invalidate that assumption.

## Proposed opt-in adapter

1. Preflight from the real camera before entering Iris’s shadow scope. Publish an immutable, single-frame ticket for one exact aperture only when a complete detached selection, current level/models, host target and projection, and zero dissolve are already available. Reuse that exact prepared selection during later aperture composition. Missing prerequisites, a turn, an invalidation, or an unsupported backend keep normal shadows; never use a previous frame’s ticket.
2. Carry exact portal-film quad provenance from model emission to the final per-section representation **after** the renderer’s quad splitting or reordering. Validate ownership against the prepared aperture and the section/build generation. Do not infer ownership from vertex color, pack name, texture ID, or a whole section.
3. At the translucent **shadow** submission only, use a separate index list or disjoint shared-index runs that omit the identified quads. A sorted/indexed backend needs an independently owned buffer with its own allocation and lifetime; a shared-index backend may submit contiguous retained quad runs. Normal camera draws, other translucent casters, opaque/cutout terrain, and uncached opening behavior must remain unchanged. Each renderer adapter is optional and must leave the original draw untouched when its ABI, allocation, or provenance is unknown.
4. Keep the first prototype pinned to the verified Iris/Sodium pair. Prove same-section cyan glass still casts, a stock portal without a complete preview still casts, an eligible aperture no longer casts purple, shader reload/relink/near-plane motion restores fallback promptly, and regular view/foreground pixels are unchanged. Profile warm and moving p95 frame times plus shadow-draw counts before enabling it. No runtime suppression is implemented or enabled by this document.

The glass/no-preview floor fixture is in `IrisShaderActivationTest.verifySildurStockShadow`, exercised by the pinned Sildur profile and `-PportalIrisShadowDiagnostic`. The global pack toggle is deliberately a **test-only negative control**. Use the contrasting glass footprint to reject an adapter that accidentally removes a whole layer or section.

References: [Iris API v0](https://github.com/IrisShaders/Iris/blob/26.1/common/src/api/java/net/irisshaders/iris/api/v0/IrisApi.java) and the pinned fixture JARs from [Iris 1.11.7](https://modrinth.com/mod/iris/version/vTN4NRGW) and [Sodium 0.9.2](https://modrinth.com/mod/sodium/version/bAZQdGpg).


## Measurement-only preflight

The optional developer fixture observes a permit before the host camera is replaced by the Iris light camera. It demands the exact current real camera/projection, level, host target, options, lit aperture and completed geometry revision, checks the resident coverage again, then compares with the eventual complete aperture submitted to the same target. The normal render path and all shadow inputs remain untouched. This experiment tests an already-warmed stationary opening, looking away, and disabling the preview. It does not grant permits for new views or establish portal-quad provenance. The logged mean is only this check's wall time, not a frame-time benchmark.

```sh
pack="$(./tools/prepare-real-iris-pack.sh sildur)"
./tools/record-portal-regression.sh --offline -PportalIrisSmoke -PportalBetaFixtureOnly \
  -PportalIrisNetherFixtureOnly -PportalIrisShadowPreflight -PportalIrisShadowDiagnostic \
  "-PportalIrisPack=$pack"
```

This invocation focuses the real-pack aperture check on the Nether routes and does not rerun the independent End-route visual fixture.

### Why movement remains fail-open

The stock shadow submission is earlier than the detached draw. Its stationary measurement can verify that the existing detached selection is still valid for exactly the same pose. It cannot extrapolate the coverage for a turn or strafe. In the later Nether draw, aperture faces, clipped frustum, entry side, and visibility are derived from the current pose; the active session can then change the selected sections and pump completed native mesh uploads before making the final coverage decision. A warm cache alone covers neither new section picks nor the current aperture.

The next safe measurement would extract this calculation into a pure, shared camera/aperture plan. The early call should accept only already-resident sections, freeze the precise resource and geometry generation being referenced, and make no uploads, camera changes, or coverage substitutions. The later composite should consume the same plan rather than duplicate its calculation, and report whether plan identity and submitted coverage still matched. Keep runtime caster filtering disabled until this proof and per-quad ownership both exist.

With Minecraft 26.3, Iris 1.11.7, Sodium 0.9.2 and Sildur’s Enhanced Default 1.20 Fast (recorded fixture source `792df2b`), all eight stationary offers matched the aperture that actually composed, all eight were observed by Iris's shadow callback, and none were missed. The stationary window averaged 25.15 µs over 36 checks (28 denied). At changed camera positions during a 12-tick strafe, all 47 checks were denied (6.98 µs mean). At changed camera poses during a ten-step −12° to +12° yaw sweep, all 31 checks were denied (11.48 µs mean). Neither motion window offered or missed a permit. These means measure only preflight and are neither an FPS result nor a general shader pack claim. This fixture does not certify the End or enable shadow filtering.

### Exact current-camera prototype: rejected for filtering

The isolated current-camera experiment (pinned fixture commit `7758c6d`) derives aperture geometry and the exact section predicate before shadow rendering without advancing traversal, compiling or uploading meshes, or editing draw state. It compares an ordered immutable section list and the full view/selection key against what was actually submitted. An active session, live source portal, stable options/model set/geometry generation and already-resident exact coverage are required. The renderer still submits every normal shadow draw.

The Sildur fixture failed the strict strafe check: 31 offered, 1 matched, 30 missed, 17 denied. The preceding candidate `5e10bbd` had 26 offered, 0 matched, 26 missed and 22 denied. Both real Nether aperture checks preserved 625/625 sampled destination pixels in the first run, but that does not validate the preflight. The diagnostic run stopped at strafe, before yaw, its post-motion negative controls, and the complete glass/recording tests. Those checks are not certified for these revisions.

In bounded mismatch examples from the other Nether route, the source pose (position/yaw/pitch), host attachment/size, active renderer session, snapshot/model references, geometry revision, side, and exact ordered resident sections matched; the rendered view-projection and full selection key did not. No float tolerance or set-only substitute is safe for admitting a caster permit. Iris 1.11.7 snapshots real camera state, replaces its view/projection with light matrices inside `ShadowRenderer.renderShadows`, then restores them; the comparison has not established which matrix source differs across that boundary. Minimum next refactor: log separate pre-Iris and pre-composite view-rotation and uploaded-projection components, then gate an adapter on the single authoritative effective projection actually used by both stages. Keep the separate post-submit comparison and consider a pinned before-`renderShadows` observation only after verifying real view matrices are still available there. Do not enable runtime removal on this branch.

### Pinned post-bob measurement

The exact runtime bracket in `8dac94c` located the matrix change: the camera projection and uploaded projection did not change, while `viewRotationMatrix` (e.g. element indices `0145689acd`, zero-based column-major hex) and its effective projection product changed between the early GameRenderer call and Iris shadow entry. It was unchanged across Iris's shadow return and aperture composition. The pinned Iris `MixinModelViewBobbing.iris$renderLevel` wraps that invocation and premultiplies `CameraRenderState.viewRotationMatrix` with `bobStack` before calling the vanilla renderer. Neither camera position nor yaw alone exposes this change. The bracket observed 3,107 entries, restores and compositions. The early strafe (43 offered/1 matched/42 missed/13 denied) and turn (34/0/34/0) failed strict comparison.

In the follow-up `712415c`, the diagnostic preflight moved to vanilla `LevelRenderer.render` HEAD, inside the pinned Iris bob wrapper and before the light-camera substitution. It compares current exact section membership to the actual submitted list, requires stable generation and scope, and rejects any camera or projection component mismatch with a bitwise comparison, not a tolerance. The exact traces show no changed matrix elements after that later hook. In the full Nether fixture, 30/30 offered strafe permits matched (16 denied); 31/31 offered yaw permits matched (0 denied); no offered motion permits were missed. All 8 offered stationary permits matched across 33 checks. Looking away and disabling preview both denied current permits. The trace covered 3,281 entries, 3,281 restores and 3,281 deferred compositions. Means for the isolated probe were 54.64 µs while strafing, 86.33 µs while turning, and 21.07 µs in the stationary window; they exclude tracing overhead and are not frame times.

This only validates the pinned Iris/Sodium/Nether measurement. It is not permission to remove caster geometry: the independently verified source-quad provenance and isolated indices/backend path are still missing. Normal rendering is not changed, shader status is not generalized to arbitrary packs, and the End is not certified here.

### Measured Sodium staging provenance (not index/draw proof)

The isolated pinned fixture at `56e3ca7` observes source `BlockState` and `BlockPos` inside Sodium's regular model rendering. It associates each native four-vertex append with its owning block, follows the actual slice-copy order in `ChunkBuildBuffers.createMesh`, and checks each observed slice length and the final `BuiltSectionMeshParts` vertex segments. It does not read or write GL buffers. Unsupported versions, unowned slots and modified meshes do not earn a positive removal decision; diagnostics remain disabled outside the development run.

Pinned Sildur Fast / Iris 1.11.7 / Sodium 0.9.2 data:

| Fixture | Final CPU staged quads | Portal | Glass | Unknown | Mixed vertex segments |
| --- | ---: | ---: | ---: | ---: | ---: |
| Portal with no glass | 96 | 96 | 0 | 0 | 0 |
| Portal with independent cyan glass in the same section | 128 | 96 | 32 | 0 | 1 |
| Same section rebuilt with CSP preview disabled | 128 | 96 | 32 | 0 | 1 |

In each glass case the native staging order starts with glass quad ordinals `[0,8)`, portal `[8,16)`, glass `[16,18)`, portal `[18,26)`, and continues interleaving. The glass counts, ordered ranges and Sildur floor footprints are identical with or without the preview. This directly rules out trimming a whole vertex segment to remove the stock portal caster. These ordinals refer to final CPU vertex staging, not the order of a sorted local index stream or a submitted draw range.

For the split path, the pinned Sodium sources have two explicit seams. `FullTQuad.splittingCopy(parent)` creates a child from exactly one source quad, so an independently tracked origin can be deliberately propagated there. `FullTQuad.writeToBuffer` rewrites the actual slot via `writeExternal(..., quadCountToVertexCount(writeToIndex), ...)` after copying the original slices in `createModifiedTranslucentMesh`; skipped, reused, conflicting or untraceable write slots must stay unknown. Link the ownership sidecar to both the same mesh publication and the section/sorter generation before interpreting a local index stream. The sorter and renderer may still use shared indices or locally generated indices, and regular versus shadow batches differ in Iris. No stage may infer final indexed ownership from a quad's position, texture, color, section membership, or coincident offset.

Independent arrival warning: the pinned post-bob log additionally contained Iris messages for missing `snapshot_sky` and `snapshot_solid` entries in its override list. Passing the shadow/provenance fixtures does not establish seamless arrival rendering or general Iris stability.
