package com.fgm.downloaderng

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class EngineDiagnosticsTest {
    @Test fun siteNamesDoNotRerouteOrExposeUrls() {
        val samples = listOf(
            "https://youtu.be/example" to DownloadSite.YOUTUBE,
            "https://www.youtube.com/watch?v=example" to DownloadSite.YOUTUBE,
            "https://www.facebook.com/watch/?v=123" to DownloadSite.FACEBOOK,
            "https://fb.watch/example/" to DownloadSite.FACEBOOK,
            "https://x.com/author/status/123" to DownloadSite.X,
            "https://www.instagram.com/p/ABC/" to DownloadSite.INSTAGRAM,
            "https://www.youtube.com.example.test/watch" to DownloadSite.OTHER
        )
        for ((url, site) in samples) {
            assertEquals(site, downloadSite(url))
            assertEquals("bv*+ba/b", publicEngineRequest(url, File("/tmp")).getOption("-f"))
            assertTrue(publicEngineRequest(url, File("/tmp")).hasOption(
                if (site == DownloadSite.INSTAGRAM) "--yes-playlist" else "--no-playlist"))
            assertFalse(publicEngineRequest(url, File("/tmp")).hasOption("--cookies"))
        }
    }

    @Test fun youtubeOrdinaryRequestAndExplicitAccessErrorsAreSeparate() {
        val url = "https://www.youtube.com/watch?v=0123456789A"
        val request = publicEngineRequest(url, File("/tmp"))
        assertTrue(request.hasOption("--no-playlist"))
        assertTrue(request.hasOption("--restrict-filenames"))
        assertEquals("bv*+ba/b", request.getOption("-f"))
        assertEquals("mp4", request.getOption("--merge-output-format"))
        assertFalse(request.hasOption("--cookies"))
        assertFalse(request.hasOption("--cookies-from-browser"))
        assertEquals(AccountReason.AGE, accountAction(url,
            classifyEngineIssue("ERROR: Sign in to confirm your age"))?.reason)
        assertNull(accountAction(url, classifyEngineIssue("ERROR: Sign in to confirm you’re not a bot")))
        assertNull(accountAction(url, classifyEngineIssue("ERROR: DRM-protected")))
        assertNull(accountAction(url, classifyEngineIssue("ERROR: Requested format is not available")))
    }

    @Test fun classifiesAuthenticationHttpExtractionAndLocalEngineWithoutRawText() {
        fun classify(s: String) = classifyEngineIssue(s).failure
        assertEquals(EngineFailure.SITE_CHECK, classify("ERROR: Sign in to confirm you're not a bot"))
        assertEquals(EngineFailure.AGE_REQUIRED, classify("ERROR: Sign in to confirm your age"))
        assertEquals(EngineFailure.IG_EMPTY, classify("ERROR: Instagram sent an empty media response. Check if accessible without logging in."))
        assertEquals(EngineFailure.IG_AMBIGUOUS, classify("ERROR: Requested content is not available, rate-limit reached or login required."))
        val transfer = classifyEngineIssue("ERROR: unable to download video data: HTTP Error 403: https://video.example/?token=PRIVATE_TOKEN")
        assertEquals(EngineIssue(EngineFailure.TRANSFER_HTTP, 403), transfer)
        assertFalse(transfer.display(DownloadSite.YOUTUBE).contains("PRIVATE_TOKEN"))
        assertEquals(EngineFailure.SITE_HTTP, classify("ERROR: webpage HTTP Error 429"))
        assertEquals(EngineFailure.PROTECTION, classify("ERROR: This video is DRM-protected"))
        assertEquals(EngineFailure.FORMAT, classify("ERROR: Requested format is not available"))
        assertEquals(EngineFailure.JS, classify("WARNING: No supported JavaScript runtime could be found\nERROR: Requested format is not available"))
        assertEquals(EngineFailure.EXTRACTOR, classify("ERROR: [facebook] unable to extract video data"))
        assertEquals(EngineFailure.MUX, classify("ERROR: ffmpeg exited with code 1"))
        assertEquals(EngineFailure.ENGINE, classify("Cannot run program: error=13, Permission denied"))
        assertEquals(EngineFailure.UNKNOWN, classify("ERROR: https://example.test?auth=private cookie=something"))
    }

    @Test fun distinguishesInstagramNoMediaThrottleAndSilentEngineFailure() {
        val missing = "ERROR: [Instagram] There is no video in this post https://example.test/?token=PRIVATE"
        val throttle = "WARNING: You have exceeded the rate-limit for accessing posts anonymously."
        val unavailable = classifyEngineIssue(missing)
        assertEquals(EngineFailure.IG_NO_VIDEO, unavailable.failure)
        assertFalse(unavailable.display(DownloadSite.INSTAGRAM).contains("PRIVATE"))
        assertEquals(EngineFailure.IG_THROTTLED, classifyEngineIssue("$throttle\n$missing").failure)
        assertEquals(EngineFailure.IG_THROTTLED, classifyEngineIssue(throttle, processFailed = false).failure)
        assertEquals(EngineFailure.NO_ERROR_DETAILS, classifyEngineIssue(null).failure)
        assertEquals(EngineFailure.NO_FILE, classifyEngineIssue("", processFailed = false).failure)
        assertEquals(EngineFailure.NO_FILE, classifyEngineIssue("WARNING: unrelated", processFailed = false).failure)
        assertEquals(EngineFailure.IG_EMPTY, classifyEngineIssue(
            "ERROR: Instagram sent an empty media response", processFailed = false).failure)
    }

    @Test fun versionOutputCannotLeakArguments() {
        assertEquals("2026.01.01.123456", sanitizedEngineVersion("warning\n2026.01.01.123456\n"))
        assertNull(sanitizedEngineVersion("2026.01.01/path?cookie=private"))
    }
}
