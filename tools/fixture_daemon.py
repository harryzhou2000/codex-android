"""Private disposable Codex home and a local deterministic model for write tests."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import subprocess
import threading
import time
import uuid


class Model(BaseHTTPRequestHandler):
    def handle(self):
        try:
            super().handle()
        except ConnectionError:
            # Steering can cancel a response that was still streaming.
            pass

    def log_message(self, *_):
        pass

    def do_GET(self):
        self.send_error(404)

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        if not self.path.endswith("/responses"):
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

        def event(name, **data):
            msg = json.dumps({"type": name, **data})
            self.wfile.write(f"event: {name}\ndata: {msg}\n\n".encode())
            self.wfile.flush()

        response_id = "resp_" + uuid.uuid4().hex
        item = dict(id="msg_" + uuid.uuid4().hex, type="message", role="assistant", content=[])
        event("response.created", response={"id": response_id})
        if (b"QuestionFixture" in body or b"ApprovalFixture" in body) and b"function_call_output" not in body:
            if b"QuestionFixture" in body:
                tool = "request_user_input"
                args = dict(questions=[dict(id="build", header="Build", question="Which build should I use?",
                    options=[dict(label="Debug", description="For testing"),
                             dict(label="Preview", description="For distribution")])])
            else:
                tool = "exec_command"
                args = dict(cmd="echo Fixture", sandbox_permissions="require_escalated",
                            justification="Run the fixture command?")
            call = dict(id="fc_" + uuid.uuid4().hex, type="function_call", name=tool,
                        arguments=json.dumps(args), call_id="call_" + uuid.uuid4().hex)
            event("response.output_item.added", item={**call, "arguments": ""}, output_index=0)
            event("response.output_item.done", item=call, output_index=0)
            event("response.completed", response={"id": response_id, "status": "completed", "output": [call]})
            return
        event("response.output_item.added", item=item, output_index=0)
        time.sleep(2)
        text = "Fixture **reply**"
        base = self.server.home.as_posix().replace(" ", "%20")
        if b"QueueFromPhone" in body:
            text = f"Follow-up received\n\n![Video test]({base}/video.mp4)"
        elif b"ExternalOwner" in body:
            outside = self.server.home.parent.as_posix().replace(" ", "%20") + "/files"
            text = (f"[Cold report]({base}/project-marker.md)\n\n"
                    f"[Other report]({outside}/other.md)\n\n"
                    f"![Cold photo]({base}/photo.png) ![Second photo]({base}/second.png)\n\n"
                    f"![Cold audio]({base}/{self.server.home.parent.name}.wav)")
        event("response.output_text.delta", delta=text, item_id=item["id"], output_index=0, content_index=0)
        item["content"].append(dict(type="output_text", text=text))
        event("response.output_item.done", item=item, output_index=0)
        event("response.completed", response={"id": response_id, "status": "completed", "output": [item],
              "usage": {"input_tokens": 20, "output_tokens": 10, "total_tokens": 30}})


@contextmanager
def disposable(executable, root):
    home = Path(root).resolve() / "isolated"
    home.mkdir()
    sock = home / "private" / "s"
    if len(str(sock).encode()) > 100:
        raise RuntimeError("Fixture socket path exceeds platform limit")
    with ThreadingHTTPServer(("127.0.0.1", 0), Model) as http:
        http.home = home
        thread = threading.Thread(target=http.serve_forever, daemon=True)
        thread.start()
        (home / "config.toml").write_text(f"""
model = "gpt-5.5"
model_provider = "fixture"
sandbox_mode = "read-only"
approval_policy = "never"
[features]
goals = true
plugins = false
[model_providers.fixture]
name = "Fixture"
base_url = "http://127.0.0.1:{http.server_port}/v1"
wire_api = "responses"
requires_openai_auth = false
supports_websockets = false
""", encoding="utf-8")
        env = {k: v for k, v in os.environ.items()
               if not k.upper().startswith(("CODEX_", "OPENAI_")) and not k.upper().endswith("_PROXY")}
        env["CODEX_HOME"] = str(home)
        env["GIT_ALLOW_PROTOCOL"] = "file"
        with subprocess.Popen([executable, "app-server", "--listen", f"unix://{sock}"],
                              env=env, cwd=home, stdin=subprocess.DEVNULL,
                              stdout=subprocess.DEVNULL, stderr=None if os.getenv("SSH_TEST_DEBUG") else subprocess.DEVNULL) as child:
            try:
                if os.name == "nt":
                    time.sleep(2)
                else:
                    for _ in range(100):
                        if sock.exists() or child.poll() is not None:
                            break
                        time.sleep(0.1)
                if child.poll() is not None:
                    raise RuntimeError("Fixture daemon failed to start")
                yield ["--sock", str(sock)]
            finally:
                child.terminate()
                child.wait(timeout=10)
                http.shutdown()
                time.sleep(0.5)


@contextmanager
def external_writer(executable, home):
    """Keep a separate stdio server attached to a thread in the fixture home."""
    env = {k: v for k, v in os.environ.items()
           if not k.upper().startswith(("CODEX_", "OPENAI_")) and not k.upper().endswith("_PROXY")}
    env.update(CODEX_HOME=str(home), GIT_ALLOW_PROTOCOL="file")
    with subprocess.Popen([executable, "app-server", "--stdio"], cwd=home, env=env,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                          text=True, encoding="utf-8") as owner:
        def send(**msg):
            owner.stdin.write(json.dumps(msg) + "\n")
            owner.stdin.flush()

        def receive(match):
            for line in owner.stdout:
                msg = json.loads(line)
                if match(msg):
                    if "error" in msg:
                        raise RuntimeError(msg["error"])
                    return msg
            raise RuntimeError("External writer closed")

        def rpc(method, **params):
            key = uuid.uuid4().hex
            send(id=key, method=method, params=params)
            return receive(lambda m: m.get("id") == key)["result"]

        timer = threading.Timer(30, owner.terminate)
        timer.start()
        try:
            info = rpc("initialize", clientInfo=dict(name="fixture_owner", version="1"),
                       capabilities=dict(experimentalApi=True))
            assert Path(info["codexHome"]).resolve() == home.resolve()
            send(method="initialized")
            created = rpc("thread/start", cwd=str(home))
            assert created["modelProvider"] == "fixture"
            thread = created["thread"]["id"]
            png = ("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk"
                   "+A8AAQUBAScY42YAAAAASUVORK5CYII=")
            import base64
            for name in ("photo.png", "second.png"):
                (home / name).write_bytes(base64.b64decode(png))
            rpc("turn/start", threadId=thread, input=[dict(type="text", text="ExternalOwner"),
                dict(type="image", url="data:image/png;base64," + png)])
            receive(lambda m: m.get("method") == "turn/completed")
            rpc("thread/name/set", threadId=thread, name="Owned fixture")
            timer.cancel()
            yield
        finally:
            timer.cancel()
            owner.terminate()
            owner.wait(timeout=10)


if __name__ == "__main__":
    import sys
    import tempfile

    binary = str(Path(sys.argv[1]).resolve(strict=True))
    with tempfile.TemporaryDirectory() as runtime, disposable(binary, runtime) as options:
        subprocess.run([binary, "app-server", "proxy", *options], check=True)
