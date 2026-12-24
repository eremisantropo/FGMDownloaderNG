# X local session integration: 24 December

Observed upstream source (`yt-dlp` 2026.12.12 and current TwitterBaseIE source): login detection and CSRF lookup use the separate first-party API context; GraphQL requests use the page-origin host. The old exact page-origin cookie policy therefore could not satisfy the extractor's authentication detection even if the embedded browser had a valid login.

An offline probe ran the actual yt-dlp 2026.12.12 extractor with synthetic cookies, no network:
- Old page-only policy: login recognized=false, CSRF absent.
- Independently seeded page and API contexts with exact host/path policy: login recognized=true, CSRF present.
- No cookies returned for third-party or video CDN URLs.

The new adapter obtains separate `CookieManagerCompat.getCookieInfo` results for the two exact first-party contexts, using the API's actual URL. It never copies cookies from one origin's records to another, broadens their domain or path, creates a cookie file, writes credential-bearing logs/arguments, or transmits to a third-party service. API records missing explicit path are rejected. The session tokens must exist for both contexts and agree; otherwise the operation stops before the extractor. Existing DRM, site access and format behavior remains unchanged; no guest fallback is introduced by this adapter. Instagram and public engines are unchanged.

The actual account and the site's download authorization still need verification on a real legitimate post; synthetic login recognition is not proof of download eligibility or a saved MP4.

References: [yt-dlp Twitter extractor source](https://github.com/yt-dlp/yt-dlp/blob/master/yt_dlp/extractor/twitter.py), [AndroidX WebView getCookieInfo](https://developer.android.com/reference/androidx/webkit/CookieManagerCompat).
