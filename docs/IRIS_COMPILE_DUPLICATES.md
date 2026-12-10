# Iris arrival compile duplication trace

Run the pinned Iris 1.11.7 and Sodium 0.9.2 development profile, with Sildur's
Enhanced Default v1.20 Fast enabled. Use a disposable game-test save:

```sh
./gradlew --offline --console=plain runClientGameTest -PportalIrisRoute=arrival \
  -PportalIrisArrivalRawPipeline -PportalIrisCompileDuplicates \
  "-PportalIrisPack=Sildur's Enhanced Default v1.20 Fast.zip"
```

The trace follows actual dimension respawns and records the pinned Iris
`ShaderCreator.createShader` stage and exact final GLSL string equality
inside one `preparePipeline` call. It logs only a destination label, counts,
aggregate wall time in `glCompileShader`, and the subset for repeated pairs.
No GLSL, hash, shader/program object IDs, files, or snapshots are included in
the report. Data is not shared across passes, worlds, or processes. Neither
GL calls nor pipeline lifetime are altered; counters may legitimately report
zero duplicates. The fixture requires complete counters for both direction
destinations, not a performance result.

Repeated-call time is hypothetical work to investigate, not demonstrated
savings. It excludes later compile status or link waits where drivers can
defer work. Scope caps cause incomplete reports rather than guessed data.

## Scoped stage trial

On the same revision, append `-PportalIrisScopedStages` for the candidate; omit
it for the control. Compare same-direction arrivals with the same pack,
settings, and framebuffer. The only new cache is experimental and opt-in:
one render-thread pipeline-factory call with a verified current SDL context,
window, OpenGL capabilities, and device. It borrows only successful, immutable
stages with exact final source equality. Every program and link is fresh;
Iris keeps control of attach, attribute binding, and finalization.
Preexisting program/stage IDs are never adopted.

Scope exit preserves ordinary detach calls, releases any still-present owned
attachment recorded during a discarded/failed construction, deletes each
owned stage once on its owning context, and requires zero surviving IDs.
Initial unsupported context or a bounded-cache miss uses ordinary Iris;
ownership/context violations abort the isolated test rather than touch
unverified objects. No objects survive between constructors. The route
witness requires real avoided calls, fresh link accounting, and successful
cleanup in both directions. A timing difference still requires paired runs.
