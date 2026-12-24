package com.fgm.downloaderng

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** Real Home UI/service; only the 401 and the Activity boundary are controlled. */
@RunWith(AndroidJUnit4::class)
class AuthenticatedRouteFromLinkTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun returnWithoutDownloadKeepsOrdinaryRetryAndSeparateBrowserChoice() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = instrument.addMonitor(
            GeckoLoginActivity::class.java.name,
            Instrumentation.ActivityResult(Activity.RESULT_OK,
                Intent().putExtra(BROWSER_TRANSFER_OUTCOME, BrowserTransferOutcome.NO_OFFER.name)),
            true
        )
        val anonymous = AtomicInteger()
        val link = "https://www.instagram.com/reel/RouteCheck/"
        DownloadService.instagramConnectionForTest = { raw ->
            assertEquals(link, raw)
            anonymous.incrementAndGet()
            object : HttpURLConnection(URL(raw)) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getResponseCode() = 401
            }
        }
        try {
            compose.onNode(hasSetTextAction()).performTextInput(link + "?knvt=fixture")
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                val state = DownloadService.state.value
                !state.running && state.accountAction?.provider == AccountProvider.INSTAGRAM
            }
            assertEquals(1, anonymous.get())
            // The combined lab uses one local-auth action; the old Gecko route remains in the toolbar.
            if (instrument.targetContext.packageName.endsWith(".localauthlabx"))
                compose.onNodeWithContentDescription("Apri browser").performClick()
            else compose.onNodeWithText("Accedi su Instagram").performClick()
            compose.waitUntil(5_000) { monitor.hits == 1 }
            compose.onNodeWithContentDescription("Apri browser").performClick()
            compose.waitUntil(5_000) { monitor.hits == 2 }
            compose.onNodeWithContentDescription("Account").performClick()
            compose.onNodeWithText("Accedi a Instagram · Firefox").performClick()
            compose.waitUntil(5_000) { monitor.hits == 3 }
            compose.onNodeWithText(BrowserTransferOutcome.NO_OFFER.message).assertIsDisplayed()
            compose.onNodeWithText("Scarica").assertIsEnabled()
            assertEquals(3, monitor.hits)
            assertEquals(1, anonymous.get())
            // The browser is retried only through the explicit session action.
            if (instrument.targetContext.packageName.endsWith(".localauthlabx"))
                compose.onNodeWithContentDescription("Apri browser").performClick()
            else compose.onNodeWithText("Scarica con la sessione").performClick()
            compose.waitUntil(5_000) { monitor.hits == 4 }
            compose.onNodeWithText(BrowserTransferOutcome.NO_OFFER.message).assertIsDisplayed()
            // The main button can retry the same ordinary download without reopening the browser.
            compose.onNodeWithText("Scarica").performClick()
            compose.waitUntil(20_000) {
                anonymous.get() == 2 && !DownloadService.state.value.running
            }
            assertEquals(4, monitor.hits)
            val latest = "Instagram · browser: ultimo evento di prova"
            compose.runOnIdle {
                val state = DownloadService.state
                state.value = state.value.copy(logs = List(35) { "Attività precedente $it" } + latest)
            }
            compose.onNodeWithText(latest).assertIsDisplayed()
        } finally {
            instrument.removeMonitor(monitor)
            DownloadService.instagramConnectionForTest = null
            compose.runOnIdle { DownloadService.state.value = DownloadUiState() }
        }
    }
}
