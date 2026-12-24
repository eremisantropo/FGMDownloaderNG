# 24 December: Instagram carousel comparison

Compared the exact Kotlin parser blobs from Motori Lab (ca0e6f30; f1b16944...), phone-verified Instagram-only (d2f93a8; c0e9df2e...), and integrated IG+X (eea05567; c0e9df2e...). Their DownloadPolicy blob is identical (1af7ef5b...). The IG-only and IG+X parser blobs are identical.

Standalone compile using Kotlin 2.0.21 and org.json 20240303, the same versions as the project:
- Legacy public fixture with 11 photos: 11 / 11 / 11, exact same positions and URLs.
- Mixed public fixture with 11 entries: 11 / 11 / 11, exact same positions and URLs.
- Photos-only on that mixed fixture: 10 / 10 / 10, kept original positions.
- Query `img_index=11` is stripped by DownloadPolicy.
- Current parser rejects explicit requires_login=true.

One anonymous HTTP 200 metadata-only request to a canonical shortcode transcribed from the user's screenshot returned 484,056 bytes with application/json scripts but no carousel_media, edge_sidecar_to_children, image_versions2, display_url, or public variant marker. All three compiled parsers returned zero candidates on that identical body. The transcription is OCR-derived, so this is not proof of the exact post or a phone regression. No media bytes, real URL, screenshot, cookies, or response body are published.

The tested public fixtures do not reproduce the regression; the reported failures remain real and unresolved. Do not remove private, gated, age, or login checks based on this evidence. We add full UI/service/storage tests for 11 photos from an indexed post and 11 photos plus a video in images-only mode, with exact order/byte checks and no video request. The engine now distinguishes absence of public metadata from missing image URLs or a detected no-photo list; it never begins video transfer in image mode. The authorized Reel motor is unchanged.

A real positive control on a known openly downloadable post is still necessary before declaring the failure resolved.
