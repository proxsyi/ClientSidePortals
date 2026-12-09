#!/usr/bin/env bash
# Record only the disposable Fabric client gametest framebuffer, never the desktop or a personal world.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
repo="$PWD"
if ! command -v ffmpeg >/dev/null 2>&1; then
    printf '%s\n' 'Install FFmpeg (with libx264) before running the visual regression.' >&2
    exit 2
fi
mkdir -p build/visual-regressions
run_dir=$(mktemp -d "$repo/build/visual-regressions/$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX")
frames="$run_dir/frames"
clips="$run_dir/clips"
mkdir -p "$frames" "$clips"
printf 'Visual review bundle: %s\n' "$run_dir"

# Pin the revision before Gradle compiles it, not after the encoder finishes.
# A commit made while a game test runs is not the revision the game loaded.
source_commit=$(git rev-parse HEAD)
working_tree=clean
if [[ -n "$(git status --porcelain --untracked-files=normal)" ]]; then working_tree=dirty; fi
game_status=0
./gradlew --console=plain runClientGameTest "$@" "-PportalMediaDir=$frames" >"$run_dir/gametest.log" 2>&1 || game_status=$?
encode_status=0
clip_count=0
shopt -s nullglob
for scene in "$frames"/*/; do
    [[ -f "$scene/000.png" ]] || continue
    name=$(basename -- "$scene")
    ticks=1
    if [[ -f "$scene/ticks-per-frame.txt" ]]; then
        read -r ticks < "$scene/ticks-per-frame.txt" || true
    fi
    [[ "$ticks" =~ ^[1-9][0-9]*$ ]] || ticks=1
    if ffmpeg -hide_banner -loglevel error -nostdin -framerate "20/$ticks" -i "$scene/%03d.png" \
        -vf 'pad=ceil(iw/2)*2:ceil(ih/2)*2' -c:v libx264 -pix_fmt yuv420p -movflags +faststart \
        "$clips/$name.mp4" 2>>"$run_dir/encode.log"; then
        clip_count=$((clip_count + 1))
        # Adjacent samples make a brief change or black frame easier to spot.
        # Raw ordered frames remain available where sampled footage is ambiguous.
        ffmpeg -hide_banner -loglevel error -nostdin -i "$clips/$name.mp4" \
            -vf 'fps=4,scale=320:-2,tile=4x3:padding=2:margin=2' -frames:v 1 \
            "$clips/$name-review.png" 2>>"$run_dir/encode.log" || encode_status=1
    else
        encode_status=1
    fi
done
if (( clip_count == 0 )); then
    encode_status=1
fi
{
    printf 'commit=%s\nworking_tree_at_start=%s\ncommit_at_finish=%s\n' "$source_commit" "$working_tree" "$(git rev-parse HEAD)"
    printf 'gametest_exit=%s\nrecording_exit=%s\nclips=%s\n' "$game_status" "$encode_status" "$clip_count"
    printf 'frames=frames/\nclips_and_contact_sheets=clips/\nlogs=gametest.log\n'
} >"$run_dir/result.txt"
cat "$run_dir/result.txt"
if (( game_status != 0 )); then exit "$game_status"; fi
exit "$encode_status"
