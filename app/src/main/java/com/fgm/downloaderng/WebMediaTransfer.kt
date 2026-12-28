package com.fgm.downloaderng

import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import kotlin.coroutines.coroutineContext

/** Validates explicitly requested/site-offered files. The default transport remains anonymous. */
internal class WebMediaTransfer(
    private val context: Context,
    private val open: (String) -> HttpURLConnection = ::openAnonymousDownload
) {
    sealed interface Result {
        data class Saved(val uri: Uri) : Result
        data class Rejected(val message: String, val httpStatus: Int? = null, val failedUrl: String? = null) : Result
    }
    private class Refusal(message: String, val httpStatus: Int? = null, val failedUrl: String? = null) : IOException(message)
    private val limit = 1024L * 1024L * 1024L
    private val manifestLimit = 512_000L

    private suspend fun response(
        url: String, sameOrigin: String? = null,
        accept: suspend (HttpURLConnection, String) -> Unit
    ) {
        var current = url
        repeat(5) {
            coroutineContext.ensureActive()
            if (!WebMediaPolicy.safeUrl(current) ||
                sameOrigin != null && !WebMediaPolicy.sameOrigin(sameOrigin, current))
                throw Refusal("Indirizzo o origine non consentiti.")
            val conn = open(current)
            try {
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Accept-Encoding", "identity")
                val status = conn.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location") ?: throw Refusal("Redirect senza destinazione.")
                    current = runCatching { URI(current).resolve(location).toString() }.getOrNull()
                        ?: throw Refusal("Redirect non valido.")
                    return@repeat
                }
                if (status != 200) throw Refusal("Risorsa non disponibile in questa richiesta (HTTP $status).", status, current)
                if (conn.getHeaderField("Content-Range") != null) throw Refusal("Risposta parziale, nessun file pubblicato.")
                accept(conn, current)
                return
            } finally { conn.disconnect() }
        }
        throw Refusal("Troppi reindirizzamenti.")
    }

    private suspend fun copy(conn: HttpURLConnection, output: OutputStream, maximum: Long): Long {
        val expected = conn.contentLengthLong
        if (expected == 0L || expected > maximum) throw Refusal("Dimensione della risorsa non valida.")
        if (conn.getHeaderField("Content-Encoding").let { it != null && !it.equals("identity", true) })
            throw Refusal("Codifica della risposta non supportata.")
        var total = 0L
        conn.inputStream.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > maximum) throw Refusal("Limite dimensione superato.")
                output.write(buffer, 0, count)
            }
        }
        if (total == 0L || expected >= 0 && total != expected)
            throw Refusal("Trasferimento incompleto.")
        return total
    }

    suspend fun save(
        offer: WebMediaOffer, prefix: String, attachmentRequired: Boolean,
        expectedVideo: Boolean? = null, originLock: Boolean = false
    ): Result {
        require(prefix.matches(Regex("[A-Za-z0-9_-]{1,100}")))
        val file = File.createTempFile("fgm_web_", ".part", context.cacheDir)
        try {
            val declared = offer.declaredByPage
            val opaqueEndpoint = declared != null && WebMediaPolicy.genericTypedEndpoint(declared, offer.url)
            if (declared != null && !opaqueEndpoint && WebMediaPolicy.declared(declared, offer.url, null) == null)
                return Result.Rejected("Offerta della pagina non valida.")
            var outputKind: WebMediaKind? = null
            var plan: WebMediaPolicy.Fragments? = null
            var playlistOrigin: String? = null
            response(offer.url, declared ?: offer.url.takeIf { originLock }) { conn, finalUrl ->
                val kind = WebMediaPolicy.responseKind(finalUrl, conn.contentType)
                    ?: throw Refusal("Formato multimediale non riconosciuto.")
                // Opaque endpoints must have their own recognized media MIME, not a redirected
                // filename guessed from application/octet-stream or HTML.
                if (opaqueEndpoint && WebMediaPolicy.mimeKind(conn.contentType) == null)
                    throw Refusal("Tipo multimediale dell’offerta non confermato dal server.")
                if (expectedVideo != null && kind.video != expectedVideo)
                    throw Refusal("Formato diverso da quello richiesto.")
                if ((opaqueEndpoint || (attachmentRequired && declared == null)) &&
                    !DownloadPolicy.isAttachment(conn.getHeaderField("Content-Disposition")))
                    throw Refusal("Il sito non offre più un file da scaricare.")
                if (kind.manifest) {
                    val contents = java.io.ByteArrayOutputStream()
                    copy(conn, contents, manifestLimit)
                    val text = contents.toString("UTF-8")
                    plan = (if (kind == WebMediaKind.HLS) WebMediaPolicy.hls(finalUrl, text)
                            else WebMediaPolicy.dash(finalUrl, text))
                        ?: throw Refusal("Flusso non supportato: serve un VOD fMP4 chiaro, completo e a traccia unica.")
                    playlistOrigin = finalUrl
                    outputKind = WebMediaKind.MP4
                } else {
                    file.outputStream().use { copy(conn, it, limit) }
                    outputKind = kind
                }
            }
            plan?.let { parts ->
                val origin = playlistOrigin ?: throw Refusal("Origine del flusso non valida.")
                var written = 0L
                file.outputStream().use { out ->
                    for ((index, url) in (listOf(parts.initialization) + parts.segments).withIndex()) {
                        val start = written
                        response(url, origin) { conn, _ ->
                            val mime = conn.contentType.orEmpty().substringBefore(';').trim().lowercase()
                            if (mime !in setOf("video/mp4", "application/mp4", "video/iso.segment", "application/octet-stream"))
                                throw Refusal("Segmento fMP4 non riconosciuto.")
                            written += copy(conn, out, limit - written)
                        }
                        out.flush()
                        if (!validFragment(file, start, written, index == 0))
                            throw Refusal("Segmento fMP4 non valido o incompleto.")
                    }
                }
            }
            val kind = outputKind ?: throw Refusal("Nessun file multimediale.")
            coroutineContext.ensureActive()
            if (!validMedia(file, kind, plan?.declaredDurationUs)) throw Refusal("File non riproducibile, protetto o incompleto (tracce/durata).")
            val saved = publishDownload(context, file, "${prefix}.${kind.ext}", kind.mime)
                ?: return Result.Rejected("Memoria Downloads non accessibile.")
            return Result.Saved(saved)
        } catch (e: Refusal) {
            return Result.Rejected(e.message ?: "Risorsa non utilizzabile.", e.httpStatus, e.failedUrl)
        } catch (_: IOException) {
            return Result.Rejected("Trasferimento o salvataggio non riuscito.")
        } finally { file.delete() }
    }

    private fun validFragment(file: File, start: Long, end: Long, initialization: Boolean): Boolean {
        return try {
            RandomAccessFile(file, "r").use { input ->
                input.seek(start)
                var boxes = 0
                val types = mutableSetOf<String>()
                while (input.filePointer < end) {
                    val offset = input.filePointer
                    if (end - offset < 8 || ++boxes > 10000) return false
                    var size = input.readInt().toLong() and 0xffffffffL
                    val type = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
                    val header = if (size == 1L) {
                        if (end - offset < 16) return false
                        size = input.readLong()
                        16L
                    } else 8L
                    if (size < header || size > end - offset || type == "pssh") return false
                    types.add(type)
                    input.seek(offset + size)
                }
                if (initialization) "ftyp" in types && "moov" in types
                else "moof" in types && "mdat" in types
            }
        } catch (_: IOException) { false }
    }

    private fun validMedia(file: File, kind: WebMediaKind, expectedDurationUs: Long?): Boolean {
        val signature = file.inputStream().use { input -> ByteArray(12).also { input.read(it) } }
        if (kind.video) {
            val expected = SessionVideo(kind.mime, file.length())
            if (!expected.validSignature(signature)) return false
            val media = MediaExtractor()
            return try {
                media.setDataSource(file.absolutePath)
                if (media.drmInitData != null) return false
                val tracks = (0 until media.trackCount).filter {
                    val type = media.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
                    type.startsWith("video/") || type.startsWith("audio/")
                }
                if (tracks.none { media.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true })
                    return false
                for (track in tracks) {
                    media.selectTrack(track)
                    try {
                        media.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        if (media.sampleSize <= 0 || (media.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0)
                            return false
                        // A clear manifest has a declared duration when supplied. Compare each
                        // actual A/V track, rather than considering a readable first video frame complete.
                        if (expectedDurationUs != null) {
                            val tolerance = maxOf(500_000L, minOf(2_000_000L, expectedDurationUs / 100L))
                            val reported = runCatching { media.getTrackFormat(track).getLong(MediaFormat.KEY_DURATION) }.getOrNull()
                            // Fragmented files sometimes have no duration field. In that case
                            // check real sample timestamps without decoding/rewriting the file.
                            val observed = if (reported != null && reported > 0 &&
                                kotlin.math.abs(reported - expectedDurationUs) <= tolerance) reported else {
                                var last = media.sampleTime
                                var count = 0
                                while (media.advance() && ++count < 2_000_000) {
                                    if ((media.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) return false
                                    last = maxOf(last, media.sampleTime)
                                }
                                last
                            }
                            if (observed <= 0 || kotlin.math.abs(observed - expectedDurationUs) > tolerance)
                                return false
                        }
                    } finally { media.unselectTrack(track) }
                }
                true
            } catch (_: Exception) { false } finally { media.release() }
        }
        val matches = when (kind) {
            WebMediaKind.PNG -> signature.copyOfRange(0, 8).contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            WebMediaKind.JPEG -> signature[0] == 0xff.toByte() && signature[1] == 0xd8.toByte()
            WebMediaKind.WEBP -> signature.copyOfRange(0, 4).contentEquals("RIFF".encodeToByteArray()) &&
                signature.copyOfRange(8, 12).contentEquals("WEBP".encodeToByteArray())
            else -> false
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return matches && options.outWidth > 0 && options.outHeight > 0
    }
}
