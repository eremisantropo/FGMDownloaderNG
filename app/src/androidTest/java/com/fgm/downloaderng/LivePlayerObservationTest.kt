package com.fgm.downloaderng

import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real public URLs, no injected responses, no login, no attempt to fetch media. */
@RunWith(AndroidJUnit4::class)
class LivePlayerObservationTest {
    @Test fun exactInstagramReel() =
        observe("https://www.instagram.com/reel/DgzWD3VSMeY/", true, "Instagram")

    // This 2021 post is a navigation canary, not an eligible native-download example.
    @Test fun publicXControl() =
        observe("https://x.com/BrooklynNets/status/1349794411333394432", false, "X")

    private fun observe(url: String, instagram: Boolean, label: String) {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val previous = DownloadService.state.value.logs.size
        val scenario = ActivityScenario.launch<GeckoLoginActivity>(
            Intent(instrument.targetContext, GeckoLoginActivity::class.java)
                .putExtra("instagram", instagram).putExtra("url", url)
        )
        try {
            // Emit the observation while the Activity is still attached. A cleanup
            // timeout is a separate failure and must not swallow this evidence.
            SystemClock.sleep(25_000)
            val trace = DownloadService.state.value.logs.drop(previous)
                .filter { it.startsWith("$label · browser:") }
            instrument.sendStatus(0, android.os.Bundle().apply {
                putString("stream", trace.joinToString(separator = "\n", prefix = "\n", postfix = "\n"))
            })
            assertTrue("The real Gecko route did not start", trace.any { it.endsWith("Post richiesto nel browser") })
        } finally {
            instrument.runOnMainSync {
                val monitor = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                androidx.test.runner.lifecycle.Stage.values().flatMap { monitor.getActivitiesInStage(it) }
                    .distinct().filterIsInstance<GeckoLoginActivity>()
                    .filterNot { it.isFinishing || it.isDestroyed }.forEach { it.finish() }
            }
            scenario.close()
        }
    }
}
