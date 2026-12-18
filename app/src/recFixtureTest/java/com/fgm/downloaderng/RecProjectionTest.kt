package com.fgm.downloaderng

import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecProjectionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI

    @Test fun denialDoesNotStartCaptureOrPublish() {
        val before = files()
        ActivityScenario.launch(RecFixtureActivity::class.java).use { scenario ->
            scenario.onActivity { it.requestConsent() }
            // Observe the actual Android consent Activity before dismissing it through Back.
            eventually(12_000) {
                shell("dumpsys activity activities").lineSequence().any {
                    ("topResumedActivity" in it || "mResumedActivity" in it) && "MediaProjectionPermissionActivity" in it
                }
            }
            shell("input keyevent KEYCODE_BACK")
            eventually {
                var dismissed = false
                scenario.onActivity { dismissed = it.result == Activity.RESULT_CANCELED }
                dismissed
            }
            assertEquals(before, files())
        }
    }

    @Test fun consentStopAndPlayableMp4WithInternalAudio() {
        val before = files()
        var saved: Uri? = null
        try {
            withLauncherChild(RecFixtureActivity::class.java) {
                onResumed(RecFixtureActivity::class.java) { it.requestConsent() }
                selectOneApp("RecFixtureActivity")
                onResumed(RecFixtureActivity::class.java) { }
                SystemClock.sleep(4500)
                val notes = context.getSystemService(android.app.NotificationManager::class.java)
                val rec = notes.activeNotifications.single { n -> n.notification.channelId == "rec-lab" }
                rec.notification.actions.single { a -> a.title.toString() == "Ferma e salva" }.actionIntent.send()
                eventually(15_000) {
                    saved = (files() - before).singleOrNull()
                    saved != null
                }
                verify(checkNotNull(saved), context, withAudio = true)
            }
        } finally { (files() - before).forEach { context.contentResolver.delete(it, null, null) } }
    }

    @Test fun browserRecButtonConsentAndDenialAfterRecreation() {
        val before = files()
        withBrowser { scenario ->
            repeat(2) { attempt ->
                if (attempt == 1) scenario.recreate()
                tapBrowserRec(scenario)
                awaitSystemConsent()
                shell("input keyevent KEYCODE_BACK")
                awaitBrowser(scenario)
                assertFalse(RecCaptureService.isReserved())
                assertEquals(before, files())
            }
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("stream", "\nREC_BROWSER_BUTTON_CONSENT_DENIED_AND_RETURNED_TWICE\n")
            })
        }
    }

    @Test fun browserRecButtonAcceptStopAndPublishVideo() {
        val before = files()
        try {
            withBrowserPage {
                withLauncherChild(GeckoLoginActivity::class.java) {
                tapBrowserRecInLauncherTask()
                awaitSystemConsent()
                selectOneApp("GeckoLoginActivity")
                onResumed(GeckoLoginActivity::class.java) { }
                val notes = context.getSystemService(android.app.NotificationManager::class.java)
                eventually(10_000) { notes.activeNotifications.any { it.notification.channelId == "rec-lab" } }
                SystemClock.sleep(4300)
                val note = notes.activeNotifications.single { it.notification.channelId == "rec-lab" }
                note.notification.actions.single { it.title.toString() == "Ferma e salva" }.actionIntent.send()
                eventually(18_000) { (files() - before).size == 1 }
                verify((files() - before).single(), context, withAudio = false)
                }
            }
        } finally { (files() - before).forEach { context.contentResolver.delete(it, null, null) } }
    }

    private fun withBrowser(run: (ActivityScenario<GeckoLoginActivity>) -> Unit) = withBrowserPage {
        val intent = android.content.Intent(context, GeckoLoginActivity::class.java)
        ActivityScenario.launch<GeckoLoginActivity>(intent).use(run)
    }

    private fun <T : Activity> withLauncherChild(type: Class<T>, run: () -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { host ->
            host.onActivity { it.startActivity(android.content.Intent(it, type)) }
            try { run() } finally {
                instrumentation.runOnMainSync {
                    val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    androidx.test.runner.lifecycle.Stage.values().flatMap { monitor.getActivitiesInStage(it) }
                        .distinct().filter { type.isInstance(it) && !it.isFinishing }.forEach { it.finish() }
                }
            }
        }
    }

    private fun <T : Activity> onResumed(type: Class<T>, action: (T) -> Unit) {
        var activity: T? = null
        eventually(12_000) {
            instrumentation.runOnMainSync {
                val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                activity = monitor.getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .firstOrNull { type.isInstance(it) }?.let(type::cast)
            }
            activity != null
        }
        instrumentation.runOnMainSync { action(checkNotNull(activity)) }
    }

    private fun tapBrowserRecInLauncherTask() {
        eventually(18_000) {
            var ready = false
            onResumed(GeckoLoginActivity::class.java) {
                val button = it.findViewById<android.widget.Button>(R.id.browser_rec)
                if (button?.isShown == true && button.isEnabled &&
                    GeckoLoginActivity.fixtureTraceForTest == "page loaded") ready = button.performClick()
            }
            ready
        }
        onResumed(GeckoLoginActivity::class.java) {
            assertTrue("native REC dialog must be visible", it.tapFixtureRecVideoOnly())
        }
    }

    private fun withBrowserPage(run: () -> Unit) {
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val page = """<!doctype html><meta name="viewport" content="width=device-width">
            <style>body{margin:0;background:#f00;animation: colors 1s linear infinite alternate}
            @keyframes colors{to{background:#00f}}</style><p>REC owned fixture</p>""".toByteArray()
        val io = Thread {
            while (!server.isClosed) {
                try {
                    server.accept().use { socket ->
                        socket.soTimeout = 2000
                        val input = socket.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { /* drain headers */ }
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${page.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(page)
                            flush()
                        }
                    }
                } catch (_: java.io.IOException) { }
            }
        }
        try {
            io.start()
            GeckoLoginActivity.fixturePageForTest = "http://127.0.0.1:${server.localPort}/rec"
            run()
        } finally {
            GeckoLoginActivity.fixturePageForTest = null
            server.close()
            io.join(3000)
        }
    }

    private fun awaitBrowser(scenario: ActivityScenario<GeckoLoginActivity>) {
        eventually(18_000) {
            var ready = false
            if (scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED) scenario.onActivity {
                ready = it.findViewById<android.widget.Button>(R.id.browser_rec)?.isEnabled == true &&
                    GeckoLoginActivity.fixtureTraceForTest == "page loaded"
            }
            ready
        }
    }

    private fun tapBrowserRec(scenario: ActivityScenario<GeckoLoginActivity>) {
        awaitBrowser(scenario)
        scenario.onActivity {
            val button = it.findViewById<android.widget.Button>(R.id.browser_rec)
            assertTrue(button.isShown && button.performClick())
        }
        scenario.onActivity { assertTrue("native REC dialog must be visible", it.tapFixtureRecVideoOnly()) }
    }

    private fun awaitSystemConsent() {
        eventually(12_000) {
            shell("dumpsys activity activities").lineSequence().any {
                ("topResumedActivity" in it || "mResumedActivity" in it) && "MediaProjectionPermissionActivity" in it
            }
        }
    }

    private fun selectOneApp(expectedActivity: String) {
        // Explicit choice in real SystemUI, never select the entire display.
        node(8000) { system(it) && label(it) in singleAppLabels }
        val next = node(5000) { system(it) && it.viewIdResourceName == "android:id/button1" &&
            label(it) in setOf("Next", "Start", "Start now") && it.isClickable }
        assertTrue(next.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        eventually(9000) { shell("dumpsys activity activities").lineSequence().any {
            ("topResumedActivity" in it || "mResumedActivity" in it) && "MediaProjectionAppSelectorActivity" in it
        } }
        val expected = "${context.packageName}/com.fgm.downloaderng.$expectedActivity"
        assertTrue("requested fixture is not in the current Android task list",
            expected in shell("dumpsys activity activities"))
        // Android excludes the current caller task from the recent-card row.
        // Select the real app from the list; never select the test APK or display.
        fun ownApp(n: AccessibilityNodeInfo): Boolean =
            system(n) && n.text?.toString() == "FGMDownloader NG · REC Lab" &&
                n.viewIdResourceName == "android:id/text1"
        repeat(8) {
            findNode(instrumentation.uiAutomation.rootInActiveWindow, ::ownApp)?.let {
                assertTrue(clickOrParent(it))
                return
            }
            val list = node(1500) { system(it) && it.viewIdResourceName == "android:id/resolver_list" }
            assertTrue("could not scroll Android’s app selector",
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
            SystemClock.sleep(300)
        }
        fail("REC Lab was not offered by Android’s single-app picker")
    }

    private fun shell(command: String): String =
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun verify(uri: Uri, context: Context, withAudio: Boolean) {
        val fd = checkNotNull(context.contentResolver.openFileDescriptor(uri, "r"))
        fd.use {
            val size = it.statSize
            assertTrue(size in 1024..8_000_000)
            val extractor = MediaExtractor()
            val frames = MediaMetadataRetriever()
            try {
                extractor.setDataSource(it.fileDescriptor)
                val tracks = (0 until extractor.trackCount).map { n ->
                    extractor.getTrackFormat(n).getString(MediaFormat.KEY_MIME)
                }
                assertTrue("tracks: $tracks", "video/avc" in tracks)
                if (withAudio) {
                    assertTrue("tracks: $tracks", "audio/mp4a-latm" in tracks)
                    verifyTone(extractor, tracks.indexOf("audio/mp4a-latm"))
                } else assertFalse("unexpected audio: $tracks", "audio/mp4a-latm" in tracks)
                frames.setDataSource(context, uri)
                val ms = checkNotNull(frames.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
                assertTrue("duration $ms", ms in 1800..9500)
                val frame = checkNotNull(frames.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST))
                assertTrue(frame.width > 64 && frame.height > 64)
                val pixel = frame.getPixel(frame.width / 2, frame.height / 2)
                assertTrue((pixel and 0xffffff) > 0x101010)
                frame.recycle()
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("stream", "\nREC_MP4_VERIFIED bytes=$size durationMs=$ms tracks=$tracks\n")
                })
            } finally { frames.release(); extractor.release() }
        }
    }

    /** Verify decoded signal, not only AAC metadata. Sync still needs a device test. */
    private fun verifyTone(ex: MediaExtractor, index: Int) {
        ex.selectTrack(index)
        val format = ex.getTrackFormat(index)
        val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val codec = MediaCodec.createDecoderByType("audio/mp4a-latm")
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var inputEnded = false
            var lastPts = Long.MIN_VALUE
            var num = 0
            var rising = 0
            var peak = 0
            var below = false
            val info = MediaCodec.BufferInfo()
            repeat(400) {
                if (!inputEnded) {
                    val input = codec.dequeueInputBuffer(3_000)
                    if (input >= 0) {
                        val buf = checkNotNull(codec.getInputBuffer(input))
                        buf.clear()
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            val pts = ex.sampleTime
                            assertTrue("AAC timestamps out of sequence", pts >= lastPts)
                            lastPts = pts
                            codec.queueInputBuffer(input, 0, size, pts, 0)
                            ex.advance()
                        }
                    }
                }
                val output = codec.dequeueOutputBuffer(info, 3_000)
                if (output >= 0) {
                    try {
                        val pcm = checkNotNull(codec.getOutputBuffer(output)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        pcm.position(info.offset)
                        pcm.limit(info.offset + info.size)
                        while (pcm.remaining() >= 2) {
                            val sample = pcm.short.toInt()
                            peak = maxOf(peak, kotlin.math.abs(sample))
                            if (sample < -500) below = true
                            if (sample > 500 && below) { rising++; below = false }
                            num++
                        }
                        if (num >= rate * 2) {
                            val hz = rising.toDouble() * rate / num
                            assertTrue("recorded tone: peak=$peak, hz=$hz", peak > 1000 && hz in 330.0..520.0)
                            return
                        }
                    } finally { codec.releaseOutputBuffer(output, false) }
                }
            }
            fail("Insufficient decoded audio for the tone check")
        } finally { runCatching { codec.stop() }; codec.release() }
    }

    private fun files(): Set<Uri> = buildSet {
        context.contentResolver.query(downloads, arrayOf("_id"), "_display_name LIKE ?",
            arrayOf("X_REC_%"), null)?.use { c ->
            while (c.moveToNext()) add(ContentUris.withAppendedId(downloads, c.getLong(0)))
        }
    }
    private val singleAppLabels = setOf("A single app", "Share one app", "One app")
    private fun system(n: AccessibilityNodeInfo) = n.packageName == "com.android.systemui"
    private fun label(n: AccessibilityNodeInfo) = n.text?.toString() ?: n.contentDescription?.toString().orEmpty()
    private fun clickOrParent(n: AccessibilityNodeInfo): Boolean =
        if (n.isClickable) n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        else n.parent?.let(::clickOrParent) ?: false

    private fun findNode(n: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        n ?: return null
        if (match(n)) return n
        for (i in 0 until n.childCount) findNode(n.getChild(i), match)?.let { return it }
        return null
    }

    private fun node(ms: Long, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        var result: AccessibilityNodeInfo? = null
        try {
            eventually(ms) { result = findNode(instrumentation.uiAutomation.rootInActiveWindow, match); result != null }
        } catch (failure: AssertionError) {
            fun printTree(n: AccessibilityNodeInfo?) {
                n ?: return
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("stream", "\nREC_TEST_UI ${n.packageName} ${n.viewIdResourceName} title=${n.text} desc=${n.contentDescription} click=${n.isClickable}\n")
                })
                for (i in 0 until n.childCount) printTree(n.getChild(i))
            }
            printTree(instrumentation.uiAutomation.rootInActiveWindow)
            throw failure
        }
        return checkNotNull(result)
    }

    private fun eventually(ms: Long = 6000, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) {
            if (done()) return
            SystemClock.sleep(150)
        }
        assertTrue("Required Android state did not appear", done())
    }
}
