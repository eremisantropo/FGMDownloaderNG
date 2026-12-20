"""Local-auth Lab: one explicitly authorized Instagram Reel, no cookie file.
The Android activity supplies only its own WebView's session, in memory via stdin.
No output from the engine is retained; no private endpoint or verification override.
"""
import http.cookiejar
import json
import re
import sys
import time
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

HOST = "www.instagram.com"
URL_PATTERN = re.compile(r"https://www\.instagram\.com/reel/[A-Za-z0-9_-]+/")
KEY = re.compile(r"^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$")

def exact_https(url):
    try:
        p = urlsplit(url)
        return p.scheme == "https" and p.hostname == HOST and p.port in (None, 443) and p.username is None
    except ValueError:
        return False

class LocalPolicy(http.cookiejar.DefaultCookiePolicy):
    def __init__(self):
        super().__init__(strict_ns_domain=self.DomainStrictNonDomain)
    def return_ok(self, cookie, request):
        return exact_https(request.get_full_url()) and super().return_ok(cookie, request)
    def set_ok(self, cookie, request):
        return exact_https(request.get_full_url()) and super().set_ok(cookie, request)

def scoped_cookie(line):
    if not isinstance(line, str) or len(line) > 8192 or any(ord(c) < 32 or ord(c) == 127 for c in line):
        return None
    parts = line.split(";")
    name, sep, value = parts[0].strip().partition("=")
    if not sep or not KEY.fullmatch(name) or not value or any(c.isspace() for c in value):
        return None
    attrs = {}
    for part in parts[1:]:
        k, _, v = part.strip().partition("=")
        attrs[k.lower()] = v.strip()
    if "partitioned" in attrs:
        return None
    # Narrow the scope to the exact app-owned login origin, never broaden a domain.
    if attrs.get("domain", HOST).lower().lstrip(".") not in (HOST, "instagram.com"):
        return None
    path = attrs.get("path", "/")
    if not path.startswith("/") or any(ord(c) < 32 for c in path):
        return None
    expires = None
    try:
        if "max-age" in attrs:
            expires = int(time.time()) + int(attrs["max-age"])
        elif "expires" in attrs:
            expires = int(parsedate_to_datetime(attrs["expires"]).timestamp())
        if expires is not None and expires <= time.time():
            return None
    except (ValueError, TypeError, OverflowError):
        return None
    return http.cookiejar.Cookie(
        0, name, value, None, False, HOST, False, False, path, True,
        True, expires, expires is None, None, None,
        {"HttpOnly": None} if "httponly" in attrs else {}, False
    )

class SilentLogger:
    def debug(self, *_): pass
    def warning(self, *_): pass
    def error(self, *_): pass

def main():
    if len(sys.argv) != 3:
        return 2
    payload = json.loads(sys.stdin.buffer.read(256 * 1024 + 1))
    url, records = payload["url"], payload["session"]
    if not isinstance(url, str) or not URL_PATTERN.fullmatch(url):
        return 2
    if not isinstance(records, list) or not (1 <= len(records) <= 128):
        return 2
    eligible = [c for c in map(scoped_cookie, records) if c is not None]
    if not eligible:
        return 3
    # Import the already-installed yt-dlp zipapp. No new runtime or network service.
    sys.path.insert(0, sys.argv[1])
    import yt_dlp
    with yt_dlp.YoutubeDL({
        "logger": SilentLogger(), "quiet": True, "noprogress": True,
        "cachedir": False, "cookiefile": None, "cookiesfrombrowser": None,
        "noplaylist": True, "format": "best[ext=mp4][protocol=https]",
        "outtmpl": sys.argv[2] + "/%(id)s.%(ext)s",
        "max_filesize": 1024 * 1024 * 1024,
        "retries": 1, "fragment_retries": 0, "socket_timeout": 20,
        "fixup": "never", "proxy": "", "nocheckcertificate": False,
        "allow_unplayable_formats": False, "ignoreerrors": False,
        "allowed_extractors": ["Instagram"],
    }) as engine:
        engine.cookiejar.set_policy(LocalPolicy())
        for cookie in eligible:
            engine.cookiejar.set_cookie(cookie)
        return int(engine.download([url]) or 0)

if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:
        # Never disclose exception text or raw downloader output.
        sys.exit(4)
