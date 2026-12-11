# Packaged private beta eligibility (unwired)

This policy does not enable a mixin, command, renderer, transition, config
reader, or new default. Existing development and installed behavior is
unchanged. Run `./gradlew --offline checkPackagedLocalPortalBetaPolicy` for
pure CPU checks; no Minecraft client launches.

- Startup: a future reader accepts only the exact persisted
  `packagedLocalPortalBeta=true` in this mod's own config, with restart
  required; missing/unreadable/malformed/other values stay off. Do not
  take JVM properties or set Fabric development mode. The pure policy
  requires a packaged client, no Iris, Minecraft 26.3, Fabric Loader
  0.20.1 and Fabric API 0.169.0+26.3 (all pinned in `gradle.properties`),
  and Sodium 0.9.4+mc26.3 (validated in the pinned dev fixture, not a
  required dependency for normal installs). Early eligibility could
  install only an optional passive atlas observer; it is not permission
  to use any render path.
- Later: require a current unpublished private integrated world, exact
  OpenGL profile, functioning native renderer and actual matching host
  projection. At the detached draw, borrow only the verified current
  same-world/renderer/open-blocks-atlas/live compatible sampler, only on
  SOLID non-frame-bridge terrain with Fancy Leaves and NONE filtering.
  Absent/stale/lost/replaced resources, unsupported configurations,
  LAN/remote and the disabled config keep the original fallback.
- Arrival: target only a real stock Nether→Overworld transfer using
  private authority, confirmed landing and matching usable snapshot.
  The observer publishing a stock portal commit can know private server
  and route, not renderer state; the consuming client must recheck the
  late eligibility and reject stale witnesses. Preserve saved Snapshot
  Arrival and Destination Precipitation settings independently. Preserve
  existing sky/fog/phase/actual rain guards. No new server network traffic.
- Connection points for a separate reviewed slice: split
  `PreviewMeshProbe.register` so eligible runtime registration does not
  expose the debug commands, expand only qualified host projection
  observation and necessary retained-arrival registration/commit/cleanup
  to that mode, keep existing dev-only End/legacy/debug/experimental
  selectors separate, and test failure paths when projection or retained
  snapshot cannot be verified.

A later independent packaged test should use a fresh muted non-dev
Fabric installation with the remapped exact jar and pinned dependencies.
Check default-off/native fallback, then explicitly enable and restart
only the disposable profile. Show a genuine stock Nether return with a
known warm two-way route in wet stock Overworld: actual same-atlas
borrow, native landing and real held atmosphere with no readiness
spoofing. Include absent/changed ownership and opt-out controls. Dev smoke
does not attest any packaged result.
