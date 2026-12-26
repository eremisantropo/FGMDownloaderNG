package com.fgm.downloaderng

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.webkit.WebResourceResponse
import androidx.compose.ui.test.assertIsDisplayed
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
import java.util.concurrent.CopyOnWriteArrayList

/** Real Home → Browser UI; the site and external Activity boundary are owned fixtures. */
@RunWith(AndroidJUnit4::class)
class ThreadsNavigationFromLinkTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun shareDeepLinkIsConsumedAndOnlyExplicitCleanHttpsIsLaunched() {
        val link = "https://www.threads.com/share/FixtureHandoff"
        val instrument = InstrumentationRegistry.getInstrumentation()
        val external = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                external.add(Intent(intent))
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrument.addMonitor(monitor)
        // The page supplies a deliberately untrusted intent, and a previous offer to
        // ensure a blocked navigation invalidates the old document's candidate.
        val html = """
            <html><body><a download href="/old.mp4">Old offer</a>
            <script>setTimeout(function() {
              location.href = "intent://evil.invalid/test#Intent;scheme=evil;package=com.untrusted;S.browser_fallback_url=https%3A%2F%2Fevil.invalid%2F;end";
            }, 1200);</script></body></html>
        """.trimIndent()
        BrowserActivity.pageFixtureForTest = { raw ->
            if (raw == link) WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(html.toByteArray()))
            else WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link)
            compose.onNodeWithText("Apri post Threads").performClick()
            val action = "Apri Threads nell’app ufficiale o nel browser"
            compose.waitUntil(25_000) {
                runCatching { compose.onNodeWithText(action).fetchSemanticsNode(); true }.getOrDefault(false)
            }
            assertTrue("No automatic external launch", external.isEmpty())
            compose.onNodeWithText("File offerti dal sito: 0", substring = true).assertIsDisplayed()
            compose.onNodeWithText("File 1", substring = true).assertDoesNotExist()
            compose.onNodeWithText(action).performClick()
            compose.waitUntil(5_000) { external.size == 1 }
            val sent = external.single()
            assertEquals(Intent.ACTION_VIEW, sent.action)
            assertEquals(link, sent.dataString)
            assertTrue(sent.hasCategory(Intent.CATEGORY_BROWSABLE))
            assertNull(sent.component)
            assertNull(sent.getPackage())
            assertNull(sent.selector)
            assertNull(sent.extras)
            compose.onNodeWithText("Apertura Threads richiesta. Nessun file salvato.").assertIsDisplayed()
            compose.onNodeWithText("Chiudi").performClick()
            compose.onNodeWithText("Apri post Threads").assertIsDisplayed()
            compose.onNodeWithText("Scarica file offerto").assertDoesNotExist()
            assertEquals(1, external.size)
        } finally {
            instrument.removeMonitor(monitor)
            BrowserActivity.pageFixtureForTest = null
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }
}
