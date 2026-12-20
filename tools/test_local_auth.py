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
