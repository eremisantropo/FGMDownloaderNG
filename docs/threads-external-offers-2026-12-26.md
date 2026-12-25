# Threads and explicitly offered external media

* Threads (threads.com/threads.net) supports canonical post URLs and official same-site
  redirects. It resolves only public, post-scoped metadata from a normal first-party
  request, reusing the existing read-only Meta carousel parser without modifying it.
  It saves complete images/videos in order from Meta's ordinary CDN response and
  reports a partial/unknown set honestly. It does not imitate a crawler or request
  hidden authenticated APIs. One real anonymous metadata probe on a public example
  (HTTP 200, normal FGM user agent, 700981 bytes) exposed no video_versions,
  carousel_media or og:video; no real media was downloaded. Thus the feature is
  implemented but not demonstrated against a live video post. Where no public media
  exists, open the exact Threads post in the browser for site-offered files.
* Meta's supported Threads API includes media objects (media_url, children) and
  OAuth; the app ID, app secret, callback and relevant authorization are prerequisites
  per https://www.postman.com/meta/threads/documentation/dht3nzz/threads-api .
  No secret is embedded in the Android package, no third-party proxy or login-wall
  workaround is used. Upstream yt-dlp site request #7523 remains relevant; the
  crawler-impersonation approach advertised by an external plugin was deliberately
  not used because it says it bypasses a login wall.
* Browser: explicit DownloadListener attachments plus same-origin HTML a[download]
  and link[rel=enclosure] declarations. Candidate list is per document and user
  chooses a file; never sniff hidden requests, player blobs, tokens or cookies.
  Re-fetch anonymously with no cookie bridge; full 200 response, allowed MIME,
  length/signature/container checks and MediaStore publish. MP4/WebM and JPEG/PNG/WebP
  supported. Declared HLS finite clear fMP4 media playlists and static DASH single
  clear MP4 representation SegmentList are assembled locally and checked for readable
  video. All child URLs must be same HTTPS origin and each full fragment validated.
  Reject encrypted manifests, DRM, master, live, range and separate representations;
  no keys fetched, no partial file published. This is intentionally a bounded technical
  implementation for explicitly offered media, not a universal streaming recorder.
* Existing public engine route remains unchanged for non-Threads normal URLs, and
  Instagram, X authenticated paths and Instagram carousel parser/transfer are unchanged.
* Unit tests cover URL identity, explicit offers and encryption/DRM rejection; emulator
  exercises normal link -> Threads UI/service -> actual stored ordered fixture,
  WebView offered file -> user selection -> actual MP4 HLS and DASH, plus no request
  for encrypted resources. Synthetic fixture results do not prove live Threads.

## Audio, duration and explicit-offer compatibility gate

The added avhls assets are locally generated color frames and a 997 Hz synthetic
test tone (no third-party media/music), 2 s H.264/AAC fMP4 and 1 s VP8/Opus WebM.
FFprobe reports both H.264 video 2.000 s and AAC audio 2.064 s in joined MP4;
WebM 1.008 s overall, both tracks present. FFmpeg decoded both tracks of both
files without error. The source MP4 digest is
b654b6583bfc589c36ac0c0929e0fd2653044c45634d62ee2cae9bc56f434606;
WebM ba90548eedd7122adaf08358ed49c882d3961df725dcbe5c608b52c00640e44e.
Browser fixtures check byte identity, actual A/V track sample data and
sample timestamps near the stated duration after MediaStore publication;
ordinary attachment tests retain MP4 and WebM, and explicit playback-only page
and unsupported-format cases must not produce an offer/file. The clear VOD
validator compares declared HLS and MPD duration with each actual A/V track
(reported duration or sample timeline) and rejects unreadable tracks.
This does not certify external live site compatibility.
