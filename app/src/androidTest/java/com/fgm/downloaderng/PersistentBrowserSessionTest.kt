package com.fgm.downloaderng

import android.content.ContentUris
import android.content.Intent
import android.provider.MediaStore
import android.util.Base64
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
        verifySaved("/account")
    }

    @Test fun phaseThreeTestsInlineMp4Transfer() {
        verifySaved("/inline")
    }

    @Test fun phaseFourTestsCrossOriginMp4Transfer() {
        verifySaved("/cdn")
    }

    @Test fun phaseFiveTestsCrossOriginClearHlsTransfer() {
        verifySaved("/cdn-hls")
    }

    @Test fun phaseSixDirectAttachmentAfterExplicitDownload() {
        verifySaved("/account", direct = true)
    }

    private fun verifySaved(path: String, direct: Boolean = false) {
        val root = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        fun files(): Set<Long> = buildSet {
            app.contentResolver.query(root, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME} LIKE ?",
                arrayOf("X_%.mp4"), null)?.use { while (it.moveToNext()) add(it.getLong(0)) }
        }
        val before = files()
        fixture(path, direct).use { activity ->
            assertTrue("Fixture page failed", eventually(20_000) { GeckoLoginActivity.fixtureTraceForTest !in setOf("", "loading", "page failed") })
            // The attachment is opened explicitly; the controlled inline page transfers its own playable bytes.
            if (path == "/account") activity.onActivity { it.requestFixtureFileForTest() }
            if (direct) {
                assertTrue("Expected a browser attachment without a second prompt",
                    eventually(20_000) { GeckoLoginActivity.fixtureTraceForTest == "requested attachment saving" })
            } else {
                val clicked = eventually(20_000) {
                    var confirmed = false
                    activity.onActivity { confirmed = it.confirmFixtureFileForTest() }
                    confirmed
                }
                assertTrue("The real Gecko delegate must display save; stage=${GeckoLoginActivity.fixtureTraceForTest}", clicked)
            }
            assertTrue("The browser-provided body must be published", eventually(20_000) { (files() - before).size == 1 })
            val uri = ContentUris.withAppendedId(root, (files() - before).single())
            val expected = listOf("init.mp4", "index0.m4s", "index1.m4s").map {
                Base64.decode(instrumentation.context.assets.open("xhls/$it.b64").bufferedReader().use { r -> r.readText() }, Base64.DEFAULT)
            }.fold(byteArrayOf(), ByteArray::plus)
            try {
                val actual = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                assertEquals("Saved file size", expected.size, actual.size)
                assertArrayEquals(expected, actual)
                val media = android.media.MediaExtractor()
                try {
                    media.setDataSource(app, uri, null)
                    assertTrue((0 until media.trackCount).any {
                        media.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    })
                } finally { media.release() }
                val player = android.media.MediaMetadataRetriever()
                try {
                    player.setDataSource(app, uri)
                    val frame = player.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    assertNotNull("A frame must be decodable from the published file", frame)
                    assertTrue(frame!!.width > 0 && frame.height > 0)
                    frame.recycle()
                } finally { player.release() }
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("stream", "\nFGM saved ${actual.size} verified bytes and decoded a frame\n")
                })
            } finally { app.contentResolver.delete(uri, null, null) }
        }
        instrumentation.sendStatus(0, android.os.Bundle().apply {
            putString("stream", "\nFGM persistence second PID: ${android.os.Process.myPid()}\n")
        })
    }

    private fun fixture(path: String, direct: Boolean = false): ActivityScenario<GeckoLoginActivity> {
        GeckoLoginActivity.fixturePageForTest = "http://127.0.0.1:8765$path"
        val intent = Intent(app, GeckoLoginActivity::class.java)
        if (direct) intent.putExtra("browserEntry", "retry")
        return ActivityScenario.launch(intent)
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
