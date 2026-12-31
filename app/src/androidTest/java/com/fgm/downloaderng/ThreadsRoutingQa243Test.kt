package com.fgm.downloaderng

import android.content.ContentUris
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsDisplayed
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

/** Real Home UI and native Threads routing; entirely owned fixtures, no real site requests. */
@RunWith(AndroidJUnit4::class)
class ThreadsRoutingQa243Test {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrument.targetContext

    private fun files(prefix: String): Map<String, Uri> = buildMap {
        val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("$prefix%"), null)?.use { c ->
            while (c.moveToNext()) put(c.getString(1), ContentUris.withAppendedId(root, c.getLong(0)))
        }
    }

    private fun response(raw: String, type: String, data: ByteArray, status: Int = 200, location: String? = null) =
        object : HttpURLConnection(URL(raw)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getContentType() = type
            override fun getContentLengthLong() = data.size.toLong()
            override fun getHeaderField(name: String?) = if (name.equals("Location", true)) location else null
            override fun getInputStream() = ByteArrayInputStream(data)
        }

    private fun mp4Fixture(): ByteArray =
        listOf("init.mp4", "part0.m4s", "part1.m4s").map {
            Base64.decode(instrument.context.assets.open("avhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
        }.fold(byteArrayOf(), ByteArray::plus)

    private fun pngFixture(color: Int): ByteArray = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
        try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    @Test fun shareRedirectToCanonicalMixedPreservesOrderAndBytes() = shareRedirect(false)
    @Test fun photosOnlySharePreservesPositionsAndNeverRequestsVideo() = shareRedirect(true)

    private fun shareRedirect(photosOnly: Boolean) {
        val nonce = System.nanoTime().toString()
        val share = "https://threads.net/share/Share$nonce?xmt=fixture%2Btest&mode=1"
        val relay = "https://www.threads.com/share/Relay$nonce?xmt=second"
        val code = "Post$nonce"
        val canonical = "https://www.threads.com/@fixture/post/$code"
        val cdn = "https://fixture.cdninstagram.com"
        val a = pngFixture(android.graphics.Color.RED)
        val b = pngFixture(android.graphics.Color.BLUE)
        val mp4 = mp4Fixture()
        val html = """<script type="application/json">
            {"code":"$code","user":{"username":"fixture"},"carousel_media_count":3,"carousel_media":[
             {"media_type":1,"display_url":"$cdn/a.png"},
             {"media_type":2,"video_url":"$cdn/b.mp4"},
             {"media_type":1,"display_url":"$cdn/c.png"}]}
            </script>""".toByteArray()
        val hits = CopyOnWriteArrayList<String>()
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            when (raw) {
                share -> response(raw, "text/html", byteArrayOf(), 302, relay)
                relay -> response(raw, "text/html", byteArrayOf(), 307, "/@fixture/post/$code?xmt=ignored")
                canonical -> response(raw, "text/html", html)
                "$cdn/a.png" -> response(raw, "image/png", a)
                "$cdn/b.mp4" -> response(raw, "video/mp4", mp4)
                "$cdn/c.png" -> response(raw, "image/png", b)
                else -> error("Unexpected fixture request")
            }
        }
        val prefix = "Threads_${code}_"
        val expected = if (photosOnly) 2 else 3
        try {
            if (photosOnly) compose.onNodeWithText("Immagini").performClick()
            compose.onNode(hasSetTextAction()).performTextInput(share)
            compose.onNodeWithText(if (photosOnly) "Scarica immagini" else "Scarica").performClick()
            compose.waitUntil(30_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any {
                    "Threads: salvati $expected di $expected" in it
                }
            }
            val expectedUrls = listOf(share, relay, canonical, "$cdn/a.png") +
                (if (photosOnly) emptyList() else listOf("$cdn/b.mp4")) + "$cdn/c.png"
            assertEquals(expectedUrls, hits.toList())
            val stored = files(prefix)
            val expectedNames = listOf("${prefix}001.png") +
                (if (photosOnly) emptyList() else listOf("${prefix}002.mp4")) + "${prefix}003.png"
            assertEquals(expectedNames, stored.keys.sorted())
            assertArrayEquals(a, app.contentResolver.openInputStream(stored.getValue("${prefix}001.png"))!!.use { it.readBytes() })
            assertArrayEquals(b, app.contentResolver.openInputStream(stored.getValue("${prefix}003.png"))!!.use { it.readBytes() })
            if (!photosOnly) assertVideo(stored.getValue("${prefix}002.mp4"), mp4, true, 2_000_000L)
            android.util.Log.i("FGM_THREADS_QA",if (photosOnly) "THREADS_SHARE_PHOTOS_ONLY_ORDER_BYTES_NO_VIDEO" else "THREADS_SHARE_MIXED_ORDER_BYTES_AV")
        } finally {
            DownloadService.webConnectionForTest = null
            files(prefix).values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun shareInterstitialNeverRequestsPlayerAndKeepsManualBrowser() {
        val code = "Interstitial${System.nanoTime()}"
        val link = "https://www.threads.com/share/$code?xmt=fixture"
        val html = """<html><body><video src="https://fixture.cdninstagram.com/not-offered.mp4"></video>
            <script type="application/json">{"code":"$code","video_url":"https://fixture.cdninstagram.com/not-offered.mp4"}</script></body></html>""".toByteArray()
        val hits = CopyOnWriteArrayList<String>()
        val before = files("Threads_").keys
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            check(raw == link) { "Unexpected fixture request" }
            response(raw, "text/html", html)
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any {
                    "il link breve non ha restituito un post verificabile" in it
                }
            }
            assertEquals(listOf(link),hits.toList())
            assertEquals(before,files("Threads_").keys)
            compose.onNodeWithText("Apri post Threads").assertIsDisplayed()
            android.util.Log.i("FGM_THREADS_QA","THREADS_SHARE_INTERSTITIAL_NO_MEDIA_MANUAL_BROWSER")
        } finally {
            DownloadService.webConnectionForTest = null
            files("Threads_").filterKeys { it !in before }.values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun shareExternalRedirectRejectedBeforeAnyExternalRequest() {
        val code = "Outside${System.nanoTime()}"
        val link = "https://www.threads.com/share/$code"
        val hits = CopyOnWriteArrayList<String>()
        val before = files("Threads_").keys
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            check(raw == link) { "Unexpected fixture request" }
            response(raw, "text/html", byteArrayOf(), 302, "https://threads.com.evil.invalid/@fixture/post/Outside")
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any {
                    "reindirizzamento a un post non verificato" in it
                }
            }
            assertEquals(listOf(link),hits.toList())
            assertEquals(before,files("Threads_").keys)
            android.util.Log.i("FGM_THREADS_QA","THREADS_SHARE_EXTERNAL_REDIRECT_NO_REQUEST")
        } finally {
            DownloadService.webConnectionForTest = null
            files("Threads_").filterKeys { it !in before }.values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    private fun assertVideo(uri: Uri, expected: ByteArray, audio: Boolean = false, durationUs: Long? = null) {
        assertArrayEquals(expected, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(app, uri, null)
            val video = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            assertNotNull(video)
            val audioTrack = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
            if (audio) assertNotNull("Audio track must remain present.", audioTrack)
            if (durationUs != null) {
                for (track in listOfNotNull(video, audioTrack)) {
                    extractor.selectTrack(track)
                    try {
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        assertTrue("Track must have playable sample data.", extractor.sampleSize > 0)
                        var last = extractor.sampleTime
                        while (extractor.advance()) last = maxOf(last, extractor.sampleTime)
                        assertTrue("Track timestamp $last, expected duration $durationUs",
                            kotlin.math.abs(last - durationUs) <= 500_000L)
                    } finally { extractor.unselectTrack(track) }
                }
            }
        } finally { extractor.release() }
    }
}
