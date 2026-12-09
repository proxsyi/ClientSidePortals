#!/usr/bin/env bash
# Prepare a throwaway Iris profile without changing the Sodium or player profiles.
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
profile="$PWD/build/portal-iris-test"
stage=$(mktemp -d "${TMPDIR:-/tmp}/csp-iris-fixture.XXXXXX")
trap 'rm -rf -- "$stage"' EXIT

download() {
    local filename="$1" url="$2" sha512="$3"
    curl --fail --silent --show-error --location "$url" --output "$stage/$filename"
    (cd "$stage" && printf '%s  %s\n' "$sha512" "$filename" | shasum -a 512 -c -)
}

download 'iris-fabric-1.11.7+mc26.3.jar' \
    'https://cdn.modrinth.com/data/YL57xq9U/versions/vTN4NRGW/iris-fabric-1.11.7%2Bmc26.3.jar' \
    'd8d3312f77fc52a48e4a6cd836fda33669bdebcb4de0b8c0d30adc808b287330a533e0baef355cc1ce6336a26851d9775369a802a4666b7b7a6266af20088f42'
download 'sodium-fabric-0.9.2+mc26.3.jar' \
    'https://cdn.modrinth.com/data/AANobbMI/versions/bAZQdGpg/sodium-fabric-0.9.2%2Bmc26.3.jar' \
    'f3f260f204b8ce5e8777c2c73f537956755ec61f3817b0b78b5e5568e8aa40f14891f146475075109747665c7c88a45ca0ca9a8df3c68d79c58ecdaa8d8c4b93'

mkdir -p "$profile"/{mods,config,shaderpacks}
cp -- "$stage/"*.jar "$profile/mods/"
cp -R -- src/gametest/resources/shaderpacks/csp-iris-fixture "$profile/shaderpacks/"
printf '%s\n' 'enableShaders=true' 'shaderPack=csp-iris-fixture' > "$profile/config/iris.properties"
printf 'Prepared %s\n' "$profile"
