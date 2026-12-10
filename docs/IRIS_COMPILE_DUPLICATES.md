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
