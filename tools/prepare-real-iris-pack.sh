#!/usr/bin/env bash
# Install a pinned publisher shader ZIP in the disposable Iris test profile only.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
case "${1:-}" in
    sildur)
        file="Sildur's Enhanced Default v1.20 Fast.zip"
        url='https://cdn.modrinth.com/data/2jvH1Rcl/versions/YDBpsjn0/Sildur%27s%20Enhanced%20Default%20v1.20%20Fast.zip'
        digest='18ccabf38c2b4c364b01d225b4beaab0489f23af4e0eb9e900aea68616c026d36985d561b7eaf1a1aed063cf8aebe10d8e85ffe361b8afa58e6c9a9963b50319'
        ;;
    complementary)
        file='ComplementaryReimagined_r5.10.zip'
        url='https://cdn.modrinth.com/data/HVnmMxH1/versions/RKfUB9VC/ComplementaryReimagined_r5.10.zip'
        digest='edced01fb330af215ac73b8d9d31011565089f971f87145b87f413f40ee2128b48970aed26f8e5e879899647ec847b3eefca64bfc013aabbcf25275a207f663d'
        ;;
    *) echo "Choose sildur or complementary." >&2; exit 2 ;;
esac
./tools/prepare-iris-fixture.sh >&2
profile="$PWD/build/portal-iris-test"
stage=$(mktemp -d "${TMPDIR:-/tmp}/csp-iris-real.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT
curl --fail --silent --show-error --location "$url" --output "$stage/$file"
(cd "$stage" && printf '%s  %s\n' "$digest" "$file" | shasum -a 512 -c - >&2)
python3 - "$stage/$file" <<'PY'
from pathlib import PurePosixPath
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as archive:
    paths = [PurePosixPath(name) for name in archive.namelist()]
    if any(path.is_absolute() or '..' in path.parts or path.suffix.lower() in
           {'.exe', '.dll', '.jar', '.dylib', '.so', '.sh', '.bat', '.command', '.app'}
           for path in paths):
        raise SystemExit('Unexpected executable or path in shader ZIP')
    if not any(path.parts[0] == 'shaders' and path.suffix in ('.fsh', '.vsh') for path in paths):
        raise SystemExit('No shader programs in ZIP')
PY
cp -- "$stage/$file" "$profile/shaderpacks/"
printf '%s\n' 'enableShaders=true' "shaderPack=$file" > "$profile/config/iris.properties"
printf '%s\n' "$file"
