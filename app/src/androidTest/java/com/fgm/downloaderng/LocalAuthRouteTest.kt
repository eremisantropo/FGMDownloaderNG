package com.fgm.downloaderng

import android.app.Instrumentation
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClear
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalAuthRouteTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun ordinaryPostUrlsReachLocalActivityForBothProviders() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val monitor = instrument.addMonitor(LocalAuthActivity::class.java.name,
            Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null), true)
        try {
            compose.onNode(hasSetTextAction()).performTextInput("https://www.instagram.com/reel/RouteCheck/")
            compose.onNodeWithText("Scarica con la sessione · Instagram").performClick()
            compose.waitUntil(5_000) { monitor.hits == 1 }
            compose.onNode(hasSetTextAction()).performTextClear()
            compose.onNode(hasSetTextAction()).performTextInput("https://x.com/owned/status/123")
            compose.onNodeWithText("Scarica con la sessione · X").performClick()
            compose.waitUntil(5_000) { monitor.hits == 2 }
        } finally { instrument.removeMonitor(monitor) }
    }
}
