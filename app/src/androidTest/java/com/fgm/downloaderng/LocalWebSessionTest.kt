package com.fgm.downloaderng

import android.webkit.CookieManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Only synthetic cookies on reserved .invalid origins. No credentials or network. */
@RunWith(AndroidJUnit4::class)
class LocalWebSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixture = "https://local-session-test.invalid/"
    @Test fun saveSyntheticSession() {
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            CookieManager.getInstance().setCookie(fixture, "fixture=retained; Max-Age=3600; Path=/; Secure; HttpOnly") {
                if (it) done.countDown()
            }
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        CookieManager.getInstance().flush()
    }

    @Test fun checkAfterRestart() {
        val manager = CookieManager.getInstance()
        assertTrue(manager.getCookie(fixture).orEmpty().contains("fixture=retained"))
        assertFalse(manager.getCookie("https://other-session-test.invalid/").orEmpty().contains("fixture=retained"))
        manager.setCookie(fixture, "fixture=; Max-Age=0; Path=/; Secure; HttpOnly")
        manager.flush()
    }
}
