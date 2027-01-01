package com.fgm.downloaderng

import android.content.ContentUris
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/** Real UI, foreground service, Instagram resolver and media storage; only remote responses are fixtures. */
@RunWith(AndroidJUnit4::class)
class CarouselFromLinkTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun savesAllMixedItemsAfterAnEarlierPreview() = runCase(partial = false)
    @Test fun keepsOriginalNamesAndReportsAnIncompleteSet() = runCase(partial = true)

    private fun runCase(partial: Boolean) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val app = instrument.targetContext
        val code = if (partial) "Modules" + System.nanoTime() else "BAa"
        val shared = "https://www.instagram.com/share/$code?igsh=fixed"
        val post = "https://www.instagram.com/p/$code/"
        val folder = "https://fixture.cdninstagram.com"
        val png = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
            try {
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            } finally { bitmap.recycle() }
        }
        val mp4 = listOf("init.mp4", "index0.m4s", "index1.m4s").map {
            Base64.decode(instrument.context.assets.open("xhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
        }.fold(byteArrayOf(), ByteArray::plus)
        val media = """
            "carousel_media_count":3,"carousel_media":[
              {"display_url":"$folder/a.png"},
              {"is_video":true,"video_url":"$folder/b.mp4"},
              {"display_url":"$folder/c.png"}]""".trim()
        val preview = """<script type="application/json">{"code":"$code","display_url":"$folder/preview.png"}</script>"""
        // The successful case exercises the new metadata representation via the real
        // UI/service/storage path, not just the parser. BAa denotes decimal ID 4122.
        val html = (preview + if (partial) {
            """<script type="application/json">{"code":"$code",$media}</script>"""
        } else {
            """<script data-sjs>{"payload":{"if_not_gated_logged_out":{"pk":"4122",$media}}}</script>"""
        }).toByteArray()
        val visited = CopyOnWriteArrayList<String>()
        DownloadService.instagramConnectionForTest = { raw ->
            visited.add(raw)
            when (raw) {
                shared -> response(raw, 302, location = "/p/$code/")
                post -> response(raw, 200, "text/html", html)
                "$folder/a.png", "$folder/c.png" -> response(raw, 200, "image/png", png)
                "$folder/b.mp4" -> if (partial) response(raw, 200, "video/mp4", mp4.copyOf(20), length = mp4.size)
                    else response(raw, 200, "video/mp4", mp4)
                else -> error("Unexpected request")
            }
        }

        fun files(): Map<String, Uri> = buildMap {
            val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("IG_${code}_%"), null)?.use { c ->
                while (c.moveToNext()) put(c.getString(1), ContentUris.withAppendedId(root, c.getLong(0)))
            }
        }

        try {
            compose.onNode(hasSetTextAction()).performTextInput(shared)
            compose.onNodeWithText("Scarica", useUnmergedTree = false).performClick()
            val expected = if (partial) "download incompleto. Salvati 2 di 3" else "salvati 3 di 3"
            compose.waitUntil(20_000) {
                DownloadService.state.value.let { !it.running && it.logs.any { log -> expected in log } } &&
                    files().size == if (partial) 2 else 3
            }
            assertEquals(listOf(shared, post, "$folder/a.png", "$folder/b.mp4", "$folder/c.png"), visited.toList())
            val stored = files()
            val numbers = if (partial) listOf("001.png", "003.png") else listOf("001.png", "002.mp4", "003.png")
            assertEquals(numbers.map { "IG_${code}_$it" }, stored.keys.sorted())
            if (!partial) {
                val uri = stored.getValue("IG_${code}_002.mp4")
                assertArrayEquals(mp4, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                val media = MediaExtractor()
                try {
                    media.setDataSource(app, uri, null)
                    assertTrue((0 until media.trackCount).any {
                        media.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    })
                } finally { media.release() }
            }
        } finally {
            DownloadService.instagramConnectionForTest = null
            files().values.forEach { app.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun savesElevenPublicPhotosFromIndexedPost() = runPhotoCase(mixed = false)
    @Test fun photosOnlyKeepsOriginalPositionsAndNeverFetchesVideo() = runPhotoCase(mixed = true)

    private fun runPhotoCase(mixed: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val code = "PhotoFixture" + System.nanoTime()
        val post = "https://www.instagram.com/p/$code/"
        val indexed = post + "?img_index=11&dmpr=fixture"
        val folder = "https://fixture.cdninstagram.com"
        val total = if (mixed) 12 else 11
        val positions = (1..total).filter { !mixed || it != 6 }
        val images = positions.associateWith { position ->
            Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
                try {
                    bitmap.eraseColor(android.graphics.Color.rgb(position * 11, 40, 100))
                    ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                } finally { bitmap.recycle() }
            }
        }
        val items = org.json.JSONArray()
        for (i in 1..total) {
            items.put(if (mixed && i == 6) {
                org.json.JSONObject().put("media_type", 2).put("video_url", "$folder/$i.mp4")
            } else {
                val candidate = org.json.JSONObject().put("url", "$folder/$i.png").put("width", 2).put("height", 2)
                org.json.JSONObject().put("media_type", 1).put("image_versions2",
                    org.json.JSONObject().put("candidates", org.json.JSONArray().put(candidate)))
            })
        }
        val postJson = org.json.JSONObject().put("code", code).put("carousel_media_count", total)
            .put("requires_login", false).put("is_gated", false).put("carousel_media", items)
        val html = """<html><script>var banner=1;</script><script type="application/json">$postJson</script></html>""".toByteArray()
        val visited = CopyOnWriteArrayList<String>()
        DownloadService.instagramConnectionForTest = { raw ->
            visited.add(raw)
            if (raw == post) response(raw, 200, "text/html", html)
            else {
                val number = raw.removePrefix("$folder/").removeSuffix(".png").toIntOrNull()
                val png = number?.let(images::get)
                if (png == null || raw != "$folder/$number.png") error("Unexpected request, including video")
                response(raw, 200, "image/png", png)
            }
        }
        fun files(): Map<String, Uri> = buildMap {
            val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("IG_${code}_%"), null)?.use { c ->
                while (c.moveToNext()) put(c.getString(1), ContentUris.withAppendedId(root, c.getLong(0)))
            }
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(indexed)
            compose.onNodeWithText("Immagini", useUnmergedTree = false).performClick()
            val successBefore = DownloadService.state.value.logs.count { "salvati 11 di 11" in it }
            val requestBefore = DownloadService.state.value.requestId
            compose.onNodeWithText("Scarica immagini", useUnmergedTree = false).performClick()
            // QA-only: retain the original deadline and all three gate predicates.
            val start = android.os.SystemClock.elapsedRealtime()
            val caseName = if (mixed) "mixed" else "eleven"
            var last = ""
            fun gate(force: Boolean = false): Boolean {
                val state = DownloadService.state.value
                val completed = state.logs.any { log -> "salvati 11 di 11" in log }
                val rows = files().size
                val requests = visited.size
                val service = runCatching {
                    app.getSystemService(android.app.ActivityManager::class.java)
                        .getRunningServices(Int.MAX_VALUE).any {
                            it.service.className == DownloadService::class.java.name
                        }
                }.getOrNull()
                val successes = state.logs.count { "salvati 11 di 11" in it }
                val snapshot = "case=$caseName id=${state.requestId} previousId=$requestBefore running=${state.running} successLog=$completed successCount=$successes previousSuccessCount=$successBefore rows=$rows requests=$requests service=$service"
                if (force || snapshot != last) {
                    android.util.Log.i("FGM_CAROUSEL_QA", "elapsedMs=${android.os.SystemClock.elapsedRealtime()-start} $snapshot")
                    last = snapshot
                }
                return !state.running && completed && rows == 11
            }
            try {
                compose.waitUntil(30_000) { gate() }
                gate(force = true)
            } catch (failure: Throwable) {
                gate(force = true)
                android.util.Log.i("FGM_CAROUSEL_QA", "GATE_FAILED case=$caseName type=${failure.javaClass.simpleName}")
                throw failure
            }
            assertEquals(listOf(post) + positions.map { "$folder/$it.png" }, visited.toList())
            val stored = files()
            val expectedNames = positions.map { "IG_${code}_${it.toString().padStart(3, '0')}.png" }
            assertEquals(expectedNames, stored.keys.sorted())
            positions.zip(expectedNames).forEach { (position, name) ->
                assertArrayEquals(images.getValue(position), app.contentResolver.openInputStream(stored.getValue(name))!!.use { it.readBytes() })
            }
        } finally {
            DownloadService.instagramConnectionForTest = null
            files().values.forEach { app.contentResolver.delete(it, null, null) }
        }
    }

    private fun response(raw: String, status: Int, mime: String? = null,
                         bytes: ByteArray = byteArrayOf(), location: String? = null, length: Int = bytes.size) =
        object : HttpURLConnection(URL(raw)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getContentType() = mime
            override fun getContentLengthLong() = length.toLong()
            override fun getHeaderField(name: String?) = if (name.equals("Location", true)) location else null
            override fun getInputStream() = ByteArrayInputStream(bytes)
        }
}
