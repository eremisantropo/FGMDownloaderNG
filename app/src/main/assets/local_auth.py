"""Local-auth Lab: one explicitly authorized Instagram Reel or X post, no cookie file.
The Android activity supplies only its own WebView's session, in memory via stdin.
No output from the engine is retained; no private endpoint or verification override.
"""
import http.cookiejar
import urllib.request
from enum import IntEnum
import json
import re
import sys
import time
from email.utils import parsedate_to_datetime
from urllib.parse import urlsplit

HOST = "www.instagram.com"
X_HOST = "x.com"
X_API_HOST = "api.x.com"
X_API_CONTEXT = "https://api.x.com/1.1/"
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

class XSessionPolicy(http.cookiejar.DefaultCookiePolicy):
    """Two first-party contexts, each seeded only by WebView for that exact URL."""
    def __init__(self):
        super().__init__(strict_ns_domain=self.DomainStrictNonDomain)
    @staticmethod
    def _same_host(cookie, request):
        # Even if the source Domain was .x.com, every seed is narrowed to the
        # exact origin for which WebView independently returned that record.
        return any(cookie.domain.lower().lstrip(".") == host and
                   exact_https(request.get_full_url(), host)
                   for host in (X_HOST, X_API_HOST))
    def return_ok(self, cookie, request):
        return self._same_host(cookie, request) and super().return_ok(cookie, request)
    def set_ok(self, cookie, request):
        return self._same_host(cookie, request) and super().set_ok(cookie, request)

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
    # The API-origin records must come from a separate getCookieInfo(API_URL);
    # a parent-domain record returned there may be narrowed to that origin.
    # Do not copy records from the page-origin list to the API list.
    domains = (host, "instagram.com") if host == HOST else (
        (host, X_HOST) if host == X_API_HOST else (host,))
    if attrs.get("domain", host).lower().lstrip(".") not in domains:
        return None
    # For the non-root API snapshot, absent Path metadata cannot justify a
    # broader default path. WebView's getCookieInfo normally supplies Path.
    if host == X_API_HOST and "path" not in attrs:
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

def applicable_x_auth(cookies, url):
    """Check applicable names/values locally, without a network request or logging."""
    jar = http.cookiejar.CookieJar(XSessionPolicy())
    for cookie in cookies:
        jar.set_cookie(cookie)
    request = urllib.request.Request(url)
    jar.add_cookie_header(request)
    found = {}
    for pair in (request.get_header("Cookie") or "").split(";"):
        name, sep, value = pair.strip().partition("=")
        if sep and name in ("auth_token", "ct0"):
            if name in found and found[name] != value:
                return None
            found[name] = value
    return found if set(found) == {"auth_token", "ct0"} else None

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
    X_API_SESSION_UNAVAILABLE = 11
    X_SESSION_MISMATCH = 12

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
    if not eligible:
        return Outcome.SESSION_UNAVAILABLE
    if host == X_HOST:
        # Upstream TwitterBaseIE checks login and CSRF at /1.1/ on api.x.com.
        # The previous exact page-origin jar had no eligible cookies there.
        # Only use a real API-origin context provided independently by WebView.
        page_auth = applicable_x_auth(eligible, "https://x.com/")
        if page_auth is None:
            return Outcome.SESSION_UNAVAILABLE
        api_records = payload.get("api_session")
        if not isinstance(api_records, list) or not 1 <= len(api_records) <= 128:
            return Outcome.X_API_SESSION_UNAVAILABLE
        api_eligible = [c for c in (scoped_cookie(record, X_API_HOST) for record in api_records) if c is not None]
        api_auth = applicable_x_auth(api_eligible, X_API_CONTEXT)
        if api_auth is None:
            return Outcome.X_API_SESSION_UNAVAILABLE
        if page_auth != api_auth:
            # Never mix two independent login contexts or synthesize CSRF tokens.
            return Outcome.X_SESSION_MISMATCH
        eligible.extend(api_eligible)
    elif payload.get("api_session"):
        return Outcome.INVALID_REQUEST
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
        engine.cookiejar.set_policy(XSessionPolicy() if host == X_HOST else LocalPolicy(host))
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
