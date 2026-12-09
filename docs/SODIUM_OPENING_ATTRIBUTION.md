# Sodium opening attribution fixture

This test-only probe is based on beta `c522a4b`. It compiles in the Fabric gametest source set, not the production mod. It observes Sodium 0.9.2+mc26.3 and performs no rendering or buffer mutation. Setup installs only the SHA-512-pinned Sodium mod in a separate disposable test profile.

```sh
bash tools/prepare-sodium-ownership-fixture.sh
bash tools/record-portal-regression.sh --offline -PportalWorldOwnershipFixture -PportalBetaFixtureOnly
```

A real opening read from the current Minecraft level defines scope. An immutable scope joins the client-level identity, opening plane/axis and complete section coverage; each native meshing task captures that scope at entry. Tagged ownership carries the actual source BlockPos and Nether portal axis, never just texture, geometry, block names for unrelated translucency, or a coordinate whitelist. The fixture proves only a matching native section/result, submit time, current scope/level, and actual accepted upload to translucent storage. Later untraceable publication to the same section invalidates its evidence. Unknown/mixed ancestry cannot make an opening eligible. A complete result requires the full selected opening; two partial reports are not combined into runtime eligibility.

Exact `5b2ce59` real chunk scenes:

| Actual opening | Selected film quads | Other same-section portal film | Unrelated glass | Native opening eligibility |
| --- | ---: | ---: | ---: | --- |
| (34,81,19), X, section (2,5,1) | 12 | 12 | 12 | yes, 6 of 6 tiles |
| (-44,81,-29), Z, section (-3,5,-2) | 12 | 12 | 6 | yes, 6 of 6 tiles |
| (78,81,-44), X, section (4,5,-3) | 12 | 0 | 6 | no, 6 of 12 tiles |
| Same opening, section (5,5,-3) | 12 | 0 | 6 | no, 6 of 12 tiles |

The preceding `18ab9d0` run confirmed the two whole-opening scenes, but the crossing fixture wrote into an unloaded chunk and failed before proving partial eligibility. The later fixture waits for all affected chunks.

A future guarded Iris port should begin with this unchanged playable beta, add a standalone optional adapter, use a fresh real-camera proof and generational scope per live world, track the current matched local-index stream and region allocations, and keep multi-section/multi-command cases fail-open until fully proven. This test does not turn on shader substitution, make End/arrival claims, or import fixture-only heuristics from the separate Sildur GPU experiment. Preserve current destination lighting, projectile/entity handling, regression resources, and launcher.
