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
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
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
        event("response.output_item.added", item=item, output_index=0)
        time.sleep(2)
        text = "Fixture **reply**"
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
        thread = threading.Thread(target=http.serve_forever, daemon=True)
        thread.start()
        (home / "config.toml").write_text(f"""
model = "gpt-5.4"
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


if __name__ == "__main__":
    import sys
    import tempfile

    binary = str(Path(sys.argv[1]).resolve(strict=True))
    with tempfile.TemporaryDirectory() as runtime, disposable(binary, runtime) as options:
        subprocess.run([binary, "app-server", "proxy", *options], check=True)
