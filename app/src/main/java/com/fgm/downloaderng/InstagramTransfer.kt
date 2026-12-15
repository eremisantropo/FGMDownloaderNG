package com.fgm.downloaderng

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.io.File
import kotlin.coroutines.coroutineContext

/** Transfers only the public media already selected by the parser, in plan order. */
internal class InstagramTransfer(
    private val context: Context,
    private val fetch: suspend (url: String, destination: File) -> String?
) {
    suspend fun save(
        code: String,
        plan: List<InstagramCarouselParser.Media>,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): List<Uri> {
        require(code.matches(Regex("[A-Za-z0-9_-]{1,64}")))
        val stage = File.createTempFile("ig_media_", ".part", context.cacheDir)
        val saved = mutableListOf<Uri>()
        try {
            for ((index, item) in plan.withIndex()) {
                try {
                    coroutineContext.ensureActive()
                    val address = item.url?.takeIf(DownloadPolicy::instagramCdn) ?: continue
                    // Reuse a single staging file without ever carrying over the previous item's bytes.
                    stage.outputStream().use { }
                    val mime = fetch(address, stage) ?: continue
                    val ext = if (item.video) {
                        if (mime == "video/mp4") "mp4" else continue
                    } else when (mime) {
                        "image/jpeg" -> "jpg"
                        "image/png" -> "png"
                        "image/webp" -> "webp"
                        else -> continue
                    }
                    coroutineContext.ensureActive()
                    if (stage.length() > 0) {
                        val name = "IG_${code}_${item.position.toString().padStart(3, '0')}.$ext"
                        publishDownload(context, stage, name, mime)?.let(saved::add)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: java.io.IOException) {
                    // A failed item must not renumber or prevent the remaining transfers.
                } finally {
                    progress(index + 1, plan.size)
                }
            }
        } finally { stage.delete() }
        return saved
    }
}

internal fun publishDownload(context: Context, source: File, name: String, mime: String): Uri? {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, mime)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FGMDownloaderNG")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val target = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
    return try {
        resolver.openOutputStream(target)?.use { out ->
            source.inputStream().use { input -> input.copyTo(out) }
        } ?: throw java.io.IOException("Destinazione non disponibile")
        if (resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null, null) != 1) throw java.io.IOException("Impossibile pubblicare il file")
        target
    } catch (e: Exception) {
        runCatching { resolver.delete(target, null, null) }
        throw e
    }
}
