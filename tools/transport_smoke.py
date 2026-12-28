"""Verify Android SSH against a disposable, loopback-only endpoint with a real Codex proxy."""
import argparse
from contextlib import nullcontext
import logging
import asyncio
import os
from pathlib import Path
import subprocess
import tempfile
import time
import re
import xml.etree.ElementTree as ET

import asyncssh
from fixture_daemon import disposable

parser = argparse.ArgumentParser()
parser.add_argument("--serial", required=True)
parser.add_argument("--codex", required=True, help="Absolute path of the native Codex executable")
parser.add_argument("--sandbox", action="store_true", help="Use an isolated app server and run write tests")
parser.add_argument("--preview", action="store_true", help="Exercise the minified APK in the disposable Windows sandbox")
parser.add_argument("--wsl", action="store_true", help="Run the isolated daemon in Ubuntu WSL with a Linux --codex binary")
args = parser.parse_args()
if os.getenv("SSH_TEST_DEBUG"):
    logging.basicConfig(level=logging.DEBUG)
assert args.serial.startswith("emulator-")
app = "io.github.harryzhou2000.codex"


def adb(*cmd):
    return subprocess.check_output(["adb", "-s", args.serial, *cmd], encoding="utf-8", timeout=120)


def test(method, **kwargs):
    opts = [v for k, item in kwargs.items() for v in ["-e", k, str(item)]]
    out = adb("shell", "am", "instrument", "-w", *opts, "-e", "class",
              f"{app}.TransportTest#{method}", f"{app}.test/androidx.test.runner.AndroidJUnitRunner")
    print(out, flush=True)
    if "OK (1 test)" not in out:
        raise RuntimeError(method)


def preview(tunnel, pin):
    """Run only on a disposable emulator with matching debug and preview signing keys."""
    def find(label, click=False):
        for _ in range(5):
            tree = adb("exec-out", "uiautomator", "dump", "/dev/tty")
            if "<hierarchy" in tree:
                for node in ET.fromstring(tree[:tree.index("</hierarchy>") + 12]).iter("node"):
                    if (node.get("text") == label or node.get("content-desc") == label or
                            label == "editor" and node.get("class") == "android.widget.EditText"):
                        if click:
                            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
                        print("Verified", label, flush=True)
                        return
            time.sleep(0.5)
        raise AssertionError(label)

    params = dict(sshPort=tunnel, pin=pin, preview=1)
    apk = Path("app/build/outputs/apk")
    test("previewHost", **params)
    try:
        if not os.getenv("SSH_TEST_DEBUG_APK"):
            adb("install", "-r", str(apk / "preview/app-preview.apk"))
        adb("shell", "am", "start", "-W", "-n", f"{app}/.MainActivity")
        find("Connect", True)
        find("Host options", True)
        find("Remote Codex account")
        find("No account reported")
        find("Close", True)
        find("+  New", True)
        find("Start session", True)
        find("editor", True)
        adb("shell", "input", "text", "Hello")
        find("Send message", True)
        find("Fixture reply")
    finally:
        adb("shell", "am", "force-stop", app)
        adb("install", "-r", str(apk / "debug/app-debug.apk"))
        test("previewHost", remove=1, **params)


async def proxy(process, options):
    if process.command != "codex app-server proxy":
        process.exit(1)
        return
    if args.wsl:
        cmd = ["wsl.exe", "-d", "ubuntu", "--exec", "python3", "-B", "tools/fixture_daemon.py", args.codex]
    else:
        cmd = [args.codex, "app-server", "proxy", *options]
    child = await asyncio.create_subprocess_exec(*cmd,
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.DEVNULL)

    async def pump(source, dest):
        while data := await source.read(65536):
            dest.write(data)
            await dest.drain()

    tasks = [asyncio.create_task(pump(process.stdin, child.stdin)),
             asyncio.create_task(pump(child.stdout, process.stdout))]
    try:
        await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
    finally:
        for task in tasks:
            task.cancel()
        child.stdin.close()
        if child.returncode is None:
            try:
                await asyncio.wait_for(child.wait(), timeout=5)
            except asyncio.TimeoutError:
                child.terminate()
        await child.wait()
        process.exit(0)


async def main():
    if args.preview and (not args.sandbox or args.wsl):
        raise ValueError("--preview requires --sandbox and a disposable local emulator")
    test("provision", smoke=1)
    public = asyncssh.import_public_key(adb("shell", "run-as", app, "cat", "files/smoke.pub").strip())
    server = asyncssh.generate_private_key("ecdsa-sha2-nistp256")

    async def echo(reader, writer):
        writer.write(await reader.read(1))
        await writer.drain()
        writer.close()

    async with await asyncio.start_server(echo, "127.0.0.1", 0) as listener:
        port = listener.sockets[0].getsockname()[1]

        class Server(asyncssh.SSHServer):
            def public_key_auth_supported(self):
                return True

            def validate_public_key(self, username, key):
                return username == "test" and key == public

            def connection_requested(self, dest_host, dest_port, *_):
                return dest_host == "127.0.0.1" and dest_port == port

        tools = Path(__file__).resolve().parents[1] / ".toolchain"
        with tempfile.TemporaryDirectory(dir=tools) as root, (
            disposable(args.codex, root) if args.sandbox and not args.wsl else nullcontext([])
        ) as options:
            os.mkdir(os.path.join(root, "files"))
            async with await asyncssh.create_server(Server, "127.0.0.1", 0,
                    server_host_keys=[server], encoding=None, process_factory=lambda p: proxy(p, options),
                    sftp_factory=lambda c: asyncssh.SFTPServer(c, chroot=root)) as ssh:
                tunnel = adb("reverse", "tcp:0", f"tcp:{ssh.get_port()}").strip()
                try:
                    if args.preview:
                        await asyncio.to_thread(preview, tunnel, server.get_fingerprint())
                        return
                    await asyncio.to_thread(test, "exercise", sshPort=tunnel, echoPort=port,
                                            pin=server.get_fingerprint(), sandbox=int(bool(options) or args.wsl))
                    if args.wsl:
                        await asyncio.sleep(2)
                finally:
                    adb("reverse", "--remove", f"tcp:{tunnel}")


asyncio.run(main())
