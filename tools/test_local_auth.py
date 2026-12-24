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
