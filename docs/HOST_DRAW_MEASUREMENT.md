# Source-world opaque draw measurement

The host-side question is separate from existing detached preview culling:
would source terrain already covered by a ready aperture be costly enough to
justify skipping its opaque draws? No production render behavior is changed.

## Reproduce on the pinned Sodium profile

Put only Sodium 0.9.4 for Minecraft 26.3 in the disposable game-test mod
directory (see [DEV_ENV.md](DEV_ENV.md)). Run:

```sh
./gradlew --offline runClientGameTest -PportalHostDrawMeasurement
```

The 8×6 end of the real unequal Survival fixture warms an existing saved
destination, then measures a reference trace and restarts the preview. Only in
this benchmark, remove the fixture’s near opaque source wall and add sparse
source terrain behind the aperture so wider/deeper candidates can be sampled.
The timed case separates detection/read/light (through session activation)
from meshing/first full-framebuffer aperture. It replays the same close
sidestep trace with measurement active. Two paired approaches start on the same floor 27 blocks away with the
camera explicitly facing away. The control disables only remembered-link
discovery through a game-test mixin; the candidate warms that same confirmed
opening. Both verify zero off-range draws and report command-to-first-exact
at the same final pose, without reducing framebuffer resolution. The regular unequal-route and
hidden-turn regression paths are unchanged and still run without this opt-in. These are local wall-clock p95 intervals, not
isolated GPU duration or an FPS claim. The activation sample is a fresh
preview from an already saved snapshot; it is not cold filesystem I/O or
first-ever portal travel.

The opt-in, game-test-only probes record SOLID membership after Sodium
has found a non-empty slice mask and then count those sections when the
actual batch is submitted, including frames when cached batches are reused.
The denominator counts section paths for each observed batch submission;
one section can produce several indexed draws. It is not GPU work saved.
Tracking membership is enabled for the whole test profile, but only the
instrumented window scans that membership on draw.
Samples enter the report only when the adjacent final frames both showed
the same completely drawn non-dissolving aperture. The inset mask requires
the whole padded section box to project strictly inside the portal and be
strictly behind it. That padding is valid only as a fixture convention;
production must verify real conservative mesh bounds before dropping a
command. Boundary cases stay in the denominator, not the candidate count.

There is no command interception in the shipped mod or the default game
tests. Iris is explicitly excluded from this fixture. A later optimization
would need separate exact same-pose before/after comparisons of host pixels,
rim/foreground depth and suitable GPU profiling, plus visible shadow,
reflection, and history checks for any shader pack with a documented
independent camera pass. No optimization of those passes is justified by
this measurement.
