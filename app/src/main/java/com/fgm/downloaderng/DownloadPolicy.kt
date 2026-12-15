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
