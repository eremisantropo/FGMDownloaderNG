package com.fgm.downloaderng

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream

internal enum class XSaveFailure(val label: String) {
    EMPTY("corpo vuoto"), INCOMPLETE("dimensione diversa da quella dichiarata"),
    FORMAT("contenitore video non riconosciuto"), READ_WRITE("errore di lettura o scrittura"),
    PUBLISH("archivio Download non disponibile")
}

internal class XSaveException(val reason: XSaveFailure) : IOException(reason.label)

/** Saves a browser-provided response, not a second request or a replay of the browser session. */
internal fun saveXOfficialVideo(context: Context, body: InputStream, offer: XVideoOffer, instagram: Boolean = false): Uri? {
    return body.use { input ->
        val stage = File.createTempFile("x_attachment_", ".part", context.cacheDir)
        try {
            val size = stage.outputStream().use { output -> input.copyTo(output) }
            if (size == 0L) throw XSaveException(XSaveFailure.EMPTY)
            if (offer.expectedLength != null && size != offer.expectedLength) {
                throw XSaveException(XSaveFailure.INCOMPLETE)
            }
            if (size < 12L) throw XSaveException(XSaveFailure.FORMAT)
            if (!stage.inputStream().use { source ->
                    val prefix = ByteArray(12)
                    java.io.DataInputStream(source).readFully(prefix)
                    offer.looksLikeVideo(prefix)
                }) {
                throw XSaveException(XSaveFailure.FORMAT)
            }
            val prefix = if (instagram) "IG_Reel" else "X"
            publishDownload(context, stage, "${prefix}_${System.currentTimeMillis()}.${offer.extension}", offer.mime)
        } finally { stage.delete() }
    }
}
