#!/usr/bin/env bash
# Enable only in this checkout's disposable Iris fixture.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
mkdir -p build/portal-iris-test/resourcepacks
cp -R src/gametest/resources/resourcepacks/csp-split-fixture build/portal-iris-test/resourcepacks/
python3 - <<'PY'
from pathlib import Path
path = Path('build/portal-iris-test/options.txt')
lines = path.read_text().splitlines() if path.exists() else []
lines = [line for line in lines if not line.startswith(('resourcePacks:', 'incompatibleResourcePacks:'))]
lines.extend(('resourcePacks:["vanilla","fabric","file/csp-split-fixture"]','incompatibleResourcePacks:[]'))
path.write_text('\n'.join(lines) + '\n')
PY
