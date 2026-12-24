"""Synthetic session isolation, never reads a real account."""
import sys
import http.cookiejar
import urllib.request
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app/src/main/assets"))
import local_auth as m
c = m.scoped_cookie("fixture=abc; Domain=.instagram.com; Path=/; Secure; HttpOnly")
assert c is not None and not c.domain_specified and c.secure
jar = http.cookiejar.CookieJar(m.LocalPolicy())
jar.set_cookie(c)
for url, allowed in [
    ("https://www.instagram.com/reel/demo/", True),
    ("https://instagram.com/", False),
    ("https://sub.www.instagram.com/", False),
    ("https://www.instagram.com:444/", False),
    ("http://www.instagram.com/", False),
    ("https://example.com/", False),
]:
    req = urllib.request.Request(url)
    jar.add_cookie_header(req)
    assert bool(req.get_header("Cookie")) == allowed, url
for malformed in ("fixture=abc; Domain=.example.com; Path=/", "fixture=abc; Partitioned; Secure",
                  "fixture=abc; Max-Age=0", "fixture=abc\nInjected: no"):
    assert m.scoped_cookie(malformed) is None
print("Session isolation checks passed.")

assert m.provider_for("https://x.com/owned/status/123") == ("x.com", "Twitter")
assert m.provider_for("https://www.instagram.com/reel/demo/") == ("www.instagram.com", "Instagram")
for bad in ("https://twitter.com/owned/status/123", "https://x.com.evil.example/owned/status/123",
            "https://x.com/owned/status/123?x=1", "http://x.com/owned/status/123"):
    assert m.provider_for(bad) is None
x_cookie = m.scoped_cookie("fixture=abc; Domain=.x.com; Path=/; Secure; HttpOnly", "x.com")
assert x_cookie and x_cookie.domain == "x.com"
assert m.scoped_cookie("fixture=abc; Domain=.instagram.com; Path=/; Secure", "x.com") is None
assert m.scoped_cookie("fixture=abc; Domain=.twitter.com; Path=/; Secure", "x.com") is None
x_jar = http.cookiejar.CookieJar(m.LocalPolicy("x.com"))
x_jar.set_cookie(x_cookie)
for url, allowed in [("https://x.com/owned/status/123", True), ("https://x.com:443/i/flow/login", True),
                     ("https://api.x.com/", False), ("https://twitter.com/", False),
                     ("https://www.instagram.com/", False), ("https://video.twimg.com/", False),
                     ("http://x.com/", False)]:
    req = urllib.request.Request(url)
    x_jar.add_cookie_header(req)
    assert bool(req.get_header("Cookie")) == allowed, url
print("X and Instagram session isolation verified on synthetic credentials.")

# Regression: TwitterBaseIE reads login/CSRF cookies at the API URL. The old
# page-only policy has no such context. Seed the two URL-specific snapshots
# independently, proving that page-only and API-only cookies never cross.
page_records = [
    "auth_token=synthetic; Domain=.x.com; Path=/; Secure",
    "ct0=synthetic; Domain=.x.com; Path=/; Secure",
    "page_only=fixture; Path=/; Secure",
]
api_records = [
    "auth_token=synthetic; Domain=.x.com; Path=/; Secure",
    "ct0=synthetic; Domain=.x.com; Path=/; Secure",
    "api_only=fixture; Path=/1.1/; Secure",
]
page_cookies = [m.scoped_cookie(row, m.X_HOST) for row in page_records]
api_cookies = [m.scoped_cookie(row, m.X_API_HOST) for row in api_records]
assert all(page_cookies) and all(api_cookies)
assert m.scoped_cookie("auth_token=synthetic; Domain=.instagram.com; Path=/; Secure", m.X_API_HOST) is None
assert m.scoped_cookie("auth_token=synthetic; Domain=.x.com; Secure", m.X_API_HOST) is None
old = http.cookiejar.CookieJar(m.LocalPolicy(m.X_HOST))
for cookie in page_cookies:
    old.set_cookie(cookie)
request = urllib.request.Request(m.X_API_CONTEXT)
old.add_cookie_header(request)
assert not request.get_header("Cookie")
dual = http.cookiejar.CookieJar(m.XSessionPolicy())
for cookie in page_cookies + api_cookies:
    dual.set_cookie(cookie)
for url, expected in [
    ("https://x.com/", {"auth_token", "ct0", "page_only"}),
    (m.X_API_CONTEXT, {"auth_token", "ct0", "api_only"}),
    ("https://api.x.com/elsewhere", {"auth_token", "ct0"}),
    ("https://video.twimg.com/", set()), ("https://www.x.com/", set()),
    ("https://api.x.com.evil.example/", set()), ("http://api.x.com/1.1/", set()),
    ("https://api.x.com:444/1.1/", set()), ("https://www.instagram.com/", set()),
]:
    req = urllib.request.Request(url)
    dual.add_cookie_header(req)
    names = {p.strip().partition("=")[0] for p in (req.get_header("Cookie") or "").split(";") if p.strip()}
    assert names == expected, url
assert m.applicable_x_auth(page_cookies, "https://x.com/") == m.applicable_x_auth(api_cookies, m.X_API_CONTEXT)
assert m.applicable_x_auth(page_cookies, m.X_API_CONTEXT) is None
wrong_path = [m.scoped_cookie(row.replace("Path=/;", "Path=/elsewhere;"), m.X_API_HOST) for row in api_records[:2]]
assert m.applicable_x_auth(wrong_path, m.X_API_CONTEXT) is None
print("X upstream login context regression verified with separately scoped synthetic cookies.")

# The wrapper's process exit code is the entire diagnostic contract.
# Use synthetic errors and a fake engine; never contact a platform or read real sessions.
import json
import subprocess
import tempfile
from textwrap import dedent
from urllib.error import HTTPError

class WrapperError(Exception):
    pass

for msg, expected in [
    ("Requested format is not available", m.Outcome.NO_DIRECT_MP4),
    ("This video is DRM protected", m.Outcome.PROTECTED_MEDIA),
    ("Login required", m.Outcome.ACCESS_REQUIRED),
    ("Verify your age", m.Outcome.ACCESS_REQUIRED),
    ("HTTP Error 403: Forbidden", m.Outcome.SERVER_REFUSED),
    ("HTTP Error 410: Gone", m.Outcome.URL_UNAVAILABLE),
    ("Unable to download video data", m.Outcome.TRANSFER_FAILURE),
    ("unrecognized exception", m.Outcome.ENGINE_FAILURE),
]:
    assert m.engine_outcome(RuntimeError(msg)) == expected, msg
for code, expected in [(401, m.Outcome.ACCESS_REQUIRED), (403, m.Outcome.SERVER_REFUSED), (404, m.Outcome.URL_UNAVAILABLE)]:
    inner = HTTPError("https://fixture.invalid/", code, "test", {}, None)
    outer = WrapperError("sanitized wrapper")
    outer.exc_info = (type(inner), inner, None)
    assert m.engine_outcome(outer) == expected
assert m.engine_outcome(RuntimeError("socket closed"), True) == m.Outcome.TRANSFER_FAILURE

fixture = dedent("""
    import http.cookiejar
    import urllib.request
    import os
    class YoutubeDL:
        def __init__(self, params):
            self.params = params
            self.cookiejar = http.cookiejar.CookieJar()
        def __enter__(self):
            return self
        def __exit__(self, *_):
            pass
        def download(self, links):
            assert self.params["format"] == "best[ext=mp4][protocol=https]"
            assert self.params["allow_unplayable_formats"] is False
            assert self.params["cookiefile"] is None
            assert links == ["https://x.com/owned/status/123"]
            assert self.params["allowed_extractors"] == ["Twitter"]
            assert {cookie.name for cookie in self.cookiejar} == {"auth_token", "ct0"}
            assert {cookie.domain for cookie in self.cookiejar} == {"x.com", "api.x.com"}
            api = urllib.request.Request("https://api.x.com/1.1/")
            self.cookiejar.add_cookie_header(api)
            assert "auth_token=synthetic" in api.get_header("Cookie")
            assert "ct0=synthetic" in api.get_header("Cookie")
            outcome = os.environ["FGM_TEST_OUTCOME"]
            if outcome == "ok":
                return 0
            if outcome == "transfer":
                self.params["progress_hooks"][0]({"status": "downloading"})
                raise RuntimeError("socket closed")
            raise RuntimeError(outcome)
""")
import os
with tempfile.TemporaryDirectory() as tmp:
    root = Path(tmp)
    (root / "yt_dlp.py").write_text(fixture)
    script = Path(m.__file__).resolve()
    data = {"url": "https://x.com/owned/status/123", "session": [
        "auth_token=synthetic; Domain=x.com; Path=/; Secure",
        "ct0=synthetic; Domain=x.com; Path=/; Secure",
    ], "api_session": [
        "auth_token=synthetic; Domain=.x.com; Path=/; Secure",
        "ct0=synthetic; Domain=.x.com; Path=/; Secure",
    ]}
    def run(payload, outcome):
        r = subprocess.run([sys.executable, str(script), tmp, tmp],
                           input=json.dumps(payload).encode(),
                           capture_output=True, timeout=10,
                           env={**os.environ, "FGM_TEST_OUTCOME": outcome})
        # The real activity also discards stdout/stderr. Test that wrapper emits none.
        assert not r.stdout and not r.stderr
        return r.returncode
    for msg, expected in [
        ("ok", m.Outcome.OK),
        ("Requested format is not available", m.Outcome.NO_DIRECT_MP4),
        ("This video is DRM protected", m.Outcome.PROTECTED_MEDIA),
        ("Login required", m.Outcome.ACCESS_REQUIRED),
        ("HTTP Error 403", m.Outcome.SERVER_REFUSED),
        ("HTTP Error 404", m.Outcome.URL_UNAVAILABLE),
        ("transfer", m.Outcome.TRANSFER_FAILURE),
        ("broken engine", m.Outcome.ENGINE_FAILURE),
    ]:
        assert run(data, msg) == expected, msg
    assert run({**data, "session": []}, "ok") == m.Outcome.SESSION_UNAVAILABLE
    assert run({**data, "session": data["session"][:1]}, "ok") == m.Outcome.SESSION_UNAVAILABLE
    assert run({**data, "url": "https://other.invalid/"}, "ok") == m.Outcome.INVALID_REQUEST
    assert run({**data, "api_session": []}, "ok") == m.Outcome.X_API_SESSION_UNAVAILABLE
    assert run({**data, "api_session": data["api_session"][:1]}, "ok") == m.Outcome.X_API_SESSION_UNAVAILABLE
    assert run({**data, "api_session": [row.replace("synthetic", "other") for row in data["api_session"]]}, "ok") == m.Outcome.X_SESSION_MISMATCH
    assert run({**data, "api_session": [row.replace("Path=/;", "Path=/elsewhere;") for row in data["api_session"]]}, "ok") == m.Outcome.X_API_SESSION_UNAVAILABLE
    assert run({**data, "api_session": [row.replace(".x.com", ".instagram.com") for row in data["api_session"]]}, "ok") == m.Outcome.X_API_SESSION_UNAVAILABLE
print("Local X wrapper diagnostic exit codes verified; no network or actual media.")
