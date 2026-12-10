# PIP performance qualification

This diagnostic compares the existing single nested preview with the three-level
branch fixture, in the **same source build**, fixed seed, route cache setup,
camera and fixed illumination. It is not a same-work speedup benchmark: the
branch mode paints more content. Ordinary builds do not enable the counters or
branch graph via this harness.

In a fresh disposable pinned Sodium 0.9.4 worktree, use
`PIP_SODIUM_JAR=... PIP_PERF_OUT=/absolute/private/logs scripts/qualify-pip-perf.sh`.
For a short first smoke use `PIP_HEIGHTS=480 PIP_REPEATS=1`. With GPU time
available use the default 480p/720p/1080p, two matched repetitions each in
alternating order, then repeat with normal workers for a reference.
`PIP_WORKERS=2` constrains advertised processors, not physical CPU frequency,
GPU throughput, VRAM or storage. Do not generalize from this host to older
hardware without a measurement there. Record host, OS, refresh/pacing,
whether the client was foreground, other competing clients and any thermals.
Immediately before sampling, the test calibrates the exact **Minecraft main
render target** (854x480, 1280x720, 1920x1080), which is what determines the portal
work. It checks and logs SDL logical and physical drawable separately, requires
both samples in a pair to have the same drawable as well as render extent, and
stops if either drifts. A Retina client may use a physical 1708x960 drawable for
854x480 internal rendering; that is a 480p-*render* test, not physical 480p.
Pin that physical drawable explicitly in both samples with
`PIP_EXPECTED_DRAWABLE=1708x960`.
For an explicitly chosen observed render target, use
`PIP_OBSERVED_EXTENT=856x482`; the pair is labeled by exact extent.
Run alone and keep the app in focus.

- Read wall-clock callback intervals (p95/p99, 80 per window) and portal CPU
  recording separately. Neither is GPU execution time. This OpenGL diagnostic
  does not issue supported asynchronous GPU timestamp queries and logs
  `GPU-timer=n/a`. Avoid glFinish or synchronous readback in the measured window.
- Measure request to root and completed cache lookup to root separately.
  These are client-observed times with game-test poll granularity, not a
  scanout or strict first-frame guarantee. Count existing root fallback events.
- Root submissions, detached terrain passes/section draw commands, branch
  tile repaints and branch composition operations are distinct, not
  interchangeable. Summed branch mask area is projected polygon coverage
  in host pixels (may overlap or be counted at a different layer); it is
  not GPU fragments, and it is not counted for the single-nested control.
  Validate colors by readback only outside the timed window.
- Report allocated and peak attached bytes using RGBA8 + D32 logical sizes;
  these exclude device alignment, staging, atlas and driver allocations.
  Zero reallocations and almost no branch repaints in a warm fixed view
  are meaningful only if the branch color assertions passed.
