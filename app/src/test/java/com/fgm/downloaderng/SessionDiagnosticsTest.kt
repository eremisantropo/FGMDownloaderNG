package com.fgm.downloaderng

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class SessionDiagnosticsTest {
    @Test fun anHttpCodeAloneDoesNotProveARestrictionOrAnExpiredSession() {
        assertEquals(LabHttpEvidence.UNAUTHENTICATED, labHttpEvidence(401))
        assertEquals(LabHttpEvidence.SERVER_REFUSED, labHttpEvidence(403))
        assertEquals(LabHttpEvidence.OTHER, labHttpEvidence(410))
        assertEquals(LabHttpEvidence.SESSION_EXPIRED, labHttpEvidence(401, contentType = "application/json",
            errorBody = """{"error":"session_expired"}"""))
        assertEquals(LabHttpEvidence.MEDIA_URL_EXPIRED, labHttpEvidence(403, contentType = "application/xml",
            errorBody = "<Error><Code>RequestExpired</Code></Error>"))
        assertEquals(LabHttpEvidence.SERVER_REFUSED, labHttpEvidence(403, contentType = "text/html",
            errorBody = "<div>session expired</div>"))
        assertEquals(LabHttpEvidence.UNAUTHENTICATED, labHttpEvidence(302, redirectsToLogin = true))
        assertTrue(isLoginRedirect(URI("https://x.com/"), "/i/flow/login"))
        assertFalse(isLoginRedirect(URI("https://x.com/"), "https://outside.example/login"))
    }

    @Test fun handsTheOrdinaryPostToTheBrowserButDoesNotFollowDeniedMediaUrls() {
        val x = "https://x.com/author/status/123?s=20"
        val ig = "https://www.instagram.com/reel/ABC/?igsh=opaque"
        assertEquals(BrowserFallback(1L, "https://x.com/author/status/123", false),
            browserFallback(x, EngineIssue(EngineFailure.AUTH), 1L))
        assertEquals(BrowserFallback(2L, "https://www.instagram.com/reel/ABC/", true),
            browserFallback(ig, EngineIssue(EngineFailure.IG_EMPTY), 2L))
        assertNull(browserFallback("https://video.twimg.com/own/movie.mp4", EngineIssue(EngineFailure.TRANSFER_HTTP, 403), 1L))
        assertNull(browserFallback("https://www.instagram.com/p/ABC/", EngineIssue(EngineFailure.AUTH), 1L))
        assertNull(browserFallback(x, EngineIssue(EngineFailure.PROTECTION), 1L))
        assertNull(browserFallback(x, EngineIssue(EngineFailure.SITE_HTTP, 429), 1L))
    }

    @Test fun drmInAPlaylistIsNotConfusedWithClearHlsOrAnOrdinaryCipher() {
        val sample = "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\"\n#EXTINF:4,\npart.ts\n#EXT-X-ENDLIST"
        assertEquals(XHlsReport.DRM, inspectXHls(sample.byteInputStream()))
        val aes = sample.replace("SAMPLE-AES,KEYFORMAT=\"com.apple.streamingkeydelivery\"", "AES-128,URI=\"key\"")
        assertEquals(XHlsReport.ENCRYPTED, inspectXHls(aes.byteInputStream()))
    }
}
