#!/bin/bash
# Runs muted local GPU fixtures. Use only a disposable worktree and never overlap other fixtures.
set -eu
cd "$(dirname "$0")/.."
test -z "$(git status --porcelain)" || { echo 'Commit diagnostics before sampling' >&2; exit 1; }
: "${PIP_SODIUM_JAR:?Set to the pinned Sodium 0.9.4+mc26.3 artifact}"
: "${PIP_PERF_OUT:?Set to an absolute private log directory outside this worktree}"
case "$PIP_PERF_OUT" in /*) ;; *) echo 'Use an absolute PIP_PERF_OUT' >&2; exit 1;; esac
run_dir=build/portal-client-test
output="$PIP_PERF_OUT"
mkdir -p "$run_dir/mods" "$output"
digest=d606baea4b347afd1b210e0d27a465946e0ca0a78af61dd25b620c54637e68bdb5bd2075ad9d58b14f859e7ed837babffd746ee3b51fe4e02c00aa09650d0c3b
test "$(shasum -a 512 "$PIP_SODIUM_JAR" | awk '{print $1}')" = "$digest"
artifact="$run_dir/mods/sodium-fabric-0.9.4+mc26.3.jar"
cp "$PIP_SODIUM_JAR" "$artifact"
test "$(find "$run_dir/mods" -type f | wc -l | tr -d ' ')" = 1 || { echo 'Remove extra mods from the disposable fixture only' >&2; exit 1; }
workers="${PIP_WORKERS:-2}"
passes="${PIP_REPEATS:-2}"
git rev-parse HEAD > "$output/source.txt"
printf 'Sodium SHA512=%s\nJVM visible processors=%s\n' "$digest" "$workers" >> "$output/source.txt"
uname -sm >> "$output/source.txt"
java -version >> "$output/source.txt" 2>&1
if [[ -n "${PIP_OBSERVED_EXTENT:-}" ]]; then
    [[ "$PIP_OBSERVED_EXTENT" =~ ^[1-9][0-9]{2,3}x[1-9][0-9]{2,3}$ ]]
    sizes="extent-$PIP_OBSERVED_EXTENT"
else
    sizes="${PIP_HEIGHTS:-480 720 1080}"
fi
drawable_arg="-PportalPipPerfDrawable=${PIP_EXPECTED_DRAWABLE:-}"
for size in $sizes; do
    if [[ "$size" == extent-* ]]; then
        size_arg="-PportalPipPerfExtent=${size#extent-}"
        label="$size"
    else
        size_arg="-PportalPipPerfHeight=$size"
        label="${size}p-render"
    fi
    for ((repeat=1;repeat<=passes;repeat++)); do
        modes='baseline branch'
        if (( repeat % 2 == 0 )); then modes='branch baseline'; fi
        expected_geometry=''
        for mode in $modes; do
            log="$output/$label-${workers}workers-$repeat-$mode.log"
            ./gradlew --offline --console=plain runClientGameTest -PportalPipBranchFixtureOnly \
                "-PportalPipPerf=$mode" "$size_arg" "$drawable_arg" "-PportalFixtureProcessors=$workers" > "$log" 2>&1
            grep -Fx 'soundCategory_master:0.0' "$run_dir/options.txt" >/dev/null
            geometry="$(sed -n 's/.*PIP steady mode=[^ ]* \(render=[^ ]* drawable=[^ ]*\) workers=.*/\1/p' "$log")"
            test -n "$geometry"
            if [[ -n "$expected_geometry" && "$geometry" != "$expected_geometry" ]]; then
                echo "Mismatched pair: $expected_geometry vs $geometry" >&2
                exit 1
            fi
            expected_geometry="$geometry"
        done
        for mode in $modes; do
            grep -E 'PIP warmup mode=|PIP steady mode=' "$output/$label-${workers}workers-$repeat-$mode.log"
        done
    done
done
