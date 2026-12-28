package com.fgm.downloaderng

import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One user-confirmed transfer of a complete, explicitly offered file on the same HTTPS origin.
 * No cookies are stored, exported, put in an Intent, passed to yt-dlp, or used for redirects.
 * The caller reads the WebView's own session only after a validated 401 on this selected offer.
 */
internal object BrowserOfferSession {
    fun eligible(offer: WebMediaOffer): Boolean {
        val page = offer.declaredByPage ?: return false
        if (downloadSite(page) != DownloadSite.OTHER || downloadSite(offer.url) != DownloadSite.OTHER)
            return false
        val kind = WebMediaPolicy.pathKind(offer.url)
        return kind in setOf(WebMediaKind.MP4, WebMediaKind.WEBM) &&
            WebMediaPolicy.declared(page, offer.url, null) != null
    }

    fun singleRequest(
        offer: WebMediaOffer,
        cookie: String,
        open: (String) -> HttpURLConnection
    ): (String) -> HttpURLConnection {
        require(eligible(offer))
        require(cookie.isNotBlank() && cookie.length <= 32_768 &&
            cookie.none { it == '\r' || it == '\n' || it == '\u0000' })
        val used = AtomicBoolean(false)
        return { url ->
            if (url != offer.url || !used.compareAndSet(false, true)) {
                throw IOException("Il trasferimento con sessione non segue reindirizzamenti o risorse ulteriori.")
            }
            open(url).apply {
                instanceFollowRedirects = false
                setRequestProperty("Cookie", cookie)
            }
        }
    }
}
