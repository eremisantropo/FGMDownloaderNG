"""Owned loopback media, synthetic HttpOnly session only. Never log cookie values."""
from base64 import b64decode
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse
from http.cookies import SimpleCookie

asset = Path("app/src/androidTest/assets/xhls")
mp4 = b"".join(b64decode((asset / (name + ".b64")).read_bytes())
               for name in ("init.mp4", "index0.m4s", "index1.m4s"))
events = []

class TestSite(BaseHTTPRequestHandler):
    def put(self, code, body, kind="text/html; charset=utf-8", headers=None):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for key, value in (headers or {}).items():
            self.send_header(key, value)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/events":
            self.put(200, ("\n".join(events) + "\n").encode(), "text/plain")
            return
        cookie = SimpleCookie(self.headers.get("Cookie", ""))
        marker = cookie.get("fgm_fixture")
        signed_in = marker is not None and marker.value == "android-test-only"
        if path == "/signin":
            events.append("signin")
            self.put(200, b'<html lang="en"><title>Fixture login</title>Signed in.<img src="/ready" width="1" height="1"></html>', headers={
                "Set-Cookie": "fgm_fixture=android-test-only; Max-Age=86400; Path=/; HttpOnly; SameSite=Lax"})
            return
        if path in ("/account", "/download", "/ready", "/inline", "/inline.mp4", "/inline-decoded"):
            events.append(path[1:] + (" signed" if signed_in else " denied"))
            if not signed_in:
                self.put(401, b"Login required")
            elif path == "/ready":
                self.put(200, b"", "image/gif")
            elif path == "/inline.mp4":
                self.put(200, mp4, "video/mp4")
            elif path == "/inline-decoded":
                self.put(200, b"", "text/plain")
            elif path == "/inline":
                self.put(200, b"""<!doctype html><meta name="viewport" content="width=device-width">
<title>Owned inline fixture</title><video id="v" muted playsinline controls></video>
<script>
(async () => {
    const response = await fetch('/inline.mp4', {credentials:'same-origin', redirect:'error'});
    if (response.status !== 200 || response.headers.get('Content-Type') !== 'video/mp4') return;
    const blob = await response.blob();
    const url = URL.createObjectURL(blob);
    const video = document.getElementById('v');
    video.addEventListener('loadeddata', async () => {
        await fetch('/inline-decoded', {credentials:'same-origin'});
        const a = document.createElement('a');
        a.href = url;
        a.download = 'owned-inline.mp4';
        document.body.append(a);
        a.click();
    }, {once:true});
    video.src = url;
    video.load();
})().catch(() => {});
</script>""")
            elif path == "/account":
                self.put(200, b"""<html><title>Fixture account</title><meta name="viewport" content="width=device-width, initial-scale=1">
<style>body{display:grid;place-items:center;min-height:100vh;margin:0}a{font:28px sans-serif;padding:26px}</style>
<a href="/download">Permitted download</a></html>""")
            else:
                self.put(200, mp4, "application/octet-stream", {"Content-Disposition": "attachment; filename=fixture.mp4"})
            return
        self.put(404, b"Not found")

    def log_message(self, fmt, *args):
        pass

ThreadingHTTPServer(("127.0.0.1", 8765), TestSite).serve_forever()
