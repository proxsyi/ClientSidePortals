# End loading foreground witness

The instant End crossing can replace the centered native loading UI only
when an accepted End hold has a confirmed landing pose and a submitted
snapshot frame. It does not change transfer timing, snapshot selection,
camera mapping, native narration, or backdrop handling.

For the pinned Sodium client in a disposable muted profile, select
`-PportalNaturalEndForegroundWitness` for `runClientGameTest`. It reuses
the End route fixture with ordinary native loading and no forced holds,
and includes cold, first credits, known routes in both directions, and
changed respawn controls. The test-only observer records the first 12
extraction decisions, plus totals, in each applicable crossing. It never
skips an extraction or delays readiness.

- `NO_MATCHING_HOLD`: native presentation; distinguish absent/declined
  retention from a subsequently rejected landing with retained/rejected
  counter deltas.
- `AWAITING_POSE`: hold accepted but the destination packet has not
  confirmed the landing for use.
- `AWAITING_FRAME`: pose confirmed but there is not a submitted snapshot
  frame; the native background and foreground are still required.
- `COVERED`: submitted destination pixels should replace both native
  elements. Presence of native foreground over this phase is a failure.

A zero-observation crossing means the native loading screen never
extracted during that route. It does not prove the foreground replacement
was exercised. Capture consecutive in-game frames if verifying that the
initial native backdrop itself is absent; a clean covered frame does not
rule out an earlier `AWAITING_POSE` or `AWAITING_FRAME`.
