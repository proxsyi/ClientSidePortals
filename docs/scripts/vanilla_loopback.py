#!/usr/bin/env python3
"""Run the optional, loopback-only vanilla server portal fixture."""
import argparse
import hashlib
import json
import os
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


class LoopbackDelay:
    """Bounded, transparent latency injection on the disposable loopback only."""

    def __init__(self, destination_port, delay_ms):
        self.destination_port = destination_port
        self.delay = delay_ms / 1000
        self.stop = threading.Event()
        self.listener = socket.socket()
        self.listener.bind(("127.0.0.1", 0))
        self.listener.listen(1)
        self.listener.settimeout(0.2)
        self.port = self.listener.getsockname()[1]
        self.thread = threading.Thread(target=self._listen, daemon=True)

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *_):
        self.stop.set()
        self.listener.close()
        self.thread.join(timeout=2)

    def _listen(self):
        try:
            while not self.stop.is_set():
                try:
                    accepted, _ = self.listener.accept()
                except TimeoutError:
                    continue
                with accepted, socket.create_connection(("127.0.0.1", self.destination_port), timeout=2) as upstream:
                    self._forward(accepted, upstream)
        except OSError:
            if not self.stop.is_set():
                self.stop.set()

    def _forward(self, client, server):
        local_stop = threading.Event()

        def put_bounded(pending, value):
            while not self.stop.is_set() and not local_stop.is_set():
                try:
                    pending.put(value, timeout=0.2)
                    return
                except queue.Full:
                    continue

        def read(source, pending):
            try:
                while not self.stop.is_set() and not local_stop.is_set():
                    data = source.recv(64 * 1024)
                    put_bounded(pending, (time.monotonic() + self.delay, data))
                    if not data:
                        return
            except OSError:
                local_stop.set()

        def write(target, pending):
            try:
                while not self.stop.is_set() and not local_stop.is_set():
                    try:
                        due, data = pending.get(timeout=0.2)
                    except queue.Empty:
                        continue
                    if self.stop.wait(max(0, due - time.monotonic())):
                        return
                    if not data:
                        target.shutdown(socket.SHUT_WR)
                        return
                    target.sendall(data)
            except OSError:
                local_stop.set()

        workers = []
        for a, b in ((client, server), (server, client)):
            a.settimeout(None)
            # Limit pre-delivery data in each direction to about 2 MiB. Buffers
            # are independent, so TCP segments arrive in order without adding
            # a full extra delay for each chunk already awaiting delivery.
            pending = queue.Queue(maxsize=32)
            for fn, peer in ((read, a), (write, b)):
                worker = threading.Thread(target=fn, args=(peer, pending), daemon=True)
                worker.start()
                workers.append(worker)
        while not self.stop.is_set() and not local_stop.is_set() and any(w.is_alive() for w in workers):
            local_stop.wait(0.05)
        for peer in (client, server):
            try:
                peer.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
        for worker in workers:
            worker.join(timeout=0.5)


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
    parser.add_argument("--offline", action="store_true", help="Use cached Gradle inputs without network downloads.")
    parser.add_argument("--persistent-cache", action="store_true",
                        help="Exercise the shared vanilla-server cache rather than a per-login loopback cache.")
    parser.add_argument("--one-way-delay-ms", type=int, default=0,
                        help="Delay each direction of the loopback TCP fixture (0–500 ms).")
    args = parser.parse_args()
    if not 0 <= args.one_way_delay_ms <= 500:
        parser.error("--one-way-delay-ms must be in 0–500.")
    if not args.server_jar.is_file():
        parser.error("Supply the unmodified 26.3 server JAR.")
    server_jar = args.server_jar.resolve()
    libraries_dir = server_jar.parents[2] / "libraries"
    if not libraries_dir.is_dir():
        parser.error("The 26.3 server JAR must have its sibling libraries/ directory.")
    libraries = sorted(libraries_dir.rglob("*.jar"))
    if not libraries:
        parser.error("The sibling libraries/ directory contains no JARs.")
    server_classpath = os.pathsep.join(str(path) for path in (server_jar, *libraries))
    if not args.eula.is_file() or not any(line.strip() == "eula=true"
                                         for line in args.eula.read_text(encoding="utf-8").splitlines()):
        parser.error("Use a vanilla EULA file that the operator has personally accepted; no acceptance is changed here.")
    test_dir = ROOT / "build"
    test_dir.mkdir(exist_ok=True)
    log = pathlib.Path(tempfile.mkdtemp(prefix="portal-vanilla-", dir=test_dir))
    print(f"Loopback fixture logs: {log}", flush=True)
    shutil.copyfile(args.eula, log / "eula.txt")
    port = choose_port()
    (log / "server.properties").write_text(
        f"server-ip=127.0.0.1\nserver-port={port}\nonline-mode=false\nenable-rcon=false\n"
        "white-list=true\nenforce-whitelist=true\nenforce-secure-profile=false\n"
        'generator-settings={"layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"biome":"minecraft:plains","features":false,"lakes":false}\n'
        f"level-type=minecraft:flat\nlevel-seed={secrets.randbelow(2**62)}\nview-distance=6\nsimulation-distance=5\n",
        encoding="utf-8")
    # Use the synthetic client’s offline UUID rather than resolving the name on a public service.
    digest = hashlib.md5(b"OfflinePlayer:Player0", usedforsecurity=False).digest()
    test_player = {"uuid": str(uuid.UUID(bytes=digest, version=3)), "name": "Player0"}
    (log / "whitelist.json").write_text(json.dumps([test_player]), encoding="utf-8")
    output = queue.Queue()
    server = start([args.java, "-Xmx1G", "-cp", server_classpath, "net.minecraft.server.Main", "--nogui"],
                   log, "server", output, log)
    client = None
    passed = False
    deadline = time.monotonic() + 420
    relay = LoopbackDelay(port, args.one_way_delay_ms) if args.one_way_delay_ms else None
    try:
        if relay is not None:
            relay.__enter__()
            print(f"Loopback only: {args.one_way_delay_ms} ms each direction, no packet rewriting.", flush=True)
        while time.monotonic() < deadline:
            label, line = output.get(timeout=max(0.1, deadline - time.monotonic()))
            if line is None:
                if label == "server":
                    raise RuntimeError(f"Vanilla server exited early; see {log / 'server.log'}")
                if not passed or client.wait(timeout=10):
                    raise RuntimeError(f"Loopback game test failed; see {log / 'client.log'}")
                print("Vanilla loopback fixture passed.", flush=True)
                return
            if label == "server" and "Done (" in line and client is None:
                server_commands(server, "execute in minecraft:overworld run forceload add -16 -16 15 15",
                                "execute in minecraft:the_nether run forceload add 0 0")
                options = [str(ROOT / "gradlew"), "--no-daemon", "--console=plain", "runClientGameTest",
                           f"-PportalVanillaPort={relay.port if relay else port}",
                           f"-PportalClientGameTestRunDir=build/{log.name}/client-game"]
                if args.persistent_cache:
                    options.append("-PportalVanillaPersistentFixture")
                if args.offline:
                    options.insert(1, "--offline")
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
            elif "CSP_LOOPBACK_OVERWORLD_VIEW" in line:
                server_commands(server, "execute in minecraft:overworld run tp @a 1 80 -3.5 0 -9")
            elif "CSP_LOOPBACK_PASS" in line:
                passed = True
        raise RuntimeError(f"Loopback game test timed out; see {log}")
    finally:
        if relay is not None:
            relay.__exit__(None, None, None)
        if client is not None and client.poll() is None:
            client.terminate()
            try:
                client.wait(timeout=10)
            except subprocess.TimeoutExpired:
                client.kill()
        if server.poll() is None:
            server_commands(server, "stop")
            try:
                server.wait(timeout=15)
            except subprocess.TimeoutExpired:
                server.kill()


if __name__ == "__main__":
    main()
