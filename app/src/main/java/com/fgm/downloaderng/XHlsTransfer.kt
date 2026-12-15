package com.fgm.downloaderng

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.WebRequest
import org.mozilla.geckoview.WebResponse
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeoutException

private enum class XHlsBytes { INIT_MP4, PART_MP4, PART_TS }
internal class XHlsSaveError(val stage: String, val http: Int? = null) : IOException(stage)

internal fun openLabGeckoResponse(
    executor: GeckoWebExecutor,
    ui: Handler,
    cleanup: (InputStream) -> Unit,
    uri: URI
): WebResponse {
    val result = executor.fetch(WebRequest.Builder(uri.toString()).build(), GeckoWebExecutor.FETCH_FLAGS_NO_REDIRECTS)
    val response = try {
        result.poll(20_000)
    } catch (e: TimeoutException) {
        result.withHandler(ui).accept({ late -> late?.body?.let(cleanup) }, { _ -> })
        throw XHlsSaveError("risorsa: Gecko non ha risposto in tempo")
    } catch (_: Exception) {
        throw XHlsSaveError("risorsa: richiesta Gecko non riuscita")
    } ?: throw XHlsSaveError("risorsa: risposta Gecko assente")
    val body = response.body
    if (response.statusCode != 200 || response.redirected ||
        DownloadPolicy.https(response.uri) != uri ||
        response.headers.keys.any { it.equals("Content-Range", true) }) {
        body?.use {}
        throw XHlsSaveError("risorsa: risposta negata, reindirizzata o parziale", response.statusCode.takeIf { it in 100..599 })
    }
    if (body == null) throw XHlsSaveError("risorsa: corpo assente")
    response.setReadTimeoutMillis(15_000)
    return response
}

internal fun geckoHlsResource(executor: GeckoWebExecutor, ui: Handler, cleanup: (InputStream) -> Unit, uri: URI): InputStream =
    openLabGeckoResponse(executor, ui, cleanup, uri).body ?: throw XHlsSaveError("risorsa: corpo assente")

internal fun saveXHls(
    app: Context, plan: XHlsPlan, fetch: (URI) -> InputStream
): Uri? {
    val start = SystemClock.elapsedRealtime()
    var total = 0L
    val stage = File.createTempFile("x_hls_", ".part", app.cacheDir)
    try {
        stage.outputStream().buffered().use { output ->
            fun append(url: URI, kind: XHlsBytes) {
                val minSize = if (kind == XHlsBytes.PART_TS) 189 else 8
                val prefix = ByteArray(minSize)
                val data = try { fetch(url) } catch (e: XHlsSaveError) { throw e }
                catch (_: Exception) { throw XHlsSaveError("risorsa: apertura non riuscita") }
                data.use { input ->
                    try { DataInputStream(input).readFully(prefix) }
                    catch (_: IOException) { throw XHlsSaveError("trasferimento: segmento vuoto o incompleto") }
                    val box = if (minSize == 8) String(prefix, 4, 4, Charsets.US_ASCII) else ""
                    val valid = when (kind) {
                        XHlsBytes.INIT_MP4 -> box == "ftyp"
                        XHlsBytes.PART_MP4 -> box in setOf("styp", "moof", "sidx")
                        XHlsBytes.PART_TS -> prefix[0] == 0x47.toByte() && prefix[188] == 0x47.toByte()
                    }
                    if (!valid) throw XHlsSaveError("trasferimento: contenitore del segmento non riconosciuto")
                    output.write(prefix)
                    var size = prefix.size.toLong()
                    total += size
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        if (total > 512L * 1024 * 1024 || SystemClock.elapsedRealtime() - start > 180_000) {
                            throw XHlsSaveError("trasferimento: limite di tempo o spazio superato")
                        }
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        total += n
                        size += n
                    }
                    if (kind == XHlsBytes.PART_TS && size % 188L != 0L) {
                        throw XHlsSaveError("trasferimento: ultimo pacchetto TS incompleto")
                    }
                }
            }
            plan.init?.let { append(it, XHlsBytes.INIT_MP4) }
            val kind = if (plan.init == null) XHlsBytes.PART_TS else XHlsBytes.PART_MP4
            plan.segments.forEach { append(it, kind) }
        }
        return publishDownload(app, stage, "X_HLS_${System.currentTimeMillis()}.${plan.extension}", plan.mime)
    } finally { stage.delete() }
}
