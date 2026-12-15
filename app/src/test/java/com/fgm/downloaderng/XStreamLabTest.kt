package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class XStreamLabTest {
    private val post = xPost("https://x.com/user/status/123")!!
    private val origin = "https://video.twimg.com/test?fake=private"
    private val hls = mapOf("Content-Disposition" to "attachment; filename=test.m3u8",
        "Content-Type" to "application/vnd.apple.mpegurl")

    @Test fun distinguishesLoginViewingContextAndOtherPosts() {
        assertEquals(XPageSignal.LOGIN, xPageSignal("https://x.com/i/flow/login", post))
        assertEquals(XPageSignal.REQUESTED_POST, xPageSignal("https://x.com/user/status/123", post))
        assertEquals(XPageSignal.OTHER_X_PAGE, xPageSignal("https://x.com/user/status/124", post))
        assertEquals(XPageSignal.OTHER, xPageSignal("https://example.test/x.com/i/flow/login", post))
    }

    @Test fun classifiesAuthorizedFileSeparatelyFromPlaybackAndHttpDenial() {
        assertEquals(XLabResponse.HLS, classifyXResponse(post, post, origin, 200, hls))
        assertEquals(XLabResponse.MP4, classifyXResponse(post, post, origin, 200, hls + ("Content-Type" to "video/mp4")))
        assertEquals(XLabResponse.NO_ATTACHMENT, classifyXResponse(post, post, origin, 200, hls - "Content-Disposition"))
        assertEquals(XLabResponse.DENIED, classifyXResponse(post, post, origin, 403, hls))
        assertEquals(XLabResponse.OTHER_POST, classifyXResponse(post, null, origin, 200, hls))
        assertEquals(XLabResponse.OTHER_ORIGIN, classifyXResponse(post, post, "https://video.twimg.com.example.test/trailer", 200, hls))
    }

    @Test fun inspectsOnlyTheGivenHlsBytesAndDetectsKeysIncompleteAndOversizedManifest() {
        fun parse(s: String) = inspectXHls(s.toByteArray().inputStream())
        val vod = "#EXTM3U\n#EXTINF:4,\nsegment.ts\n#EXT-X-ENDLIST"
        assertEquals(XHlsReport.VOD, parse(vod))
        assertEquals(XHlsReport.MASTER, parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nvariant.m3u8"))
        assertEquals(XHlsReport.UNFINISHED, parse(vod.substringBefore("#EXT-X-ENDLIST")))
        assertEquals(XHlsReport.ENCRYPTED, parse("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n" + vod.substringAfter('\n')))
        assertEquals(XHlsReport.INVALID, parse("<html>login</html>"))
        assertEquals(XHlsReport.TOO_LARGE, inspectXHls(vod.toByteArray().inputStream(), 8))
    }
}
