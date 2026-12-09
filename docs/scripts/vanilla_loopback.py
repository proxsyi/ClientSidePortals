#!/usr/bin/env python3
"""Run the optional, loopback-only vanilla server portal fixture."""
import argparse
import hashlib
import json
import pathlib
import queue
import secrets
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import uuid

ROOT = pathlib.Path(__file__).resolve().parents[2]


def choose_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def start(args, cwd, label, output, log):
    proc = subprocess.Popen(args, cwd=cwd, text=True, stdin=subprocess.PIPE,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, bufsize=1)

    def read():
        with (log / (label + ".log")).open("w", encoding="utf-8") as file:
            for line in proc.stdout:
                file.write(line)
                file.flush()
                output.put((label, line))
        output.put((label, None))

    threading.Thread(target=read, daemon=True).start()
    return proc


def server_commands(server, *commands):
    for command in commands:
        server.stdin.write(command + "\n")
    server.stdin.flush()


def prepare(server):
    ow = "execute in minecraft:overworld run "
    ne = "execute in minecraft:the_nether run "
    server_commands(server,
                    ow + "fill -4 79 -6 5 79 5 minecraft:stone",
                    ow + "fill -1 80 2 2 84 2 minecraft:obsidian",
                    ow + "fill 0 81 2 1 83 2 minecraft:air",
                    ow + "setblock 0 81 2 minecraft:fire",
                    ne + "fill 1 49 1 13 53 11 minecraft:air",
                    ne + "fill 1 48 1 13 48 11 minecraft:obsidian",
                    ne + "fill 4 48 3 4 52 6 minecraft:obsidian",
                    ne + "fill 4 49 4 4 51 5 minecraft:air",
                    ne + "setblock 4 49 4 minecraft:fire",
                    "gamemode survival @a",
                    ow + "tp @a 1 80 -3.5 0 -9")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--server-jar", required=True, type=pathlib.Path)
    parser.add_argument("--eula", type=pathlib.Path, default=ROOT / "run/vanilla-server-consent/eula.txt")
    parser.add_argument("--java", default=shutil.which("java") or "java")
    parser.add_argument("--media-dir", type=pathlib.Path)
    parser.add_argument("--test-isolation", action="store_true", help="Run a second, same-seed server on another loopback port.")
    args = parser.parse_args()
    if not args.server_jar.is_file():
        parser.error("Supply the unmodified 26.3 server JAR.")
    if not args.eula.is_file() or not any(line.strip() == "eula=true"
                                         for line in args.eula.read_text(encoding="utf-8").splitlines()):
        parser.error("Use a vanilla EULA file that the operator has personally accepted; no acceptance is changed here.")
    test_dir = ROOT / "build"
    test_dir.mkdir(exist_ok=True)
    log = pathlib.Path(tempfile.mkdtemp(prefix="portal-vanilla-", dir=test_dir))
    print(f"Loopback fixture logs: {log}", flush=True)
    port = choose_port()
    other_port = choose_port() if args.test_isolation else None
    while other_port == port:
        other_port = choose_port()
    seed = secrets.randbelow(2**62)
    # Use the synthetic client's offline UUID, not a public name lookup.
    digest = hashlib.md5(b"OfflinePlayer:Player0", usedforsecurity=False).digest()
    test_player = {"uuid": str(uuid.UUID(bytes=digest, version=3)), "name": "Player0"}
    output = queue.Queue()

    def prepare_process(cwd, listen_port, label):
        cwd.mkdir(exist_ok=True)
        shutil.copyfile(args.eula, cwd / "eula.txt")
        (cwd / "server.properties").write_text(
            f"server-ip=127.0.0.1\nserver-port={listen_port}\nonline-mode=false\nenable-rcon=false\n"
            "white-list=true\nenforce-whitelist=true\nenforce-secure-profile=false\n"
            'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains","features":false,"lakes":false}\n'
            f"level-type=minecraft:flat\nlevel-seed={seed}\nview-distance=6\nsimulation-distance=5\n",
            encoding="utf-8")
        (cwd / "whitelist.json").write_text(json.dumps([test_player]), encoding="utf-8")
        return start([args.java, "-Xmx1G", "-jar", str(args.server_jar.resolve()), "--nogui"], cwd, label, output, log)

    server = prepare_process(log, port, "server")
    other = None
    ready = set()
    client = None
    passed = False
    deadline = time.monotonic() + 420
    try:
        if other_port is not None:
            other = prepare_process(log / "other-world", other_port, "other")
        while time.monotonic() < deadline:
            label, line = output.get(timeout=max(0.1, deadline - time.monotonic()))
            if line is None:
                if label in {"server", "other"}:
                    raise RuntimeError(f"Vanilla server exited early; see {log / (label + '.log')}")
                if not passed or client.wait(timeout=10):
                    raise RuntimeError(f"Loopback game test failed; see {log / 'client.log'}")
                print("Vanilla loopback fixture passed.", flush=True)
                return
            if label in {"server", "other"} and "Done (" in line and client is None:
                ready.add(label)
                server_commands(server if label == "server" else other,
                                "execute in minecraft:overworld run forceload add -16 -16 15 15",
                                "execute in minecraft:the_nether run forceload add 0 0")
                if len(ready) == (2 if other is not None else 1):
                    options = [str(ROOT / "gradlew"), "--no-daemon", "--console=plain", "runClientGameTest",
                               f"-PportalVanillaPort={port}"]
                    if other_port is not None:
                        options.append(f"-PportalVanillaOtherPort={other_port}")
                    if args.media_dir:
                        options.append(f"-PportalMediaDir={args.media_dir.resolve()}")
                    client = start(options, ROOT, "client", output, log)
            if label != "client":
                continue
            if "CSP_LOOPBACK_CONNECT_OK" in line:
                prepare(server)
            elif "CSP_LOOPBACK_ENTER" in line:
                server_commands(server, "execute in minecraft:overworld run tp @a 0.5 81 2.5 0 0")
            elif "CSP_LOOPBACK_SIDE" in line:
                server_commands(server, "execute in minecraft:the_nether run tp @a 1.5 49 5.5 -90 -8")
            elif "CSP_LOOPBACK_RETURN" in line:
                server_commands(server, "execute in minecraft:the_nether run tp @a 4.5 49 4.5 -90 0")
            elif "CSP_LOOPBACK_RECONNECT_READY" in line:
                server_commands(server, "execute in minecraft:overworld run tp @a 1 80 -3.5 0 -9")
            elif "CSP_LOOPBACK_OTHER_READY" in line and other is not None:
                prepare(other)
            elif "CSP_LOOPBACK_PASS" in line:
                passed = True
        raise RuntimeError(f"Loopback game test timed out; see {log}")
    finally:
        if client is not None and client.poll() is None:
            client.terminate()
            try:
                client.wait(timeout=10)
            except subprocess.TimeoutExpired:
                client.kill()
        for proc in (server, other):
            if proc is not None and proc.poll() is None:
                try:
                    server_commands(proc, "stop")
                    proc.wait(timeout=15)
                except (BrokenPipeError, subprocess.TimeoutExpired):
                    proc.kill()


if __name__ == "__main__":
    main()
