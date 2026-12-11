# Packaged private beta eligibility (passive startup only)

The only connected behavior is optional installation of a passive Sodium
atlas observer. It does not enable rendering, transitions, commands, or a
new default. Run `./gradlew --offline checkPackagedLocalPortalBetaPolicy`
for CPU checks without starting a Minecraft client.

- Startup: the exact path is Fabric's config directory (normally
  `<gameDir>/config`) plus `client_side_portals_local_beta.properties`.
  The sole accepted line is `packagedLocalPortalBeta=true` (no terminator,
  LF, or CRLF). Missing, unreadable, malformed, linked, and other values
  stay off. The pinned loader derives this path from its game directory;
  the gate does not invoke Fabric's directory-creating accessor. The mod
  does not create this file; ordinary settings do not
  read or rewrite it. Restart required: the mixin gate makes one
  immutable startup decision. JVM system properties are not consulted
  for this policy, and Fabric development mode is not modified.
  Packaged eligibility requires client, no Iris, Minecraft 26.3,
  Fabric Loader 0.20.1, Fabric API 0.169.0+26.3 and Sodium 0.9.4+mc26.3.
  The passive observer grants no sampler use; consumption remains dev-only.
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
