#!/bin/bash
# GPU: isolated disposable client. Never run concurrently with another test client.
set -eu
cd "$(dirname "$0")/.."
test -z "$(git status --porcelain)"
: "${PIP_SODIUM_JAR:?Set to the pinned Sodium 0.9.4+mc26.3 artifact}"
: "${PIP_PERF_OUT:?Set to an absolute private log directory}"
case "$PIP_PERF_OUT" in /*) ;; *) exit 1;; esac
digest=d606baea4b347afd1b210e0d27a465946e0ca0a78af61dd25b620c54637e68bdb5bd2075ad9d58b14f859e7ed837babffd746ee3b51fe4e02c00aa09650d0c3b
test "$(shasum -a 512 "$PIP_SODIUM_JAR" | awk '{print $1}')" = "$digest"
run_dir=build/portal-client-test
out="$PIP_PERF_OUT"
mkdir -p "$run_dir/mods" "$out"
cp "$PIP_SODIUM_JAR" "$run_dir/mods/sodium-fabric-0.9.4+mc26.3.jar"
test "$(find "$run_dir/mods" -type f | wc -l | tr -d ' ')" = 1
git rev-parse HEAD > "$out/source.txt"
printf 'Sodium SHA512=%s\nJVM visible processors=2\n' "$digest" >> "$out/source.txt"
uname -sm >> "$out/source.txt"
java -version >> "$out/source.txt" 2>&1
for ((i=1;i<=${PIP_REPEATS:-2};i++)); do
    heights="${PIP_HEIGHTS:-480 720}"
    if ((i % 2 == 0)) && [[ "$heights" == '480 720' ]]; then heights='720 480'; fi
    for height in $heights; do
        case "$height" in
            480) drawable=${PIP_DRAWABLE_480:-1708x960};;
            720) drawable=${PIP_DRAWABLE_720:-2560x1440};;
            *) exit 1;;
        esac
        log="$out/${height}p-render-two-processors-$i.log"
        test ! -e "$log"
        ./gradlew --offline --console=plain runClientGameTest -PportalPipBranchFixtureOnly -PportalFixtureProcessors=2 \
            "-PportalPipCombinedPerfHeight=$height" "-PportalPipCombinedPerfDrawable=$drawable" > "$log" 2>&1
        grep -Fx 'soundCategory_master:0.0' "$run_dir/options.txt" >/dev/null
        grep -E 'PIP warmup mode=|PIP retained offscreen|PIP steady phase=' "$log"
    done
done
