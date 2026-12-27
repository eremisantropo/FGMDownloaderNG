package com.fgm.downloaderng

import android.content.ContentUris
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.MediaStore
import android.util.Base64
import android.webkit.WebResourceResponse
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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

/** Real Home/Browser UI and DownloadService/MediaStore; response bytes are owned fixtures, not social-site tests. */
@RunWith(AndroidJUnit4::class)
class WebMediaFromLinkTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrument.targetContext

    private fun parts(): Map<String, ByteArray> = listOf("init.mp4", "index0.m4s", "index1.m4s").associateWith {
        Base64.decode(instrument.context.assets.open("xhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
    }
    private fun avParts(): Map<String, ByteArray> = listOf("init.mp4", "part0.m4s", "part1.m4s").associateWith {
        Base64.decode(instrument.context.assets.open("avhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
    }
    private fun webm(): ByteArray = Base64.decode(instrument.context.assets.open("avhls/direct.webm.b64")
        .bufferedReader().use { it.readText() }, Base64.DEFAULT)
    private fun files(prefix: String): Map<String, Uri> = buildMap {
        val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?", arrayOf("$prefix%"), null)?.use { c ->
            while (c.moveToNext()) put(c.getString(1), ContentUris.withAppendedId(root, c.getLong(0)))
        }
    }

    private fun response(raw: String, type: String, data: ByteArray, status: Int = 200, disposition: String? = null) =
        object : HttpURLConnection(URL(raw)) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getContentType() = type
            override fun getContentLengthLong() = data.size.toLong()
            override fun getHeaderField(name: String?) = if (name.equals("Content-Disposition", true)) disposition else null
            override fun getInputStream() = ByteArrayInputStream(data)
        }

    @Test fun threadsMixedParcelFromOrdinaryPostLink() {
        val code = "Thread${System.nanoTime()}"
        val link = "https://www.threads.com/@fixture/post/$code"
        val cdn = "https://fixture.cdninstagram.com"
        val png = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).let { bitmap ->
            try { ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
            finally { bitmap.recycle() }
        }
        val mp4 = parts().values.fold(byteArrayOf(), ByteArray::plus)
        val html = """<script type="application/json">
            {"code":"$code","user":{"username":"fixture"},"carousel_media_count":2,"carousel_media":[
             {"media_type":1,"display_url":"$cdn/image.png"},
             {"media_type":2,"video_url":"$cdn/video.mp4"}]}
            </script>""".toByteArray()
        val hits = CopyOnWriteArrayList<String>()
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            when (raw) {
                link -> response(raw, "text/html", html)
                "$cdn/image.png" -> response(raw, "image/png", png)
                "$cdn/video.mp4" -> response(raw, "video/mp4", mp4)
                else -> error("Unexpected request")
            }
        }
        val prefix = "Threads_${code}_"
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link + "?xmt=fixture")
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any { "Threads: salvati 2 di 2" in it }
            }
            assertEquals(listOf(link, "$cdn/image.png", "$cdn/video.mp4"), hits.toList())
            val stored = files(prefix)
            assertEquals(listOf("${prefix}001.png", "${prefix}002.mp4"), stored.keys.sorted())
            assertArrayEquals(png, app.contentResolver.openInputStream(stored.getValue("${prefix}001.png"))!!.use { it.readBytes() })
            assertVideo(stored.getValue("${prefix}002.mp4"), mp4)
        } finally {
            DownloadService.webConnectionForTest = null
            files(prefix).values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun gatedThreadsPostNeverRequestsCdn() {
        val code = "Gated${System.nanoTime()}"
        val link = "https://www.threads.com/@fixture/post/$code"
        val html = """<script type="application/json">{"code":"$code","requires_login":true,
            "video_url":"https://fixture.cdninstagram.com/video.mp4"}</script>""".toByteArray()
        val hits = CopyOnWriteArrayList<String>()
        DownloadService.webConnectionForTest = { raw -> hits.add(raw); response(raw, "text/html", html) }
        val prefix = "Threads_${code}_"
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any { "Threads: il sito non ha restituito" in it }
            }
            assertEquals(listOf(link), hits.toList())
            assertTrue(files(prefix).isEmpty())
        } finally {
            DownloadService.webConnectionForTest = null
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun threadsCanonicalPostWithExplicitOfferedMp4() {
        val page = "https://www.threads.com/@fixture/post/FixtureOffer"
        val offered = "https://www.threads.com/@fixture/post/permitted.mp4"
        val html = """<html><body><a download href="permitted.mp4">Save permitted file</a>
            <video src="not-offered.mp4"></video></body></html>""".toByteArray()
        val mp4 = avParts().values.fold(byteArrayOf(), ByteArray::plus)
        val hits = CopyOnWriteArrayList<String>()
        val pageHits = CopyOnWriteArrayList<String>()
        BrowserActivity.pageFixtureForTest = { raw ->
            pageHits.add(raw)
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            when (raw) {
                page -> response(raw, "text/html", html)
                offered -> response(raw, "video/mp4", mp4)
                else -> error("Unexpected transfer request")
            }
        }
        val before = files("Web_").keys
        fun newFiles() = files("Web_").filterKeys { it !in before }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page + "?xmt=fixture")
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && DownloadService.state.value.logs.any {
                    "Threads: il sito non ha restituito media pubblici" in it
                }
            }
            assertEquals(listOf(page), hits.toList())
            assertTrue(newFiles().isEmpty())
            compose.onNodeWithText("Apri post Threads").performClick()
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            assertTrue(pageHits.contains(page))
            compose.onNodeWithText("File offerti dal sito: 1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("File 1", substring = true).performClick()
            // BrowserActivity finishes before Home resumes; wait for its confirmation UI deterministically.
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("Scarica file offerto").assertIsDisplayed(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && newFiles().size == 1
            }
            assertEquals(listOf(page, offered), hits.toList())
            assertVideo(newFiles().values.single(), mp4, audio = true, durationUs = 2_000_000)
        } finally {
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            newFiles().values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun genericDeniedEngineOpensNormalPageOnceAndSavesExplicitOffer() {
        val page = "https://fixture.invalid/fallback/page"
        val offered = "https://fixture.invalid/fallback/owned.mp4"
        val html = """<html><body><a download href="owned.mp4">Save permitted file</a>
            <video src="not-offered.mp4"></video></body></html>""".toByteArray()
        val mp4 = avParts().values.fold(byteArrayOf(), ByteArray::plus)
        val engineCalls = CopyOnWriteArrayList<String>()
        val transfers = CopyOnWriteArrayList<String>()
        DownloadService.genericVideoIssueForTest = { raw ->
            engineCalls.add(raw)
            assertEquals(page, raw)
            EngineIssue(EngineFailure.SITE_HTTP, 403)
        }
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw ->
            transfers.add(raw)
            assertEquals(offered, raw)
            response(raw, "video/mp4", mp4)
        }
        val before = files("Web_").keys
        fun newFiles() = files("Web_").filterKeys { it !in before }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica").performClick()
            // No globe click. The exact failed request opens the existing browser.
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            assertEquals(listOf(page), engineCalls.toList())
            assertTrue(transfers.isEmpty())
            compose.onNodeWithText("File offerti dal sito: 1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("File 1", substring = true).performClick()
            // BrowserActivity finishes before Home resumes; wait for its confirmation UI deterministically.
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("Scarica file offerto").assertIsDisplayed(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && newFiles().size == 1
            }
            assertEquals(listOf(page), engineCalls.toList())
            assertEquals(listOf(offered), transfers.toList())
            assertVideo(newFiles().values.single(), mp4, audio = true, durationUs = 2_000_000)
        } finally {
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            newFiles().values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun typedOpaqueExplicitOfferSavesOnlyServerAttachment() = typedOpaqueOffer("attachment; filename=owned.mp4", true)

    @Test fun typedOpaqueInlineResponseIsRejected() = typedOpaqueOffer("inline", false)

    private fun typedOpaqueOffer(disposition: String, expectSaved: Boolean) {
        val page = "https://fixture.invalid/fallback/typed"
        val offered = "https://fixture.invalid/fallback/download?id=42"
        val html = """<html><body><a download type="video/mp4" href="download?id=42">Owned attachment</a>
            <a download href="untyped">Unverified</a><video src="inline.mp4"></video></body></html>""".toByteArray()
        val mp4 = avParts().values.fold(byteArrayOf(), ByteArray::plus)
        val transfers = CopyOnWriteArrayList<String>()
        DownloadService.genericVideoIssueForTest = { raw ->
            assertEquals(page, raw)
            EngineIssue(EngineFailure.SITE_HTTP, 403)
        }
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw ->
            transfers.add(raw)
            assertEquals(offered, raw)
            response(raw, "video/mp4", mp4, disposition = disposition)
        }
        val before = files("Web_").keys
        fun newFiles() = files("Web_").filterKeys { it !in before }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File offerti dal sito: 1", substring = true).assertIsDisplayed()
            assertTrue(transfers.isEmpty())
            compose.onNodeWithText("File 1", substring = true).performClick()
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("Scarica file offerto").assertIsDisplayed(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && if (expectSaved) newFiles().size == 1
                else DownloadService.state.value.logs.any { "Il sito non offre più un file da scaricare" in it }
            }
            assertEquals(listOf(offered), transfers.toList())
            if (expectSaved) assertVideo(newFiles().values.single(), mp4, audio = true, durationUs = 2_000_000)
            else assertTrue(newFiles().isEmpty())
        } finally {
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            newFiles().values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun lateExplicitOfferAppearsAndSavesAfterGenericFallback() {
        val page = "https://fixture.invalid/fallback/dynamic"
        val offered = "https://fixture.invalid/fallback/owned.mp4"
        val html = """<html><body><video src="not-offered.mp4"></video>
            <script>window.addEventListener("load", () => setTimeout(() => {
                const a = document.createElement("a"); a.download = "owned.mp4";
                a.href = "owned.mp4"; a.textContent = "Save permitted file";
                document.body.appendChild(a);
            }, 6000));</script></body></html>""".toByteArray()
        val mp4 = avParts().values.fold(byteArrayOf(), ByteArray::plus)
        val engineCalls = CopyOnWriteArrayList<String>()
        val transfers = CopyOnWriteArrayList<String>()
        DownloadService.genericVideoIssueForTest = { raw ->
            engineCalls.add(raw)
            assertEquals(page, raw)
            EngineIssue(EngineFailure.SITE_HTTP, 403)
        }
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw ->
            transfers.add(raw)
            assertEquals(offered, raw)
            response(raw, "video/mp4", mp4)
        }
        val before = files("Web_").keys
        fun newFiles() = files("Web_").filterKeys { it !in before }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica").performClick()
            // Initial page is fully loaded without any declaration. A later real DOM update offers the file.
            compose.waitUntil(20_000) {
                runCatching { compose.onNodeWithText("Pagina caricata").fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File offerti dal sito: 0", substring = true).assertIsDisplayed()
            assertTrue(transfers.isEmpty())
            // No manual reload, no player-source sniffing. The exact failed attempt opens the existing browser.
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            assertEquals(listOf(page), engineCalls.toList())
            assertTrue(transfers.isEmpty())
            compose.onNodeWithText("File offerti dal sito: 1", substring = true).assertIsDisplayed()
            compose.onNodeWithText("File 1", substring = true).performClick()
            // BrowserActivity finishes before Home resumes; wait for its confirmation UI deterministically.
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("Scarica file offerto").assertIsDisplayed(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && newFiles().size == 1
            }
            assertEquals(listOf(page), engineCalls.toList())
            assertEquals(listOf(offered), transfers.toList())
            assertVideo(newFiles().values.single(), mp4, audio = true, durationUs = 2_000_000)
        } finally {
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            newFiles().values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun withdrawnExplicitOfferIsNotRetained() {
        val page = "https://fixture.invalid/fallback/withdrawn"
        val calls = CopyOnWriteArrayList<String>()
        val transfers = CopyOnWriteArrayList<String>()
        DownloadService.genericVideoIssueForTest = { raw ->
            calls.add(raw)
            EngineIssue(EngineFailure.SITE_HTTP, 403)
        }
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(
                """<html><body><a id="offered" download href="owned.mp4">Save permitted file</a>
                <script>window.addEventListener("load", () => setTimeout(() => {
                    document.getElementById("offered").remove();
                }, 6000));</script><video src="inline.mp4"></video></body></html>""".toByteArray()))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw -> transfers.add(raw); response(raw, "text/plain", byteArrayOf()) }
        val before = files("Web_").keys
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File offerti dal sito: 0", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File 1", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Chiudi").performClick()
            compose.onNodeWithText("Scarica").assertIsDisplayed()
            assertEquals(listOf(page), calls.toList())
            assertTrue(transfers.isEmpty())
            assertEquals(before, files("Web_").keys)
        } finally {
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun genericFallbackWithoutOfferClosesWithoutRetry() {
        val page = "https://fixture.invalid/fallback/no-offer"
        val calls = CopyOnWriteArrayList<String>()
        val transfers = CopyOnWriteArrayList<String>()
        DownloadService.genericVideoIssueForTest = { raw ->
            calls.add(raw)
            assertEquals(page, raw)
            EngineIssue(EngineFailure.SITE_HTTP, 403)
        }
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(
                """<html><body><video src="inline.mp4"></video></body></html>""".toByteArray()))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        DownloadService.webConnectionForTest = { raw -> transfers.add(raw); response(raw, "text/plain", byteArrayOf()) }
        val before = files("Web_").keys
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("Pagina caricata").fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File offerti dal sito: 0", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Chiudi").performClick()
            compose.onNodeWithText("Scarica").assertIsDisplayed()
            compose.onNodeWithText("Scarica file offerto").assertDoesNotExist()
            compose.waitForIdle()
            assertEquals(listOf(page), calls.toList())
            assertTrue(transfers.isEmpty())
            assertEquals(before, files("Web_").keys)
        } finally {
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun encryptedManifestNeverRequestsKeyOrSegments() = kotlinx.coroutines.runBlocking {
        val page = "https://fixture.invalid/protected/page"
        val url = "https://fixture.invalid/protected/index.m3u8"
        val playlist = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            #EXTINF:1.0,
            segment.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val hits = CopyOnWriteArrayList<String>()
        val prefix = "RejectedTest" + System.nanoTime()
        val transfer = WebMediaTransfer(app) { raw ->
            hits.add(raw)
            assertEquals(url, raw)
            response(raw, "application/vnd.apple.mpegurl", playlist.toByteArray())
        }
        try {
            val result = transfer.save(WebMediaOffer(url, page), prefix, attachmentRequired = true)
            assertTrue(result is WebMediaTransfer.Result.Rejected)
            assertEquals(listOf(url), hits.toList())
            assertTrue(files(prefix).isEmpty())
        } finally { files(prefix).values.forEach { app.contentResolver.delete(it, null, null) } }
    }

    @Test fun browserOfferedHlsSavesActualPlayableMp4() = browserFlow(dash = false)
    @Test fun browserOfferedDashSavesActualPlayableMp4() = browserFlow(dash = true)

    private fun browserFlow(dash: Boolean) {
        val page = "https://fixture.invalid/media/page"
        val manifestName = if (dash) "source.mpd" else "source.m3u8"
        val mime = if (dash) "application/dash+xml" else "application/vnd.apple.mpegurl"
        val manifest = if (dash) """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2S"><Period>
            <AdaptationSet mimeType="video/mp4"><Representation id="v"><SegmentList>
            <Initialization sourceURL="init.mp4"/><SegmentURL media="part0.m4s"/><SegmentURL media="part1.m4s"/>
            </SegmentList></Representation></AdaptationSet></Period></MPD>"""
        else """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:1
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:1.0,
            part0.m4s
            #EXTINF:1.0,
            part1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val fragments = avParts()
        val expected = fragments.values.fold(byteArrayOf(), ByteArray::plus)
        val html = """<html><body><a download href="$manifestName">Save permitted file</a>
            <video src="never-request-this.mp4"></video></body></html>"""
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        val hits = CopyOnWriteArrayList<String>()
        DownloadService.webConnectionForTest = { raw ->
            hits.add(raw)
            val name = raw.substringAfterLast('/')
            if (name == manifestName) response(raw, mime, manifest.toByteArray())
            else response(raw, "video/mp4", fragments.getValue(name))
        }
        val before = files("Web_").keys
        fun newFiles() = files("Web_").filterKeys { it !in before }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithContentDescription("Apri browser").performClick()
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText("File 1", substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File 1", substring = true).performClick()
            // BrowserActivity finishes before Home resumes; wait for its confirmation UI deterministically.
            compose.waitUntil(15_000) {
                runCatching { compose.onNodeWithText("Scarica file offerto").assertIsDisplayed(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(20_000) {
                !DownloadService.state.value.running && newFiles().size == 1
            }
            val stored = newFiles().values.single()
            assertVideo(stored, expected, audio = true, durationUs = 2_000_000)
            assertEquals(listOf(manifestName, "init.mp4", "part0.m4s", "part1.m4s").map {
                "https://fixture.invalid/media/$it"
            }, hits.toList())
        } finally {
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
            newFiles().values.forEach { app.contentResolver.delete(it, null, null) }
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }

    @Test fun previousDirectAttachmentsPreserveMp4AndWebmAudio() = kotlinx.coroutines.runBlocking {
        val samples = listOf(
            Triple("clip.mp4", "video/mp4", avParts().values.fold(byteArrayOf(), ByteArray::plus)),
            Triple("clip.webm", "video/webm", webm())
        )
        for ((filename, type, bytes) in samples) {
            val url = "https://fixture.invalid/media/$filename"
            val prefix = "Attachment" + System.nanoTime()
            val hits = CopyOnWriteArrayList<String>()
            val transfer = WebMediaTransfer(app) { raw ->
                hits.add(raw)
                assertEquals(url, raw)
                response(raw, type, bytes, disposition = "attachment")
            }
            try {
                val result = transfer.save(WebMediaOffer(url), prefix, attachmentRequired = true)
                assertTrue(result.toString(), result is WebMediaTransfer.Result.Saved)
                assertEquals(listOf(url), hits.toList())
                assertVideo((result as WebMediaTransfer.Result.Saved).uri, bytes,
                    audio = true, durationUs = if (type == "video/mp4") 2_000_000 else 1_000_000)
            } finally { files(prefix).values.forEach { app.contentResolver.delete(it, null, null) } }
        }
        val url = "https://fixture.invalid/media/unsupported"
        val prefix = "RejectedFormat" + System.nanoTime()
        val rejected = WebMediaTransfer(app) { raw ->
            response(raw, "text/html", "<html>Not a video</html>".toByteArray(), disposition = "attachment")
        }.save(WebMediaOffer(url), prefix, attachmentRequired = true)
        assertTrue(rejected is WebMediaTransfer.Result.Rejected)
        assertTrue((rejected as WebMediaTransfer.Result.Rejected).message.contains("Formato"))
        assertTrue(files(prefix).isEmpty())
    }

    @Test fun playbackWithoutExplicitOfferDoesNotBecomeAFileOffer() {
        val page = "https://fixture.invalid/no-offer/page"
        val html = """<html><body><video src="inline.mp4" controls></video><a href="not-a-download.mp4">View</a></body></html>"""
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        val calls = CopyOnWriteArrayList<String>()
        DownloadService.webConnectionForTest = { raw ->
            calls.add(raw)
            response(raw, "text/html", byteArrayOf())
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithContentDescription("Apri browser").performClick()
            compose.waitUntil(20_000) {
                runCatching { compose.onNodeWithText("Pagina caricata").fetchSemanticsNode(); true }.getOrDefault(false)
            }
            compose.onNodeWithText("File offerti dal sito: 0", substring = true).assertIsDisplayed()
            compose.onNodeWithText("File 1", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Chiudi").performClick()
            assertTrue(calls.isEmpty())
        } finally {
            BrowserActivity.pageFixtureForTest = null
            DownloadService.webConnectionForTest = null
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
