"""Verify Android SSH against a disposable, loopback-only endpoint with a real Codex proxy."""
import argparse
import base64
import hashlib
import json
import shutil
from contextlib import nullcontext
import logging
import asyncio
import os
from pathlib import Path
import subprocess
import tempfile
import time
import wave
import struct
import zlib
import re
import xml.etree.ElementTree as ET

import asyncssh
from fixture_daemon import disposable, external_writer

parser = argparse.ArgumentParser()
parser.add_argument("--serial", required=True)
parser.add_argument("--codex", required=True, help="Absolute path of the native Codex executable")
parser.add_argument("--sandbox", action="store_true", help="Use an isolated app server and run write tests")
parser.add_argument("--media", action="store_true", help="Send selected emulator fixtures in the Windows sandbox")
parser.add_argument("--reports", action="store_true", help="Check a linked HTML and Markdown tree over SFTP")
parser.add_argument("--local-page", type=int, help="Also GET this test HTTP port on host loopback via SSH")
parser.add_argument("--preview", action="store_true", help="Exercise the minified APK in the disposable Windows sandbox")
parser.add_argument("--wsl", action="store_true", help="Run the isolated daemon in Ubuntu WSL with a Linux --codex binary")
parser.add_argument("--missing-path", action="store_true", help="Simulate noninteractive SSH without ~/.local/bin in PATH")
parser.add_argument("--steer-cli", type=Path, help="Test an installed codex-steer against a disposable hook inbox")
args = parser.parse_args()
if os.getenv("SSH_TEST_DEBUG"):
    logging.basicConfig(level=logging.DEBUG)
assert args.serial.startswith("emulator-")
app = "io.github.harryzhou2000.codex"


def adb(*cmd, timeout=120):
    return subprocess.check_output(["adb", "-s", args.serial, *cmd], encoding="utf-8", timeout=timeout)


def test(method, **kwargs):
    opts = [v for k, item in kwargs.items() for v in ["-e", k, str(item)]]
    out = adb("shell", "am", "instrument", "-w", *opts, "-e", "class",
              f"{app}.TransportTest#{method}", f"{app}.test/androidx.test.runner.AndroidJUnitRunner",
              timeout=360 if args.media or args.reports else 180)
    print(out, flush=True)
    if "OK (1 test)" not in out:
        raise RuntimeError(method)


def reports(root):
    for folder in ("html/css/theme", "docs", "static"):
        (root / folder).mkdir(parents=True)
    (root / "html/index.html").write_text(
        '<link rel="stylesheet" href="css/main.css"><a href="../docs/intro.md">Chapter</a>')
    (root / "html/css/main.css").write_text('@import "theme/colors.css";')
    (root / "html/css/theme/colors.css").write_text(
        '@import "../main.css";body{background:url("../../../static/blue%20%231.svg") no-repeat right top}')
    (root / "static/blue #1.svg").write_text(
        '<svg xmlns="http://www.w3.org/2000/svg" width="8" height="8"><rect width="8" height="8" fill="blue"/></svg>')
    (root / "docs/intro.md").write_text(
        '![Sample](../static/blue%20%231.svg)\n\n[Next](../html/notes.html)\n\n[Back](../html/index.html)')
    pdf_link = '<p><embed src="../survey.pdf"></p>' if args.preview else ''
    (root / "html/notes.html").write_text('<a href="../docs/data.txt">Open text</a>' + pdf_link)
    (root / "docs/data.txt").write_text("Nested report attachment")


def gallery(root):
    """A linked report larger than 24 MiB with repeated and cross-directory images."""
    site = root / "reports" / "site"
    frames = root / "frames"
    site.mkdir(parents=True)
    frames.mkdir()

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    header = chunk(b"IHDR", struct.pack(">IIBBBBB", 320, 320, 8, 2, 0, 0, 0))
    for i in range(91):
        pixels = (b"\x00" + bytes([i, 100, 150]) * 320) * 320
        png = b"\x89PNG\r\n\x1a\n" + header + chunk(b"IDAT", zlib.compress(pixels, 0)) + chunk(b"IEND", b"")
        (frames / f"{i}.png").write_bytes(png)
    (root.parent / "outside.png").write_bytes(png)
    (site / "index.html").write_text("".join(
        f'<a href="../../frames/{i % 91}.png"><img src="../../frames/{i % 91}.png"></a>' for i in range(98)))


def preview(tunnel, pin, clip):
    """Run only on a disposable emulator with matching debug and preview signing keys."""
    def find(label, click=False, tries=5, last=False):
        for _ in range(tries):
            tree = adb("exec-out", "uiautomator", "dump", "/dev/tty")
            if "<hierarchy" in tree:
                nodes = list(ET.fromstring(tree[:tree.index("</hierarchy>") + 12]).iter("node"))
                if last:
                    nodes.sort(key=lambda n: int(re.findall(r"\d+", n.get("bounds"))[1]), reverse=True)
                for node in nodes:
                    if (node.get("text") == label or node.get("content-desc") == label or
                            label == "reply timestamp" and node.get("content-desc", "").startswith(
                                ("Message time ", "Turn started around ")) or
                            label == "Save" and node.get("text", "").lower() == "save" or
                            label == "editor" and node.get("class") == "android.widget.EditText"):
                        if click:
                            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
                        print("Verified", label, flush=True)
                        return
            time.sleep(0.5)
        raise AssertionError((label, re.findall(r'text="([^"]+)"', tree)[:35]))

    params = dict(sshPort=tunnel, pin=pin, preview=1)
    apk = Path("app/build/outputs/apk")
    test("previewHost", **params)
    try:
        if not os.getenv("SSH_TEST_DEBUG_APK"):
            adb("install", "-r", str(apk / "preview/app-preview.apk"))
        adb("shell", "am", "start", "-W", "-n", f"{app}/.MainActivity")
        find("Test computer")
        find("Owned fixture")
        if os.name == "nt":
            find("More options", True)
            find("Files", True)
            find("Locations")
            find("Drive Z", True)
            find("Sort files", True)
            find("Largest first", True)
            find("Sort files", True)
            find("Name · A to Z", True)
            find("files", True)
            find("other.md")
            if args.reports:
                find("survey.pdf", True)
                find("PDF page 1")
                find("Next", True)
                find("PDF page 2")
                find("Close viewer", True)
                find("bad.pdf", True)
                find("Can’t preview this PDF. Download it to open in another app.")
                find("Download")
                find("Close viewer", True)
                find("html", True)
                find("index.html", True)
                find("Chapter", True)
                find("intro.md")
                find("Sample", True)
                find("blue #1.svg")
                find("Close viewer", True)
                find("intro.md")
                find("Next", True)
                find("notes.html")
                find("Open survey.pdf", True)
                find("PDF page 1")
                find("Close viewer", True)
                find("notes.html")
                find("Open text", True)
                find("Nested report attachment")
                find("Close viewer", True)
                find("notes.html")
                find("Close viewer", True)
                find("intro.md")
                find("Back", True)
                find("index.html")
                find("Close viewer", True)
                find("Exit files", True)
                return
            find("Parent folder", True)
            find("files")
            find("Back", True)
            find("Locations")
            find("Exit files", True)
        find("More options", True)
        find("Add remote")
        find("Options", True)
        find("Remote Codex account")
        find("No account reported")
        find("4 GiB")
        find("Close options", True)
        find("Owned fixture", True)
        find("Embedded image")
        find("Cold photo")
        find("Second photo")
        find("Cold report", True)
        find("Source")
        find("Copy link")
        find("Close viewer", True)
        find("Other report", True)
        # Standard locations include the whole drive, even outside the project.
        find("Source")
        find("Close viewer", True)
        adb("shell", "am", "force-stop", app)
        adb("shell", "am", "start", "-W", "-n", f"{app}/.MainActivity")
        find("Owned fixture", True)
        find("Other report", True)
        find("Reload file", True)
        find("Source")
        find("Close viewer", True)
        find("Play audio", True)
        find("Download file")
        find("Expand file", True, last=True)
        find(clip.name)
        find("Copy link")
        find("Download", True)
        find("Save", True)
        find("Close viewer", True)
        saved = f"/sdcard/Download/{clip.name}"
        digest = hashlib.sha256(clip.read_bytes()).hexdigest()
        assert adb("shell", "sha256sum", saved).split()[0] == digest
        print("Verified downloaded audio digest", flush=True)
        adb("shell", "rm", saved)
        find("Join", True)
        find("Join session", True)
        find("OK", True)
        find("Retry join")
        if args.steer_cli:
            find("editor", True)
            adb("shell", "input", "text", "SteerFromPhone")
            find("Choose how to send", True)
            find("Steer without joining", True)
            find("Delivered through the remote hook")
            find("Retry join")
            find("Dismiss steering receipt", True)
        find("editor", True)
        adb("shell", "input", "text", "QueueFromPhone")
        find("Queue", True)
        # The echoed video is produced only for the queued message. On small
        # displays the keyboard can obscure the preceding text line.
        find("Video test", tries=10)
        find("Video thumbnail")
        find("Play video", True)
        find("Pause video")
        find("Retry join")
        find("Back", True)
        find("New session", True)
        find("Start session", True)
        find("editor", True)
        adb("shell", "input", "text", "Hello")
        find("Send message", True)
        find("Fixture reply")
        find("reply timestamp")
        find("Thread menu", True)
        find("Files", True)
        find("editor", True)
        adb("shell", "input", "text", "project-marker")
        find("project-marker.md")
        find("Exit files", True)
        find("Fixture reply")
    finally:
        adb("shell", "am", "force-stop", app)
        adb("install", "-r", str(apk / "debug/app-debug.apk"))
        test("previewHost", remove=1, **params)


class SteeringFixture:
    """Simulate a reviewed installation. Only fixed argv run in the disposable inbox."""

    def __init__(self, root):
        self.home = Path(root).resolve() / "isolated"
        self.probes = self.sends = 0
        self.thread = None

    async def handle(self, process):
        command = process.command or ""
        if command.startswith("powershell.exe -NoLogo -NoProfile -NonInteractive -EncodedCommand "):
            command = base64.b64decode(command.split()[-1], validate=True).decode("utf-16le")
            assert "bin\\codex-steer.exe" in command
        elif not command.startswith("sh -c ") or "/bin/codex-steer" not in command:
            process.exit(1)
            return
        if not args.steer_cli:
            process.exit(127)
            return
        assert not process.get_terminal_type() and "--urgent" not in command and "--message" not in command
        body = await asyncio.wait_for(process.stdin.read(), timeout=5)
        if "doctor --json" in command:
            assert body == b""
            self.probes += 1
            events = ("SessionStart", "UserPromptSubmit", "PreToolUse", "PostToolUse", "Stop")
            hooks = {name: dict(config="configured", enabled=True, trust="trusted") for name in events}
            reply = dict(home=str(self.home), ready=True, ok=True, hooks=hooks, version="0.2.0")
        else:
            match = re.search(r"send --session ([0-9a-f-]{36}) --stdin --json --timeout 60\b", command)
            assert match and self.probes >= self.sends + 2 and self.sends < (1 if args.preview else 2)
            if self.thread is None:
                self.thread = match[1]
            assert self.thread == match[1]
            self.sends += 1
            expected = "SteerFromPhone" if args.preview else "  Line one & \"test\"\nNext · 你好 🎧\r\n"
            if self.sends == 2:
                expected = "WakeFromPhone"
            assert body == expected.encode() and expected.split()[0] not in command
            reply = await asyncio.to_thread(self.deliver, match[1], body)
        process.stdout.write(json.dumps(reply).encode() + b"\n")
        process.exit(0)

    def deliver(self, thread, body):
        env = {k: v for k, v in os.environ.items() if not k.upper().startswith(("CODEX_", "OPENAI_"))}
        env.update(CODEX_HOME=str(self.home), CODEX_STEER_DIR=str(self.home / "inbox"))

        def cli(*argv, data=b""):
            result = subprocess.run([args.steer_cli, *argv], cwd=self.home, env=env, input=data,
                                    capture_output=True, timeout=8, check=True)
            return json.loads(result.stdout)

        def hook(event):
            payload = dict(session_id=thread, turn_id="fixture-turn", hook_event_name=event)
            return cli("hook", data=json.dumps(payload).encode())

        if body == b"WakeFromPhone":
            hook("Stop")
            # The second user action tests an idle wake on the private fixture socket only.
            return cli("send", "--session", thread, "--stdin", "--json", "--timeout", "6",
                       "--codex-bin", str(Path(args.codex).resolve(strict=True)),
                       "--remote", f"unix://{self.home / 'private' / 's'}", data=body)

        hook("UserPromptSubmit")
        # An unintended fallback must never be able to launch a real queue.
        with subprocess.Popen([args.steer_cli, "send", "--session", thread, "--stdin", "--json",
                               "--timeout", "8", "--codex-bin", str(self.home / "no-queue")],
                              cwd=self.home, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE) as sender:
            sender.stdin.write(body)
            sender.stdin.close()
            while not cli("pending", "--json")["messages"]:
                assert sender.poll() is None, "No hook inbox entry"
                time.sleep(0.05)
            result = hook("PostToolUse")
            assert result["hookSpecificOutput"]["additionalContext"].endswith(body.decode())
            assert sender.wait(timeout=10) == 0
            return json.loads(sender.stdout.read())


async def proxy(process, options, steering):
    if args.missing_path and process.command == "codex app-server proxy":
        process.stderr.write(b"zsh:1: command not found: codex\n")
        process.exit(127)
        return
    launcher = "~/.local/bin/codex" if args.missing_path else "codex"
    if process.command != launcher + " app-server proxy":
        await steering.handle(process)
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
    if args.steer_cli:
        if not args.sandbox or args.wsl:
            raise ValueError("--steer-cli requires a native --sandbox")
        args.steer_cli = args.steer_cli.resolve(strict=True)
    if args.media and (not args.sandbox or args.wsl or args.preview or os.name != "nt"):
        raise ValueError("--media requires a Windows sandbox")
    if args.local_page and (not args.media or not 1 <= args.local_page <= 65535):
        raise ValueError("--local-page requires --media and a valid port")
    if args.preview and (not args.sandbox or args.wsl):
        raise ValueError("--preview requires --sandbox and a disposable local emulator")
    if args.reports and (args.steer_cli or args.media or (args.preview and os.name != "nt")):
        raise ValueError("Use --reports alone or with a Windows --preview sandbox")
    test("provision", smoke=1, pdf=int(args.reports and args.preview))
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
                return dest_host == "127.0.0.1" and dest_port in (port, args.local_page)

        tools = Path(__file__).resolve().parents[1] / ".toolchain"
        # Exercise POSIX ownership and modes on a native temporary filesystem.
        posix = os.name == "posix" and args.sandbox and not args.wsl
        with tempfile.TemporaryDirectory(dir=None if posix else tools) as root, (
            disposable(args.codex, root) if args.sandbox and not args.wsl else nullcontext([])
        ) as options:
            os.mkdir(os.path.join(root, "files"))
            # Native localImage paths must match the SFTP paths within the disposable chroot.
            prefix = b""
            if args.media or args.preview or posix or (args.reports and not args.wsl):
                prefix = ("/" + Path(root).resolve().as_posix().lstrip("/")).encode()

            class Files(asyncssh.SFTPServer):
                async def scandir(self, path):
                    if args.preview and os.name == "nt" and path == b"/":
                        # Model OpenSSH's synthetic Windows drive listing. Both
                        # aliases lead only to the disposable SFTP chroot.
                        for drive in (prefix[1:3], b"Z:"):
                            yield asyncssh.SFTPName(drive, attrs=asyncssh.SFTPAttrs(permissions=0o40700))
                        return
                    async for entry in super().scandir(path):
                        yield entry

                def map_path(self, path):
                    if prefix and (path == prefix or path.startswith(prefix + b"/")):
                        path = path[len(prefix):] or b"/"
                    elif args.preview and os.name == "nt" and path[:3] in (prefix[:3], b"/Z:"):
                        path = path[3:] or b"/"
                    return super().map_path(path)

                def reverse_map_path(self, path):
                    return prefix + super().reverse_map_path(path)

            steering = SteeringFixture(root)
            async with await asyncssh.create_server(Server, "127.0.0.1", 0,
                    server_host_keys=[server], encoding=None, process_factory=lambda p: proxy(p, options, steering),
                    sftp_factory=lambda c: Files(c, chroot=root)) as ssh:
                tunnel = adb("reverse", "tcp:0", f"tcp:{ssh.get_port()}").strip()
                try:
                    if args.preview:
                        if args.reports:
                            files = Path(root) / "files"
                            reports(files)
                            pdf = subprocess.check_output(["adb", "-s", args.serial, "exec-out",
                                                           "run-as", app, "cat", "files/smoke.pdf"], timeout=60)
                            assert pdf.startswith(b"%PDF-")
                            (files / "survey.pdf").write_bytes(pdf)
                            (files / "bad.pdf").write_bytes(b"%PDF-1.7\x00broken")
                        (Path(root) / "isolated" / "project-marker.md").write_text("# Project files")
                        home = Path(root) / "isolated"
                        (home.parent / "files" / "other.md").write_text("# Other folder")
                        shutil.copyfile(tools / "video.mp4", home / "video.mp4")
                        clip = home / (home.parent.name + ".wav")
                        with wave.open(str(clip), "wb") as audio:
                            audio.setparams((1, 2, 16000, 0, "NONE", ""))
                            audio.writeframes(bytes(32000))
                        with external_writer(os.getenv("CODEX_TEST_OWNER", args.codex), home):
                            await asyncio.to_thread(preview, tunnel, server.get_fingerprint(), clip)
                        if args.steer_cli:
                            assert steering.sends == 1
                        return
                    if args.reports:
                        reports(Path(root) / "files")
                        await asyncio.to_thread(test, "linkedReports", sshPort=tunnel, pin=server.get_fingerprint(),
                                                reportRoot=prefix.decode() + "/files")
                        return
                    if args.media:
                        gallery(Path(root) / "files")
                        await asyncio.to_thread(test, "gallery", sshPort=tunnel, pin=server.get_fingerprint(),
                                                galleryRoot=prefix.decode() + "/files")
                    await asyncio.to_thread(test, "exercise", sshPort=tunnel, echoPort=port,
                                            pin=server.get_fingerprint(), sandbox=int(bool(options) or args.wsl),
                                            mediaRoot=prefix.decode() + "/files", pagePort=args.local_page or 0,
                                            autoUpload=int(posix or args.media), media=int(args.media),
                                            steer=int(bool(args.steer_cli)))
                    if args.steer_cli:
                        assert steering.sends == 2
                        print("Verified a UTF-8 hook delivery, a separate idle wake and", steering.probes, "checks", flush=True)
                    if posix:
                        assert (Path(root) / "isolated" / ".android-uploads").stat().st_mode & 0o777 == 0o700
                        print("Verified private upload directory mode 0700", flush=True)
                    if args.wsl:
                        await asyncio.sleep(2)
                finally:
                    adb("reverse", "--remove", f"tcp:{tunnel}")


asyncio.run(main())
