package com.fgm.downloaderng

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only probes on public fixtures. Remote refusals are reported, not bypassed or treated as regressions. */
@RunWith(AndroidJUnit4::class)
class PublicSiteProbeTest {
    @Test fun recordsWhatThePackagedEngineCanReadFromPublicPages() {
        val samples = listOf(
            "https://www.youtube.com/watch?v=jNQXAC9IVRw",
            "https://www.facebook.com/gov.sg/videos/10154383743583686/",
            "https://twitter.com/BrooklynNets/status/1349794411333394432"
        )
        samples.forEachIndexed { index, url ->
            val site = downloadSite(url)
            val request = YoutubeDLRequest(url)
                .addOption("--ignore-config")
                .addOption("--simulate")
                .addOption("--no-playlist")
                .addOption("--socket-timeout", 8)
                .addOption("--retries", 0)
                .addOption("--extractor-retries", 0)
                .addOption("-f", "bv*+ba/b")
                .addOption("--print", "%(extractor)s")
            val result = try {
                val response = YoutubeDL.getInstance().execute(request, "fgm-public-probe-$index")
                if (response.out.lineSequence().any { it.trim().matches(Regex("[A-Za-z0-9:_-]+")) })
                    "metadati e formato rilevati; nessun file scaricato"
                else EngineIssue(EngineFailure.EXTRACTOR).display(site)
            } catch (e: Exception) {
                classifyEngineIssue(e.message).display(site)
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
                putString("stream", "\nFGM public ${site.display}: $result\n")
            })
        }
    }
}
