#!/usr/bin/env bash
# Prepare a disposable Sodium fixture without changing the Sodium or player profiles.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
profile="$PWD/build/portal-ownership-test"
stage=$(mktemp -d "${TMPDIR:-/tmp}/csp-ownership-fixture.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT

download() {
    local filename="$1" url="$2" sha512="$3"
    curl --fail --silent --show-error --location "$url" --output "$stage/$filename"
    (cd "$stage" && printf '%s  %s\n' "$sha512" "$filename" | shasum -a 512 -c -)
}

download 'sodium-fabric-0.9.2+mc26.3.jar' \
    'https://cdn.modrinth.com/data/AANobbMI/versions/bAZQdGpg/sodium-fabric-0.9.2%2Bmc26.3.jar' \
    'f3f260f204b8ce5e8777c2c73f537956755ec61f3817b0b78b5e5568e8aa40f14891f146475075109747665c7c88a45ca0ca9a8df3c68d79c58ecdaa8d8c4b93'

mkdir -p "$profile"/mods
cp -- "$stage/"*.jar "$profile/mods/"
printf 'Prepared %s\n' "$profile"
