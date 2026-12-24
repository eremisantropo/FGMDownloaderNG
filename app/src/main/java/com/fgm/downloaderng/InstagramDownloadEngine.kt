package com.fgm.downloaderng

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/** Public Instagram resolver. An alternative provider can supply a richer plan in future;
 * neither this resolver nor the video fallback receives browser session data. */
internal class InstagramDownloadEngine(
    private val context: Context,
    private val report: (String) -> Unit,
    private val progress: (Float) -> Unit,
    private val reelFallback: suspend (String) -> Unit,
    private val open: (String) -> HttpURLConnection = ::openAnonymousDownload,
    private val accountOpportunity: (String, Int) -> Unit = { _, _ -> }
) {
    suspend fun download(url: String, photosOnly: Boolean) {
        var resolved: DownloadPolicy.InstagramPost? = null
        try {
            val post = resolve(url)
            resolved = post
            val root = post?.let { metadata(it) }
            val reel = post?.kind == "reel"
            val plan = root?.let { InstagramCarouselParser.plan(it, photosOnly, reel) }.orEmpty()
            if (post != null && plan.any { it.url != null }) {
                val transfer = InstagramTransfer(context) { address, file -> fetch(address, file) }
                val saved = transfer.save(post.code, plan) { done, total -> progress(done.toFloat() / total) }
                val more = root?.let(InstagramCarouselParser::possiblyMore) == true
                report(result(saved.size, plan.size, more))
            } else if (!photosOnly && post != null && post.kind != "p" &&
                (root == null || reel && plan.size == 1 && plan.single().video)) {
                report("Instagram: nessun video nei metadati pubblici. Provo il motore video anonimo.")
                reelFallback(post.url)
            } else if (photosOnly) {
                when {
                    root == null -> report("Instagram: la pagina pubblica non ha restituito metadati utilizzabili. Nessun download video avviato.")
                    plan.isEmpty() -> report("Instagram: nessuna foto nell'elenco rilevato. Nessun download video avviato.")
                    else -> report("Instagram: rilevati ${plan.size} elementi richiesti senza URL immagine utilizzabili. Nessun download video avviato.")
                }
            } else if (plan.isNotEmpty()) {
                report(result(0, plan.size, root?.let(InstagramCarouselParser::possiblyMore) == true))
            } else {
                report("Instagram: nessun elenco multimediale disponibile. Nessun file salvato.")
            }
        } catch (_: RateLimited) {
            report("Instagram limita temporaneamente le richieste (HTTP 429). Riprova più tardi.")
        } catch (e: Refused) {
            report("Instagram: la richiesta senza login ha ricevuto HTTP ${e.status}. Nessun download avviato.")
            if (!photosOnly) accountOpportunity(resolved?.url ?: url, e.status)
        }
    }

    private suspend fun resolve(raw: String): DownloadPolicy.InstagramPost? {
        var current = raw
        repeat(5) {
            coroutineContext.ensureActive()
            DownloadPolicy.instagramPost(current)?.let { return it }
            val uri = DownloadPolicy.https(current) ?: return null
            if (!DownloadPolicy.isInstagram(current) || !uri.rawPath.orEmpty().startsWith("/share/")) return null
            val response = open(current)
            try {
                val status = response.responseCode
                checkAccess(status)
                if (status !in setOf(301, 302, 303, 307, 308)) return null
                val location = response.getHeaderField("Location") ?: return null
                val next = uri.resolve(location).toString()
                if (!DownloadPolicy.isInstagram(next)) return null
                current = next
            } finally { response.disconnect() }
        }
        return DownloadPolicy.instagramPost(current)
    }

    private suspend fun metadata(post: DownloadPolicy.InstagramPost): org.json.JSONObject? {
        val response = open(post.url)
        try {
            response.setRequestProperty("Accept", "text/html")
            val status = response.responseCode
            checkAccess(status)
            if (status != 200) {
                report("Instagram: pagina pubblica HTTP $status")
                return null
            }
            val page = response.inputStream.bufferedReader().use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(8192)
                while (out.length < 4_000_000) {
                    coroutineContext.ensureActive()
                    val n = reader.read(buffer, 0, minOf(buffer.size, 4_000_000 - out.length))
                    if (n < 0) break
                    out.append(buffer, 0, n)
                }
                out.toString()
            }
            return InstagramCarouselParser.parse(page, post.code)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            report("Instagram: errore di rete leggendo la pagina pubblica.")
            return null
        } finally { response.disconnect() }
    }

    private suspend fun fetch(url: String, file: File): String? {
        val response = open(url)
        try {
            val status = response.responseCode
            if (status == 429) throw RateLimited()
            if (status != 200) return null
            val mime = response.contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
            if (mime !in setOf("video/mp4", "image/jpeg", "image/png", "image/webp")) return null
            copyDownload(response, file)
            // Content-Length is optional; when present it must match the complete body.
            val expected = response.contentLengthLong
            if (expected >= 0 && expected != file.length()) return null
            return mime.takeIf { mime != "video/mp4" || hasVideoTrack(file) }
        } finally { response.disconnect() }
    }

    private fun hasVideoTrack(file: File): Boolean {
        val media = android.media.MediaExtractor()
        return try {
            media.setDataSource(file.absolutePath)
            (0 until media.trackCount).any {
                media.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        } finally { media.release() }
    }

    private fun checkAccess(status: Int) {
        if (status == 429) throw RateLimited()
        if (status == 401 || status == 403) throw Refused(status)
    }

    private class RateLimited : Exception()
    private class Refused(val status: Int) : Exception()

    companion object {
        internal fun result(saved: Int, expected: Int, more: Boolean): String = when {
            more -> "Instagram: salvati $saved file; elenco incompleto, totale non verificato."
            saved < expected -> "Instagram: download incompleto. Salvati $saved di $expected elementi richiesti."
            else -> "Instagram: salvati $saved di $expected elementi rilevati. Ordine indicato nei nomi."
        }
    }
}

internal fun openAnonymousDownload(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    instanceFollowRedirects = false
    connectTimeout = 15000
    readTimeout = 20000
}

internal suspend fun copyDownload(request: HttpURLConnection, file: File) {
    request.inputStream.use { input ->
        file.outputStream().use { out ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
        }
    }
    coroutineContext.ensureActive()
}
