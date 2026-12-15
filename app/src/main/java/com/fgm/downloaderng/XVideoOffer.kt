package com.fgm.downloaderng

import java.util.Locale

internal data class XPost(val id: String, val url: String)

internal fun xPost(raw: String): XPost? {
    val parsed = DownloadPolicy.accountUrl(raw, false)?.let(DownloadPolicy::https) ?: return null
    val matcher = X_POST.matchEntire(parsed.rawPath.orEmpty()) ?: return null
    return XPost(matcher.groupValues[1], "https://x.com" + parsed.rawPath)
}

private val X_POST = Regex("^/(?:[A-Za-z0-9_]{1,50}|i/web)/status/([0-9]{1,24})(?:/video/[1-9][0-9]*)?/?$")
private val X_CDN = setOf("video.twimg.com", "pbs.twimg.com")

internal fun isXDownloadOrigin(raw: String): Boolean {
    val address = DownloadPolicy.https(raw) ?: return false
    return DownloadPolicy.accountUrl(raw, false) != null || address.host.lowercase(Locale.ROOT) in X_CDN
}
private val FILENAME = Regex("""(?:^|;)\s*filename\s*=\s*(?:"([^";]+)"|([^";]+))""", RegexOption.IGNORE_CASE)

internal data class XVideoOffer(val mime: String, val extension: String, val expectedLength: Long?) {
    fun looksLikeVideo(prefix: ByteArray): Boolean = prefix.size >= 12 && when (mime) {
        "video/mp4" -> prefix.copyOfRange(4, 8).contentEquals(byteArrayOf(102, 116, 121, 112)) // ftyp
        "video/webm" -> prefix.take(4).map { it.toInt() and 0xff } == listOf(0x1a, 0x45, 0xdf, 0xa3)
        else -> false
    }

    companion object {
        fun fromResponse(
            requestedPost: XPost?, displayedPost: XPost?, url: String, status: Int, headers: Map<String, String>,
            browserDelivery: Boolean = false
        ): XVideoOffer? {
            if (requestedPost == null || displayedPost?.id != requestedPost.id || status != 200) return null
            if (!isXDownloadOrigin(url)) return null

            fun header(name: String) = headers.entries.singleOrNull { it.key.equals(name, true) }?.value
            val disposition = header("Content-Disposition")
            if ((!browserDelivery && !DownloadPolicy.isAttachment(disposition)) ||
                headers.keys.any { it.equals("Content-Range", true) }) return null
            val type = header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            val mime = DownloadPolicy.videoMime(type) ?: if (type == "application/octet-stream") {
                val match = FILENAME.find(disposition.orEmpty()) ?: return null
                val name = match.groupValues[1].ifBlank { match.groupValues[2] }.trim().lowercase(Locale.ROOT)
                when {
                    name.endsWith(".mp4") -> "video/mp4"
                    name.endsWith(".webm") -> "video/webm"
                    else -> return null
                }
            } else return null
            val rawLength = header("Content-Length")
            val length = if (rawLength != null) rawLength.trim().toLongOrNull()?.takeIf { it > 0 } ?: return null else null
            return XVideoOffer(mime, if (mime == "video/mp4") "mp4" else "webm", length)
        }
    }
}
