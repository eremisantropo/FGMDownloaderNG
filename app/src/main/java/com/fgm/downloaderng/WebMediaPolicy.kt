package com.fgm.downloaderng

import java.net.URI
import java.util.Locale
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

internal enum class WebMediaKind(val mime: String, val ext: String, val video: Boolean = false) {
    MP4("video/mp4", "mp4", true), WEBM("video/webm", "webm", true),
    JPEG("image/jpeg", "jpg"), PNG("image/png", "png"), WEBP("image/webp", "webp"),
    HLS("application/vnd.apple.mpegurl", "m3u8", true), DASH("application/dash+xml", "mpd", true);
    val manifest get() = this == HLS || this == DASH
}

internal data class WebMediaOffer(val url: String, val declaredByPage: String? = null)

internal object WebMediaPolicy {
    fun pathKind(url: String): WebMediaKind? {
        val path = DownloadPolicy.https(url)?.rawPath?.lowercase(Locale.ROOT) ?: return null
        return when (path.substringAfterLast('.', "")) {
            "mp4" -> WebMediaKind.MP4
            "webm" -> WebMediaKind.WEBM
            "jpg", "jpeg" -> WebMediaKind.JPEG
            "png" -> WebMediaKind.PNG
            "webp" -> WebMediaKind.WEBP
            "m3u8" -> WebMediaKind.HLS
            "mpd" -> WebMediaKind.DASH
            else -> null
        }
    }

    private fun mime(raw: String?): String =
        raw.orEmpty().substringBefore(';').trim().lowercase(Locale.ROOT)

    fun mimeKind(raw: String?): WebMediaKind? = when (val type = mime(raw)) {
        "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> WebMediaKind.HLS
        else -> WebMediaKind.entries.firstOrNull { it.mime == type }
    }

    fun responseKind(url: String, contentType: String?): WebMediaKind? =
        mimeKind(contentType) ?: pathKind(url).takeIf { mime(contentType) == "application/octet-stream" }

    fun attachment(url: String, disposition: String?, contentType: String?): WebMediaOffer? =
        if (safeUrl(url) && DownloadPolicy.isAttachment(disposition) && responseKind(url, contentType) != null)
            WebMediaOffer(url) else null

    /** Explicit document declarations, never player requests or arbitrary JS/media URLs. */
    fun declared(page: String, candidate: String, type: String?): WebMediaOffer? {
        if (!sameOrigin(page, candidate) || !safeUrl(candidate)) return null
        val expected = pathKind(candidate)
        if (expected == null) {
            // Generic websites may offer an opaque endpoint via a[download] or link[rel=enclosure].
            // Require an explicit media MIME hint here, and a real attachment response at transfer time.
            if (!genericTypedEndpoint(page, candidate) || mimeKind(type) == null) return null
        } else if (!type.isNullOrBlank() && mimeKind(type) != expected) return null
        return WebMediaOffer(candidate, page)
    }

    /** Only the generic route, within the original HTTPS origin; never a player request. */
    fun genericTypedEndpoint(page: String, candidate: String): Boolean =
        downloadSite(page) == DownloadSite.OTHER && sameOrigin(page, candidate) &&
            safeUrl(candidate) && pathKind(candidate) == null

    fun safeUrl(url: String): Boolean =
        url.length in 1..8192 && DownloadPolicy.https(url)?.let { it.rawFragment == null } == true

    fun sameOrigin(first: String, second: String): Boolean {
        val a = DownloadPolicy.https(first) ?: return false
        val b = DownloadPolicy.https(second) ?: return false
        return a.host.equals(b.host, true)
    }

    private fun child(parent: String, value: String): String? {
        if (value.isBlank() || value.length > 4096) return null
        val url = runCatching { URI(parent).resolve(value).toString() }.getOrNull() ?: return null
        return url.takeIf { safeUrl(it) && sameOrigin(parent, it) }
    }

    data class Fragments(val initialization: String, val segments: List<String>, val declaredDurationUs: Long? = null)

    /** Finite, clear, multiplexed fMP4 media playlist. No keys, master, ranges, live or remote origins. */
    fun hls(parent: String, text: String): Fragments? {
        if (!safeUrl(parent) || text.length > 512_000) return null
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (lines.firstOrNull() != "#EXTM3U" || lines.lastOrNull() != "#EXT-X-ENDLIST") return null
        var initialization: String? = null
        var expectsSegment = false
        var durationTotal = 0.0
        val segments = mutableListOf<String>()
        val allowed = setOf("#EXTM3U", "#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-ENDLIST")
        for (line in lines) {
            when {
                line in allowed -> Unit
                line.startsWith("#EXT-X-MAP:") -> {
                    if (initialization != null || segments.isNotEmpty()) return null
                    val value = Regex("""^#EXT-X-MAP:URI="([^"]+)"$""").matchEntire(line)?.groupValues?.get(1) ?: return null
                    initialization = child(parent, value) ?: return null
                }
                line.startsWith("#EXT-X-KEY:") -> if (line != "#EXT-X-KEY:METHOD=NONE") return null
                line.startsWith("#EXTINF:") -> {
                    if (expectsSegment || initialization == null) return null
                    val duration = line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: return null
                    if (!duration.isFinite() || duration <= 0.0) return null
                    durationTotal += duration
                    if (durationTotal > 7 * 24 * 3600) return null
                    expectsSegment = true
                }
                line.startsWith("#EXT-X-VERSION:") ||
                    line.startsWith("#EXT-X-TARGETDURATION:") ||
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    if (line.substringAfter(':').toLongOrNull()?.let { it >= 0 } != true) return null
                }
                line == "#EXT-X-PLAYLIST-TYPE:VOD" -> Unit
                line.startsWith("#") -> if (line.startsWith("#EXT")) return null // unknown control directives fail closed
                else -> {
                    if (!expectsSegment || segments.size >= 1000) return null
                    segments.add(child(parent, line) ?: return null)
                    expectsSegment = false
                }
            }
        }
        if (expectsSegment || segments.isEmpty()) return null
        return Fragments(initialization ?: return null, segments, (durationTotal * 1_000_000).toLong())
    }

    /** Static DASH SegmentList for a single clear, multiplexed MP4 representation.
     * Reject protection, external entities, templates, byte ranges, separate audio and remote origins.
     */
    fun dash(parent: String, text: String): Fragments? {
        if (!safeUrl(parent) || text.length > 512_000 ||
            text.contains("<!DOCTYPE", true) || text.contains("<!ENTITY", true)) return null
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isExpandEntityReferences = false
            }
            val document = factory.newDocumentBuilder().parse(InputSource(StringReader(text)))
            val root = document.documentElement
            fun Element.tag(): String = localName ?: tagName.substringAfter(':')
            fun Element.direct(name: String): List<Element> = (0 until childNodes.length).mapNotNull {
                (childNodes.item(it) as? Element)?.takeIf { el -> el.tag() == name }
            }
            fun elements(el: Element): List<Element> {
                val list = el.getElementsByTagName("*")
                return (0 until list.length).mapNotNull { list.item(it) as? Element }
            }
            if (root.tag() != "MPD" || root.getAttribute("type") != "static") return@runCatching null
            val all = elements(root)
            if (all.size > 3000 || all.any {
                    it.tag() in setOf("ContentProtection", "BaseURL", "SegmentTemplate", "SegmentBase", "UTCTiming") ||
                        it.hasAttribute("xlink:href") || it.hasAttributeNS("http://www.w3.org/1999/xlink", "href")
                }) return@runCatching null
            val period = root.direct("Period").singleOrNull() ?: return@runCatching null
            val adaptation = period.direct("AdaptationSet").singleOrNull() ?: return@runCatching null
            val representation = adaptation.direct("Representation").singleOrNull() ?: return@runCatching null
            val declared = representation.getAttribute("mimeType").ifBlank { adaptation.getAttribute("mimeType") }
            if (declared != "video/mp4") return@runCatching null
            val lists = representation.direct("SegmentList") + adaptation.direct("SegmentList")
            val list = lists.singleOrNull() ?: return@runCatching null
            val init = list.direct("Initialization").singleOrNull() ?: return@runCatching null
            if (init.hasAttribute("range")) return@runCatching null
            val initialization = child(parent, init.getAttribute("sourceURL")) ?: return@runCatching null
            val segments = list.direct("SegmentURL")
            if (segments.isEmpty() || segments.size > 1000 || segments.any {
                    it.hasAttribute("mediaRange") || it.hasAttribute("indexRange") || it.hasAttribute("index")
                }) return@runCatching null
            val duration = root.getAttribute("mediaPresentationDuration").takeIf { it.isNotBlank() }?.let {
                val value = java.time.Duration.parse(it).toMillis()
                if (value <= 0L || value > 7L * 24 * 3600 * 1000) return@runCatching null
                value * 1000L
            }
            Fragments(initialization, segments.map { child(parent, it.getAttribute("media")) ?: return@runCatching null }, duration)
        }.getOrNull()
    }
}
