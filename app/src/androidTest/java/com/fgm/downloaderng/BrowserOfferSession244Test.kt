package com.fgm.downloaderng

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BrowserOfferSession244Test {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val page = "https://fixture.invalid/private/page"
    private val file = "https://fixture.invalid/private/file.mp4"
    private val fakeCookie = "fgm_fixture_session=local-only"

    private fun files(): Map<String, Uri> = buildMap {
        val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME),
            "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?", arrayOf("Download/FGMDownloaderNG/%"), null)?.use { c ->
            while (c.moveToNext()) put(c.getString(1), ContentUris.withAppendedId(root, c.getLong(0)))
        }
    }

    private class FixtureConnection(url: String, private val bytes: ByteArray,
            private val statusFor: (String?) -> Int) : HttpURLConnection(URL(url)) {
        private var status: Int? = null
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode(): Int = status ?: statusFor(getRequestProperty("Cookie")).also { status = it }
        override fun getContentType() = "video/mp4"
        override fun getContentLengthLong() = bytes.size.toLong()
        override fun getHeaderField(name: String?): String? = when {
            name.equals("Content-Disposition", true) -> "attachment; filename=sample.mp4"
            else -> null
        }
        override fun getInputStream(): java.io.InputStream {
            // Use the overridden getter explicitly: HttpURLConnection also has a
            // protected responseCode field (-1 in this synthetic connection).
            // Reading that inherited field would reject a legitimate fixture 200.
            val code = getResponseCode()
            if (code != 200) throw FileNotFoundException("fixture denied")
            Log.i("FGM_QA","OFFER244_FIXTURE_STREAM_RESPONSE=200")
            return ByteArrayInputStream(bytes)
        }
    }

    @Test fun explicitOfferUsesSessionOnlyAfter401AndConfirmation() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val bytes = instrument.context.assets.open("qa-offer-cc0.mp4").use { it.readBytes() }
        fun hash(value: ByteArray) = MessageDigest.getInstance("SHA-256").digest(value)
        val before = files().keys
        fun newFiles() = files().filterKeys { it !in before }
        fun visible(text: String) = runCatching { compose.onNodeWithText(text, substring = true).fetchSemanticsNode(); true }.getOrDefault(false)
        val cookieMatches = CopyOnWriteArrayList<Boolean>()
        val noCookie = CopyOnWriteArrayList<Boolean>()
        val requests = AtomicInteger()
        val html = """<!doctype html><meta charset="utf-8"><a download href="/private/file.mp4">Authorized fixture MP4</a>"""
        try {
            instrument.runOnMainSync {
                val manager = CookieManager.getInstance()
                manager.setAcceptCookie(true)
                manager.setCookie(file, "$fakeCookie; Path=/private/; Secure; HttpOnly")
                manager.flush()
                assertTrue(manager.getCookie(file).orEmpty().contains(fakeCookie))
            }
            DownloadService.state.value = DownloadUiState()
            DownloadService.genericVideoIssueForTest = { if (it == page) EngineIssue(EngineFailure.UNSUPPORTED) else null }
            BrowserActivity.pageFixtureForTest = { url ->
                if (url == page) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray())) else
                    WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            }
            DownloadService.webConnectionForTest = { url ->
                assertEquals(file, url)
                FixtureConnection(url, bytes) { cookie ->
                    requests.incrementAndGet()
                    noCookie += cookie.isNullOrEmpty()
                    cookieMatches += (cookie?.contains(fakeCookie) == true)
                    if (cookie?.contains(fakeCookie) == true) 200 else 401
                }
            }
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput(page)
            compose.onNodeWithText("Scarica", substring = false).performClick()
            compose.waitUntil(30_000) { visible("File 1 · MP4 · fixture.invalid") }
            compose.onNodeWithText("File 1 · MP4 · fixture.invalid").performClick()
            compose.waitUntil(15_000) { visible("Scarica file offerto") }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(30_000) { visible("Scarica con la sessione del sito") && !DownloadService.state.value.running }
            assertEquals(1, requests.get())
            assertEquals(listOf(true), noCookie.toList())
            assertEquals(listOf(false), cookieMatches.toList())
            assertTrue(newFiles().isEmpty())
            instrument.runOnMainSync {
                assertTrue("Fixture session no longer available before confirmation",
                    CookieManager.getInstance().getCookie(file).orEmpty().contains(fakeCookie))
            }
            compose.onNodeWithText("Scarica con la sessione del sito").performClick()
            try {
                compose.waitUntil(40_000) {
                    !DownloadService.state.value.running && DownloadService.state.value.webSessionRetryUrl == null
                }
            } finally {
                val state = DownloadService.state.value
                Log.i("FGM_QA", "OFFER244_RETRY_PHASE running=${state.running} pending=${state.webSessionRetryUrl != null} requests=${requests.get()} saved=${newFiles().size} cookieMatched=${cookieMatches.count { it }} result=${state.message.take(150)}")
            }
            assertEquals("Session transfer did not publish a file: ${DownloadService.state.value.message}", 1, newFiles().size)
            assertEquals(2, requests.get())
            assertEquals(listOf(false, true), cookieMatches.toList())
            assertEquals(listOf(true,false), noCookie.toList())
            val saved = app.contentResolver.openInputStream(newFiles().values.single())!!.use { it.readBytes() }
            assertArrayEquals(hash(bytes),hash(saved))
            assertTrue(DownloadService.state.value.logs.none { it.contains(fakeCookie) })
            assertFalse(visible("Scarica con la sessione del sito"))
            Log.i("FGM_QA","OFFER244_EXPLICIT_401_ONE_CONFIRMED_SESSION_BYTES_IDENTICAL=${saved.size}")
            // A server prohibition is not an authentication prompt.
            DownloadService.webConnectionForTest = { url -> FixtureConnection(url, bytes) { cookie ->
                assertTrue(cookie.isNullOrEmpty())
                403
            } }
            compose.onNodeWithText("Scarica file offerto").performClick()
            compose.waitUntil(30_000) { !DownloadService.state.value.running && DownloadService.state.value.message.contains("HTTP 403") }
            assertFalse(visible("Scarica con la sessione del sito"))
            assertEquals(1,newFiles().size)
            Log.i("FGM_QA","OFFER244_403_NO_SESSION_RETRY")
        } finally {
            DownloadService.webConnectionForTest = null
            DownloadService.genericVideoIssueForTest = null
            BrowserActivity.pageFixtureForTest = null
            instrument.runOnMainSync {
                CookieManager.getInstance().setCookie(file,"fgm_fixture_session=; Path=/private/; Secure; Max-Age=0")
                CookieManager.getInstance().flush()
            }
        }
    }

    @Test fun sessionPolicyDoesNotAcceptPlayerOrOtherOriginOrMultipleRequests() {
        val offer = WebMediaOffer(file, page)
        assertTrue(BrowserOfferSession.eligible(offer))
        assertFalse(BrowserOfferSession.eligible(WebMediaOffer(file)))
        assertFalse(BrowserOfferSession.eligible(WebMediaOffer("https://other.invalid/private/file.mp4",page)))
        assertFalse(BrowserOfferSession.eligible(WebMediaOffer("https://fixture.invalid/private/file.m3u8",page)))
        assertFalse(BrowserOfferSession.eligible(WebMediaOffer("https://www.youtube.com/file.mp4","https://www.youtube.com/watch?v=fixture")))
        assertFalse(BrowserOfferSession.eligible(WebMediaOffer("http://fixture.invalid/private/file.mp4",page)))
        val opened = AtomicInteger()
        val once = BrowserOfferSession.singleRequest(offer,fakeCookie) { url ->
            opened.incrementAndGet()
            FixtureConnection(url, byteArrayOf(42)) { 200 }
        }
        assertThrows(java.io.IOException::class.java) { once("https://other.invalid/private/file.mp4") }
        val connection = once(file)
        assertEquals(fakeCookie,connection.getRequestProperty("Cookie"))
        assertFalse(connection.instanceFollowRedirects)
        assertEquals(200, connection.responseCode)
        assertEquals(42, connection.inputStream.use { it.read() })
        assertThrows(java.io.IOException::class.java) { once(file) }
        assertThrows(java.io.IOException::class.java) { once("https://fixture.invalid/private/redirect.mp4") }
        assertEquals(1,opened.get())
        Log.i("FGM_QA","OFFER244_ONE_URL_NO_REDIRECTS_OR_PLATFORM_SESSION")
    }
}
