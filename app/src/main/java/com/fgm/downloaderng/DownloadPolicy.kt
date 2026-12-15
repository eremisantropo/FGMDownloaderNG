package com.fgm.downloaderng

import java.net.URI
import java.util.Locale

internal object DownloadPolicy {
    fun https(raw: String): URI? = runCatching { URI(raw) }.getOrNull()?.takeIf {
        it.scheme.equals("https", true) && it.host != null && it.rawUserInfo == null &&
            (it.port == -1 || it.port == 443) && !it.isOpaque
    }

    private val instagramHosts = setOf("instagram.com", "www.instagram.com")
    private val xHosts = setOf("x.com", "www.x.com", "twitter.com", "www.twitter.com")

    fun accountUrl(raw: String, instagram: Boolean): String? =
        https(raw)?.takeIf {
            it.host.lowercase(Locale.ROOT) in (if (instagram) instagramHosts else xHosts)
        }?.toString()

    fun isInstagram(raw: String) = accountUrl(raw, true) != null

    data class InstagramPost(val kind: String, val code: String) {
        val url: String get() = "https://www.instagram.com/$kind/$code/"
    }

    private val postPattern = Regex("^/(p|reels?|tv)/([A-Za-z0-9_-]{1,64})/?$")
    fun instagramPost(raw: String): InstagramPost? {
        val address = accountUrl(raw, true) ?: return null
        val match = postPattern.matchEntire(URI(address).rawPath.orEmpty()) ?: return null
        return InstagramPost(match.groupValues[1].let { if (it == "reels") "reel" else it }, match.groupValues[2])
    }

    /** Preserve opaque or unknown share parameters; discard only known analytics keys. */
    fun normalizedInstagramVideo(raw: String): String? {
        val uri = accountUrl(raw, true)?.let(::https) ?: return null
        instagramPost(raw)?.let { return it.url }
        val path = uri.rawPath.orEmpty()
        if (!path.startsWith("/share/")) return raw
        val ignored = setOf("igsh", "igshid", "utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term")
        val kept = uri.rawQuery?.split('&')?.filter { part ->
            val name = runCatching { java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8") }.getOrNull()
            name?.lowercase(Locale.ROOT) !in ignored
        }?.joinToString("&").orEmpty()
        return "https://${uri.rawAuthority}$path" + if (kept.isEmpty()) "" else "?$kept"
    }

    fun instagramReelAttachment(
        requested: InstagramPost?, displayed: InstagramPost?, url: String, status: Int, headers: Map<String, String>,
        browserDelivery: Boolean = false
    ): XVideoOffer? {
        if (requested?.kind != "reel" || displayed != requested || status != 200 || !instagramCdn(url)) return null
        if (headers.keys.any { it.equals("Content-Range", true) }) return null
        fun header(name: String) = headers.entries.singleOrNull { it.key.equals(name, true) }?.value
        if ((!browserDelivery && !isAttachment(header("Content-Disposition"))) || videoMime(header("Content-Type")) != "video/mp4") return null
        val rawLength = header("Content-Length")
        val length = if (rawLength == null) null else rawLength.trim().toLongOrNull()?.takeIf { it > 0 } ?: return null
        return XVideoOffer("video/mp4", "mp4", length)
    }

    fun instagramCdn(raw: String): Boolean {
        val host = https(raw)?.host?.lowercase(Locale.ROOT) ?: return false
        return host == "cdninstagram.com" || host.endsWith(".cdninstagram.com") ||
            host == "fbcdn.net" || host.endsWith(".fbcdn.net")
    }

    fun videoMime(type: String?): String? =
        type?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.takeIf {
            it == "video/mp4" || it == "video/webm"
        }

    fun isAttachment(disposition: String?) =
        disposition?.substringBefore(';')?.trim()?.equals("attachment", true) == true

    fun directOffer(raw: String, disposition: String?, mime: String?): Boolean =
        https(raw) != null && isAttachment(disposition) && videoMime(mime) != null
}
