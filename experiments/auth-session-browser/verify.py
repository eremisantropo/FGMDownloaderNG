from hashlib import sha256
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
from urllib.request import urlopen
from urllib.error import HTTPError
import subprocess
from playwright.sync_api import sync_playwright

root = Path.cwd()
media = (root / "source.mp4").read_bytes()
profile = root / "clean-profile"
requests = []

class Site(BaseHTTPRequestHandler):
    def reply(self, status, body, kind, headers=()):
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for k, v in headers:
            self.send_header(k, v)
        self.end_headers()
        if body: self.wfile.write(body)

    def do_GET(self):
        verified = self.headers.get("Cookie") == "owned_test=verified"
        requests.append((self.path, verified))
        if self.path == "/test-signin":
            self.reply(200, b"Fixture only", "text/plain", [("Set-Cookie", "owned_test=verified; Max-Age=1800; Path=/; HttpOnly; SameSite=Strict")])
        elif self.path == "/post":
            self.reply(200, b"<video controls src=/watch></video>", "text/html")
        elif self.path == "/watch":
            self.reply(200 if verified else 401, media if verified else b"", "video/mp4")
        elif self.path == "/allowed-save" and verified:
            self.reply(200, media, "video/mp4")
        elif self.path in ("/allowed-save", "/refused-save"):
            self.reply(403 if verified else 401, b"", "text/plain")
        else:
            self.reply(404, b"", "text/plain")

    def log_message(self, *_):
        pass

server = ThreadingHTTPServer(("127.0.0.1", 0), Site)
Thread(target=server.serve_forever, daemon=True).start()
origin = "http://127.0.0.1:" + str(server.server_port)
try:
    with urlopen(origin + "/allowed-save", timeout=5) as res:
        raise AssertionError("Anonymous should never have saved the file")
except HTTPError as e:
    assert e.code == 401
    print("anonymous => 401")

def browser():
    return p.chromium.launch_persistent_context(str(profile), timeout=20000)

fetch = """async ([path, readBody]) => {
  const response = await fetch(path, {credentials: 'same-origin', redirect: 'error', cache: 'no-store'});
  if (!readBody || response.status !== 200 || response.headers.get('Content-Type') !== 'video/mp4') return {status: response.status};
  const data = await response.arrayBuffer();
  if (data.byteLength < 12 || data.byteLength > 4 * 1024 * 1024) throw Error('Fixture size outside limit');
  return {status: response.status, media: Array.from(new Uint8Array(data))};
}"""

with sync_playwright() as p:
    with browser() as ctx:
        assert ctx.pages[0].goto(origin + "/test-signin", timeout=10000).ok
    with browser() as ctx:
        page = ctx.pages[0]
        assert page.goto(origin + "/post", timeout=10000).ok
        assert page.url == origin + "/post"
        assert page.evaluate(fetch, ["/watch", False]) == {"status": 200}
        assert page.evaluate(fetch, ["/refused-save", True]) == {"status": 403}
        result = page.evaluate(fetch, ["/allowed-save", True])
        assert result["status"] == 200 and page.url == origin + "/post"
        (root / "saved.mp4").write_bytes(bytes(result["media"]))

saved = (root / "saved.mp4").read_bytes()
assert saved == media
assert requests.count(("/test-signin", False)) == 1
assert ("/watch", True) in requests and ("/refused-save", True) in requests and ("/allowed-save", True) in requests
frame = subprocess.check_output(["ffmpeg","-v","error","-i","saved.mp4","-frames:v","1","-f","rawvideo","-pix_fmt","rgb24","pipe:1"])
assert len(frame) == 160*90*3
print("browser reopened => same authentication; preview 200; refused-save 403 (no file written); allowed-save 200")
print("saved bytes:", len(saved), "SHA-256:", sha256(saved).hexdigest(), "decodable frame:", len(frame))
server.shutdown()
