"""Local-auth Lab: one explicitly authorized Instagram Reel or X post, no cookie file.
The Android activity supplies only its own WebView's session, in memory via stdin.
No output from the engine is retained; no private endpoint or verification override.
"""
import http.cookiejar
from enum import IntEnum
import json
import re
import sys
import time
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

HOST = "www.instagram.com"
URL_PATTERN = re.compile(r"https://www\.instagram\.com/reel/[A-Za-z0-9_-]+/")
X_PATTERN = re.compile(r"https://x\.com/(?:[A-Za-z0-9_]{1,50}|i/web)/status/[0-9]{1,24}")

def provider_for(url):
    if not isinstance(url, str):
        return None
    if URL_PATTERN.fullmatch(url):
        return HOST, "Instagram"
    if X_PATTERN.fullmatch(url):
        return "x.com", "Twitter"
    return None
KEY = re.compile(r"^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$")

def exact_https(url, host=HOST):
    try:
        p = urlsplit(url)
        return p.scheme == "https" and p.hostname == host and p.port in (None, 443) and p.username is None
    except ValueError:
        return False

class LocalPolicy(http.cookiejar.DefaultCookiePolicy):
    def __init__(self, host=HOST):
        super().__init__(strict_ns_domain=self.DomainStrictNonDomain)
        self.host = host
    def return_ok(self, cookie, request):
        return exact_https(request.get_full_url(), self.host) and super().return_ok(cookie, request)
    def set_ok(self, cookie, request):
        return exact_https(request.get_full_url(), self.host) and super().set_ok(cookie, request)

def scoped_cookie(line, host=HOST):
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
    if attrs.get("domain", host).lower().lstrip(".") not in ((host, "instagram.com") if host == HOST else (host,)):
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
        0, name, value, None, False, host, False, False, path, True,
        True, expires, expires is None, None, None,
        {"HttpOnly": None} if "httponly" in attrs else {}, False
    )

class Outcome(IntEnum):
    OK = 0
    INVALID_REQUEST = 2
    SESSION_UNAVAILABLE = 3
    ENGINE_FAILURE = 4
    ACCESS_REQUIRED = 5
    SERVER_REFUSED = 6
    NO_DIRECT_MP4 = 7
    PROTECTED_MEDIA = 8
    TRANSFER_FAILURE = 9
    URL_UNAVAILABLE = 10

# Fixed categories only. Never return or print the exception itself.
def engine_outcome(error, transferring=False):
    pending = [error]
    seen = set()
    status = None
    messages = []
    while pending and len(seen) < 12:
        item = pending.pop()
        if not isinstance(item, BaseException) or id(item) in seen:
            continue
        seen.add(id(item))
        for key in ("status", "code", "status_code"):
            number = getattr(item, key, None)
            if isinstance(number, int) and 400 <= number <= 599:
                status = number
        messages.append(str(item).lower())
        for key in ("cause", "__cause__", "__context__"):
            pending.append(getattr(item, key, None))
        info = getattr(item, "exc_info", None)
        if isinstance(info, tuple) and len(info) >= 2:
            pending.append(info[1])
    message = "\n".join(messages)
    if "drm protected" in message or "drm-protected" in message or "protected by drm" in message:
        return Outcome.PROTECTED_MEDIA
    if any(part in message for part in (
        "login required", "log in to", "sign in to", "authentication required",
        "age verification", "verify your age", "age-restricted", "age restricted",
        "requires authentication", "requires login",
    )):
        return Outcome.ACCESS_REQUIRED
    if status == 401 or "http error 401" in message:
        return Outcome.ACCESS_REQUIRED
    if status == 403 or "http error 403" in message:
        return Outcome.SERVER_REFUSED
    if status in (404, 410) or "http error 404" in message or "http error 410" in message:
        return Outcome.URL_UNAVAILABLE
    if any(part in message for part in (
        "requested format is not available", "requested format not available",
        "no video formats found", "no suitable formats", "no video in this post",
    )):
        return Outcome.NO_DIRECT_MP4
    if transferring or "unable to download video data" in message:
        return Outcome.TRANSFER_FAILURE
    return Outcome.ENGINE_FAILURE

class SilentLogger:
    def debug(self, *_): pass
    def warning(self, *_): pass
    def error(self, *_): pass

def main():
    if len(sys.argv) != 3:
        return Outcome.INVALID_REQUEST
    try:
        raw = sys.stdin.buffer.read(256 * 1024 + 1)
        if len(raw) > 256 * 1024:
            return Outcome.INVALID_REQUEST
        payload = json.loads(raw)
        url, records = payload["url"], payload["session"]
    except (ValueError, KeyError, TypeError):
        return Outcome.INVALID_REQUEST
    provider = provider_for(url)
    if provider is None:
        return Outcome.INVALID_REQUEST
    host, extractor = provider
    if not isinstance(records, list) or len(records) > 128:
        return Outcome.INVALID_REQUEST
    if not records:
        return Outcome.SESSION_UNAVAILABLE
    eligible = [c for c in (scoped_cookie(record, host) for record in records) if c is not None]
    # The X extractor must have a current login context, not fall back to a guest
    # because the user opened an unverified login page. Never synthesize credentials.
    if host == "x.com" and not {"auth_token", "ct0"}.issubset({c.name for c in eligible}):
        return Outcome.SESSION_UNAVAILABLE
    if not eligible:
        return Outcome.SESSION_UNAVAILABLE
    # Import the already-installed yt-dlp zipapp. No new runtime or network service.
    sys.path.insert(0, sys.argv[1])
    import yt_dlp
    transferring = False
    def mark_transfer(status):
        nonlocal transferring
        if status.get("status") in ("downloading", "finished"):
            transferring = True
    with yt_dlp.YoutubeDL({
        "logger": SilentLogger(), "quiet": True, "noprogress": True,
        "cachedir": False, "cookiefile": None, "cookiesfrombrowser": None,
        "noplaylist": True, "format": "best[ext=mp4][protocol=https]",
        "outtmpl": sys.argv[2] + "/%(id)s.%(ext)s",
        "max_filesize": 1024 * 1024 * 1024,
        "retries": 1, "fragment_retries": 0, "socket_timeout": 20,
        "fixup": "never", "proxy": "", "nocheckcertificate": False,
        "allow_unplayable_formats": False, "ignoreerrors": False,
        "allowed_extractors": [extractor], "progress_hooks": [mark_transfer],
    }) as engine:
        engine.cookiejar.set_policy(LocalPolicy(host))
        for cookie in eligible:
            engine.cookiejar.set_cookie(cookie)
        try:
            return Outcome.ENGINE_FAILURE if engine.download([url]) else Outcome.OK
        except Exception as error:
            return engine_outcome(error, transferring)

if __name__ == "__main__":
    try:
        sys.exit(main())
    except Exception:
        # Never disclose exception text or raw downloader output.
        sys.exit(Outcome.ENGINE_FAILURE)
