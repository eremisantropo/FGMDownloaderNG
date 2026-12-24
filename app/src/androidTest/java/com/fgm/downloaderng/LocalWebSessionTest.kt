package com.fgm.downloaderng

import android.webkit.CookieManager
import androidx.webkit.CookieManagerCompat
import androidx.webkit.WebViewFeature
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
    @Test fun independentlyReadsParentAndApiScopes() {
        val page = "https://scope-session-test.invalid/"
        val api = "https://api.scope-session-test.invalid/1.1/"
        val manager = CookieManager.getInstance()
        assertTrue(WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO))
        fun set(url: String, record: String) {
            val done = CountDownLatch(1)
            instrumentation.runOnMainSync {
                manager.setCookie(url, record) { if (it) done.countDown() }
            }
            assertTrue(done.await(10, TimeUnit.SECONDS))
        }
        try {
            set(page, "shared=fixture; Domain=.scope-session-test.invalid; Path=/; Secure; HttpOnly")
            set(page, "page_only=fixture; Path=/; Secure; HttpOnly")
            set(api, "api_only=fixture; Path=/1.1/; Secure; HttpOnly")
            val pageNames = CookieManagerCompat.getCookieInfo(manager, page).map { it.substringBefore('=') }.toSet()
            val apiNames = CookieManagerCompat.getCookieInfo(manager, api).map { it.substringBefore('=') }.toSet()
            assertTrue("Shared domain cookie available for both actual URLs", "shared" in pageNames && "shared" in apiNames)
            assertTrue("Host-only cookies stay at their origin", "page_only" in pageNames && "page_only" !in apiNames)
            assertTrue("API host/path remains separate", "api_only" in apiNames && "api_only" !in pageNames)
            assertFalse(CookieManagerCompat.getCookieInfo(manager, "https://api.scope-session-test.invalid/elsewhere")
                .any { it.substringBefore('=') == "api_only" })
            assertFalse(CookieManagerCompat.getCookieInfo(manager, "https://other-session-test.invalid/")
                .any { it.substringBefore('=') == "shared" })
        } finally {
            set(page, "shared=; Domain=.scope-session-test.invalid; Path=/; Max-Age=0; Secure; HttpOnly")
            set(page, "page_only=; Path=/; Max-Age=0; Secure; HttpOnly")
            set(api, "api_only=; Path=/1.1/; Max-Age=0; Secure; HttpOnly")
            manager.flush()
        }
    }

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
