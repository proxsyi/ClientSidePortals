#!/usr/bin/env python3
"""Stage one pinned LOD profile without changing a Minecraft installation."""
import argparse
import hashlib
import json
import pathlib
import tempfile
import urllib.parse
import urllib.request


def digest(path):
    with path.open("rb") as jar:
        return hashlib.file_digest(jar, "sha512").hexdigest()


def stage(mods, artifact):
    name, url, sha512 = (artifact[key] for key in ("filename", "url", "sha512"))
    origin = urllib.parse.urlsplit(url)
    if pathlib.Path(name).name != name or origin.scheme != "https" or origin.hostname != "cdn.modrinth.com":
        raise ValueError("Invalid pinned artifact location")
    destination = mods / name
    if destination.is_symlink():
        raise ValueError(f"Preview fixture artifact must not be a symlink: {name}")
    if destination.exists():
        if digest(destination) == sha512:
            return
        raise ValueError(f"Existing artifact has the wrong hash: {name}")
    with tempfile.TemporaryDirectory(prefix="lod-stage-", dir=mods) as temporary:
        pending = pathlib.Path(temporary) / name
        request = urllib.request.Request(url, headers={"User-Agent": "ClientSidePortals fixture setup"})
        with urllib.request.urlopen(request, timeout=30) as response, pending.open("wb") as output:
            resolved = urllib.parse.urlsplit(response.geturl())
            if resolved.scheme != "https" or resolved.hostname != origin.hostname:
                raise ValueError("Unexpected artifact download redirect")
            size = 0
            while chunk := response.read(128 * 1024):
                size += len(chunk)
                if size > 96 * 1024 * 1024:
                    raise ValueError("Fixture artifact exceeds the download budget")
                output.write(chunk)
        if digest(pending) != sha512:
            raise ValueError(f"SHA-512 mismatch for {name}")
        destination.hardlink_to(pending)


def main():
    root = pathlib.Path(__file__).resolve().parents[1]
    lock = json.loads((root / "docs/lod-fixtures.lock.json").read_text())
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("profile", choices=lock["profiles"])
    args = parser.parse_args()
    build = root / "build"
    mods = build / f"portal-lod-{args.profile}" / "mods"
    if any(path.is_symlink() for path in (build, mods.parent, mods)):
        raise SystemExit("Refusing to stage through a linked build directory")
    mods.mkdir(parents=True, exist_ok=True)
    artifacts = [lock["sodium"], lock["profiles"][args.profile]]
    extra = set(mods.glob("*.jar")) - {mods / item["filename"] for item in artifacts}
    if extra:
        raise SystemExit("Fixture already contains extra mods; do not mix compatibility profiles")
    for artifact in artifacts:
        stage(mods, artifact)
    print(f"Verified {args.profile} artifacts in {mods.relative_to(root)}; no game was launched.")


if __name__ == "__main__":
    main()
