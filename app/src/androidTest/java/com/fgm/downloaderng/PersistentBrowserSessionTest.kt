package com.fgm.downloaderng

import android.content.ContentUris
import android.content.Intent
import android.provider.MediaStore
import android.util.Base64
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Gecko navigation/delegate and MediaStore. CI runs both methods in different app processes. */
@RunWith(AndroidJUnit4::class)
class PersistentBrowserSessionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext

    @Test fun phaseOneSignsInToSyntheticSite() {
        fixture("/signin").use {
            // HTTP's Set-Cookie is delivered by Gecko. No application or instrumentation reads the cookie DB.
            assertTrue(eventually(15_000) { GeckoLoginActivity.fixtureTraceForTest == "page loaded" })
            Thread.sleep(7_000)
        }
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "\nFGM persistence first PID: ${android.os.Process.myPid()}\n")
        })
    }

    @Test fun phaseTwoSavesAfterRestartWithoutSignIn() {
        val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        fun files(): Set<Long> = buildSet {
            app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("X_%.mp4"), null)?.use { while (it.moveToNext()) add(it.getLong(0)) }
        }
        val before = files()
        fixture("/account").use { activity ->
            assertTrue("Fixture account page failed", eventually(20_000) { GeckoLoginActivity.fixtureTraceForTest == "page loaded" })
            // Tap a normal, centered webpage link with a real touch event; no scripted auto-download.
            var x = 0f
            var y = 0f
            activity.onActivity { view ->
                val container = view.findViewById<android.view.ViewGroup>(android.R.id.content)
                val layout = container.getChildAt(0) as android.view.ViewGroup
                val gecko = layout.getChildAt(layout.childCount - 1)
                val where = IntArray(2)
                gecko.getLocationOnScreen(where)
                x = where[0] + gecko.width / 2f
                y = where[1] + gecko.height / 2f
            }
            val down = android.os.SystemClock.uptimeMillis()
            android.view.MotionEvent.obtain(down, down, android.view.MotionEvent.ACTION_DOWN, x, y, 0).also {
                instrumentation.uiAutomation.injectInputEvent(it, true); it.recycle()
            }
            android.view.MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), android.view.MotionEvent.ACTION_UP, x, y, 0).also {
                instrumentation.uiAutomation.injectInputEvent(it, true); it.recycle()
            }
            val clicked = eventually(20_000) {
                val tree = instrumentation.uiAutomation.rootInActiveWindow ?: return@eventually false
                fun tap(node: AccessibilityNodeInfo): Boolean {
                    if (node.text?.toString() == "Salva" && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    for (i in 0 until node.childCount) { if (node.getChild(i)?.let(::tap) == true) return true }
                    return false
                }
                tap(tree)
            }
            assertTrue("The real Gecko delegate must display save; stage=${GeckoLoginActivity.fixtureTraceForTest}", clicked)
            assertTrue("The browser-provided body must be published", eventually(20_000) { (files() - before).size == 1 })
            val uri = ContentUris.withAppendedId(root, (files() - before).single())
            val expected = listOf("init.mp4", "index0.m4s", "index1.m4s").map {
                Base64.decode(instrumentation.context.assets.open("xhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
            }.fold(byteArrayOf(), ByteArray::plus)
            try {
                assertArrayEquals(expected, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                val media = android.media.MediaExtractor()
                try {
                    media.setDataSource(app, uri, null)
                    assertTrue((0 until media.trackCount).any {
                        media.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    })
                } finally { media.release() }
            } finally { app.contentResolver.delete(uri, null, null) }
        }
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "\nFGM persistence second PID: ${android.os.Process.myPid()}\n")
        })
    }

    private fun fixture(path: String): ActivityScenario<GeckoLoginActivity> {
        GeckoLoginActivity.fixturePageForTest = "http://127.0.0.1:8765$path"
        return ActivityScenario.launch(Intent(app, GeckoLoginActivity::class.java))
    }
    private fun eventually(ms: Long, check: () -> Boolean): Boolean {
        val end = android.os.SystemClock.elapsedRealtime() + ms
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (check()) return true
            Thread.sleep(250)
        }
        return false
    }
}
