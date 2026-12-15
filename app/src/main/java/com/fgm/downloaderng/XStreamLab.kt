package com.fgm.downloaderng

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

internal enum class XPageSignal(val label: String) {
    REQUESTED_POST("post richiesto aperto"),
    LOGIN("pagina di accesso del sito"),
    OTHER_X_PAGE("altra pagina del sito"),
    OTHER("pagina non riconosciuta")
}

internal fun xPageSignal(raw: String?, post: XPost?): XPageSignal {
    val page = raw?.let { DownloadPolicy.accountUrl(it, false) }?.let(DownloadPolicy::https)
        ?: return XPageSignal.OTHER
    if (post != null && xPost(page.toString())?.id == post.id) return XPageSignal.REQUESTED_POST
    val path = page.path.orEmpty().trimEnd('/')
    if (path == "/login" || path == "/i/flow/login") return XPageSignal.LOGIN
    return XPageSignal.OTHER_X_PAGE
}

internal enum class XLabResponse(val label: String) {
    OTHER_POST("risposta fuori dal post richiesto"),
    OTHER_ORIGIN("origine non ammessa"),
    DENIED("il server ha rifiutato la richiesta; causa non confermata"),
    RATE_LIMIT("richieste limitate dal server"),
    OTHER_STATUS("risposta non completa o non riuscita"),
    NO_ATTACHMENT("nessun allegato esplicito"),
    MP4("allegato MP4"),
    WEBM("allegato WebM"),
    HLS("manifest HLS offerto esplicitamente"),
    OTHER_FORMAT("allegato non riconosciuto o parziale")
}

internal fun classifyXResponse(
    requested: XPost?, displayed: XPost?, url: String, status: Int, headers: Map<String, String>,
    browserDelivery: Boolean = false
): XLabResponse {
    if (requested == null || displayed?.id != requested.id) return XLabResponse.OTHER_POST
    if (!isXDownloadOrigin(url)) return XLabResponse.OTHER_ORIGIN
    if (status == 401 || status == 403) return XLabResponse.DENIED
    if (status == 429) return XLabResponse.RATE_LIMIT
    if (status != 200) return XLabResponse.OTHER_STATUS
    val disposition = headers.entries.singleOrNull { it.key.equals("Content-Disposition", true) }?.value
    if (!browserDelivery && !DownloadPolicy.isAttachment(disposition)) return XLabResponse.NO_ATTACHMENT
    if (headers.keys.any { it.equals("Content-Range", true) }) return XLabResponse.OTHER_FORMAT
    val offer = XVideoOffer.fromResponse(requested, displayed, url, status, headers, browserDelivery)
    if (offer != null) return if (offer.mime == "video/mp4") XLabResponse.MP4 else XLabResponse.WEBM
    return if (isHlsMime(headers)) XLabResponse.HLS else XLabResponse.OTHER_FORMAT
}

internal fun isHlsMime(headers: Map<String, String>): Boolean {
    val mime = headers.entries.singleOrNull { it.key.equals("Content-Type", true) }?.value
        ?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
    return mime in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl")
}

internal fun classifyInstagramReelResponse(
    requested: DownloadPolicy.InstagramPost?, displayed: DownloadPolicy.InstagramPost?,
    url: String, status: Int, headers: Map<String, String>, browserDelivery: Boolean = false
): XLabResponse {
    if (requested?.kind != "reel" || displayed != requested) return XLabResponse.OTHER_POST
    if (!LabMediaOrigin.INSTAGRAM.accepts(url)) return XLabResponse.OTHER_ORIGIN
    if (status == 401 || status == 403) return XLabResponse.DENIED
    if (status == 429) return XLabResponse.RATE_LIMIT
    if (status != 200) return XLabResponse.OTHER_STATUS
    val disposition = headers.entries.singleOrNull { it.key.equals("Content-Disposition", true) }?.value
    if (!browserDelivery && !DownloadPolicy.isAttachment(disposition)) return XLabResponse.NO_ATTACHMENT
    if (headers.keys.any { it.equals("Content-Range", true) }) return XLabResponse.OTHER_FORMAT
    if (DownloadPolicy.instagramReelAttachment(requested, displayed, url, status, headers, browserDelivery) != null) return XLabResponse.MP4
    return if (isHlsMime(headers)) XLabResponse.HLS else XLabResponse.OTHER_FORMAT
}

internal fun instagramLabPage(raw: String?, reel: DownloadPolicy.InstagramPost): XPageSignal {
    val uri = raw?.let { DownloadPolicy.accountUrl(it, true) }?.let(DownloadPolicy::https) ?: return XPageSignal.OTHER
    if (DownloadPolicy.instagramPost(uri.toString()) == reel) return XPageSignal.REQUESTED_POST
    if (uri.path.orEmpty().startsWith("/accounts/login")) return XPageSignal.LOGIN
    return XPageSignal.OTHER_X_PAGE
}

/** An operator-supplied media URL is different from a playback request observed in a page. */
internal fun directLabMediaUrl(raw: String, origin: LabMediaOrigin): java.net.URI? {
    val uri = DownloadPolicy.https(raw) ?: return null
    if (uri.rawFragment != null || !origin.accepts(uri.toString())) return null
    val path = uri.rawPath.orEmpty().lowercase(java.util.Locale.ROOT)
    return uri.takeIf { listOf(".mp4", ".webm", ".m3u8").any { path.endsWith(it) } }
}

internal fun directLabVideo(uri: java.net.URI, origin: LabMediaOrigin, headers: Map<String, String>): XVideoOffer? {
    if (directLabMediaUrl(uri.toString(), origin) == null ||
        headers.keys.any { it.equals("Content-Range", true) }) return null
    fun header(name: String) = headers.entries.singleOrNull { it.key.equals(name, true) }?.value
    val mime = DownloadPolicy.videoMime(header("Content-Type")) ?: return null
    val path = uri.rawPath.lowercase(java.util.Locale.ROOT)
    val extension = if (mime == "video/mp4") "mp4" else "webm"
    if (!path.endsWith(".$extension")) return null
    val rawLength = header("Content-Length")
    val length = if (rawLength == null) null else rawLength.trim().toLongOrNull()?.takeIf { it > 0 } ?: return null
    return XVideoOffer(mime, extension, length)
}

internal enum class XHlsReport(val label: String) {
    VOD("HLS VOD: nessuna chiave dichiarata in questo manifest"),
    MASTER("HLS con varianti: manifest secondari non richiesti; cifratura non verificata"),
    UNFINISHED("HLS live o incompleto: non è un file finito"),
    ENCRYPTED("HLS: rilevata dichiarazione di cifratura; nessuna chiave o segmento richiesto"),
    DRM("HLS: il manifest dichiara un sistema DRM; nessun tentativo di ottenere le chiavi"),
    INVALID("HLS: risposta non riconosciuta come playlist"),
    TOO_LARGE("HLS: manifest oltre il limite di analisi"),
    READ_FAILED("HLS: errore durante la lettura del manifest")
}

internal data class XHlsInspection(val report: XHlsReport, val lines: List<String> = emptyList())

/** Inspect only the bounded body handed to the app. No network or segment requests. */
internal fun readXHls(body: InputStream, limit: Int = 128 * 1024): XHlsInspection = body.use { input ->
    val received = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (received.size() <= limit) {
        val n = input.read(buffer, 0, minOf(buffer.size, limit + 1 - received.size()))
        if (n < 0) break
        if (n == 0) return@use XHlsInspection(XHlsReport.INVALID)
        received.write(buffer, 0, n)
    }
    if (received.size() > limit) return@use XHlsInspection(XHlsReport.TOO_LARGE)
    val lines = received.toString("UTF-8").removePrefix("\uFEFF").lineSequence().map(String::trim).toList()
    if (lines.firstOrNull() != "#EXTM3U") return@use XHlsInspection(XHlsReport.INVALID)
    val keys = lines.filter { it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:") }
    val drm = listOf("com.apple.streamingkeydelivery", "widevine", "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",
        "playready", "9a04f079-9840-4286-ab92-e65be0885f95")
    if (keys.any { line -> drm.any { line.contains(it, ignoreCase = true) } }) return@use XHlsInspection(XHlsReport.DRM)
    if (keys.any { !Regex("""^\s*METHOD=NONE(?:,|$)""").containsMatchIn(it.substringAfter(':')) }) {
        return@use XHlsInspection(XHlsReport.ENCRYPTED)
    }
    if (lines.any { it.startsWith("#EXT-X-STREAM-INF:") || it.startsWith("#EXT-X-I-FRAME-STREAM-INF:") }) {
        return@use XHlsInspection(XHlsReport.MASTER)
    }
    if (lines.any { it == "#EXT-X-ENDLIST" } && lines.any { it.startsWith("#EXTINF:") }) XHlsInspection(XHlsReport.VOD, lines)
    else XHlsInspection(XHlsReport.UNFINISHED)
}

internal fun inspectXHls(body: InputStream, limit: Int = 128 * 1024) = readXHls(body, limit).report
