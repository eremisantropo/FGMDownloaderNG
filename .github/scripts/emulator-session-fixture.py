"""Owned loopback media, synthetic HttpOnly session only. Never log cookie values."""
from base64 import b64decode
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse
from http.cookies import SimpleCookie
from threading import Thread

asset = Path("app/src/androidTest/assets/xhls")
parts = {name: b64decode((asset / (name + ".b64")).read_bytes())
         for name in ("init.mp4", "index0.m4s", "index1.m4s")}
mp4 = b"".join(parts.values())
page_origin = "http://127.0.0.1:8765"
playlist = b"""#EXTM3U
#EXT-X-VERSION:7
#EXT-X-TARGETDURATION:1
#EXT-X-PLAYLIST-TYPE:VOD
#EXT-X-MAP:URI="init.mp4"
#EXTINF:1.0,
index0.m4s
#EXTINF:1.0,
index1.m4s
#EXT-X-ENDLIST
"""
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
        if self.server.server_port == 8766:
            # This controlled CDN must never receive the page's synthetic credential.
            if self.headers.get("Cookie") or self.headers.get("Authorization"):
                events.append("cdn credential unexpectedly present")
                self.put(400, b"Unexpected credential")
                return
            if self.headers.get("Origin") != page_origin:
                events.append("cdn invalid origin")
                self.put(403, b"Wrong origin")
                return
            events.append("cdn " + path + " no credentials")
            cors = {"Access-Control-Allow-Origin": page_origin, "Vary": "Origin"}
            if path == "/no-cors.mp4":
                self.put(200, mp4, "video/mp4")
            elif path == "/denied.mp4":
                self.put(403, b"Not authorized", headers=cors)
            elif path == "/permitted.mp4":
                self.put(200, mp4, "video/mp4", cors)
            elif path == "/index.m3u8":
                self.put(200, playlist, "application/vnd.apple.mpegurl", cors)
            elif path[1:] in parts:
                self.put(200, parts[path[1:]], "video/mp4", cors)
            else:
                self.put(404, b"Not found", headers=cors)
            return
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
        if path in ("/account", "/download", "/ready", "/inline", "/inline.mp4", "/inline-decoded", "/cdn", "/cdn-hls", "/cdn-decoded", "/cdn-hls-decoded"):
            events.append(path[1:] + (" signed" if signed_in else " denied"))
            if not signed_in:
                self.put(401, b"Login required")
            elif path == "/ready":
                self.put(200, b"", "image/gif")
            elif path == "/inline.mp4":
                self.put(200, mp4, "video/mp4")
            elif path in ("/inline-decoded", "/cdn-decoded", "/cdn-hls-decoded"):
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
            elif path in ("/cdn", "/cdn-hls"):
                self.put(200, b"""<!doctype html><meta name="viewport" content="width=device-width">
<title>Owned alternate-origin fixture</title><video id="v" muted playsinline controls></video>
<script>
(async () => {
    const cdn = 'http://127.0.0.1:8766';
    const get = path => fetch(cdn + path, {mode:'cors', credentials:'omit', redirect:'error'});
    let blockedByCors = false;
    try { await get('/no-cors.mp4'); } catch (e) { blockedByCors = e instanceof TypeError; }
    if (!blockedByCors || (await get('/denied.mp4')).status !== 403) return;
    async function checked(path, type) {
        const response = await get(path);
        if (response.status !== 200 || response.headers.get('Content-Type') !== type) throw Error();
        return response;
    }
    const isHls = location.pathname === '/cdn-hls';
    let blob;
    if (isHls) {
        const manifest = await (await checked('/index.m3u8', 'application/vnd.apple.mpegurl')).text();
        const lines = manifest.trim().split(String.fromCharCode(10));
        // Fixture only: explicitly recognize this one finite, clear playlist layout.
        if (lines[0] !== '#EXTM3U' || lines.at(-1) !== '#EXT-X-ENDLIST'
            || lines.some(line => line.startsWith('#EXT-X-KEY') || line.startsWith('#EXT-X-SESSION-KEY'))
            || !lines.includes('#EXT-X-MAP:URI="init.mp4"')
            || lines.filter(line => !line.startsWith('#')).join(',') !== 'index0.m4s,index1.m4s') return;
        const buffers = [];
        for (const name of ['init.mp4', 'index0.m4s', 'index1.m4s']) {
            buffers.push(await (await checked('/' + name, 'video/mp4')).arrayBuffer());
        }
        blob = new Blob(buffers, {type:'video/mp4'});
    } else {
        blob = await (await checked('/permitted.mp4', 'video/mp4')).blob();
    }
    const url = URL.createObjectURL(blob);
    const video = document.getElementById('v');
    video.addEventListener('loadeddata', async () => {
        await fetch(location.pathname + '-decoded', {credentials:'same-origin'});
        const a = document.createElement('a');
        a.href = url;
        a.download = 'owned-cdn.mp4';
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

cdn = ThreadingHTTPServer(("127.0.0.1", 8766), TestSite)
Thread(target=cdn.serve_forever, daemon=True).start()
ThreadingHTTPServer(("127.0.0.1", 8765), TestSite).serve_forever()
