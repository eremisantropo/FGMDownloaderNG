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
    @Test fun plansOnlyFiniteClearMediaAndNeverCrossesTheManifestOrigin() {
        fun plan(lines: String) = planXHls(readXHls(lines.byteInputStream()),
            "https://video.twimg.com/lab/index.m3u8?manifestSignature=synthetic")
        val vod = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4,\nseg.m4s\n#EXT-X-ENDLIST"
        val accepted = plan(vod) as XHlsPlanning.Accepted
        assertEquals("mp4", accepted.plan.extension)
        assertEquals("https://video.twimg.com/lab/seg.m4s", accepted.plan.segments.single().toString())
        assertEquals("https://video.twimg.com/lab/init.mp4", accepted.plan.init.toString())
        assertEquals(XHlsPlanIssue.ORIGIN, (plan(vod.replace("seg.m4s", "https://outside.test/seg.m4s")) as XHlsPlanning.Rejected).issue)
        assertEquals(XHlsPlanIssue.LAYOUT, (plan(vod.replace("#EXTINF", "#EXT-X-BYTERANGE:10@0\n#EXTINF")) as XHlsPlanning.Rejected).issue)
        assertEquals(XHlsPlanIssue.LAYOUT, (plan(vod.replace("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF")) as XHlsPlanning.Rejected).issue)
    }
    @Test fun instagramReelSharesDetectionButCannotFetchAcrossItsOrigin() {
        val reel = DownloadPolicy.instagramPost("https://www.instagram.com/reel/ABC/")!!
        val url = "https://s.cdninstagram.com/lab/test.m3u8"
        assertEquals(XPageSignal.LOGIN, instagramLabPage("https://www.instagram.com/accounts/login/", reel))
        assertEquals(XLabResponse.HLS, classifyInstagramReelResponse(reel, reel, url, 200, hls))
        assertEquals(XLabResponse.NO_ATTACHMENT, classifyInstagramReelResponse(reel, reel, url, 200, hls - "Content-Disposition"))
        assertEquals(XLabResponse.DENIED, classifyInstagramReelResponse(reel, reel, url, 403, hls))
        val playlist = "#EXTM3U\n#EXTINF:4,\npart.ts\n#EXT-X-ENDLIST"
        assertTrue(planXHls(readXHls(playlist.byteInputStream()), url, LabMediaOrigin.INSTAGRAM) is XHlsPlanning.Accepted)
        val outside = playlist.replace("part.ts", "https://other.example/part.ts")
        val rejected = planXHls(readXHls(outside.byteInputStream()), url, LabMediaOrigin.INSTAGRAM) as XHlsPlanning.Rejected
        assertEquals(XHlsPlanIssue.ORIGIN, rejected.issue)
    }
    @Test fun anExplicitMediaUrlDoesNotDependOnAContentDisposition() {
        val x = directLabMediaUrl("https://video.twimg.com/own/movie.mp4?sig=opaque", LabMediaOrigin.X)!!
        assertNotNull(directLabVideo(x, LabMediaOrigin.X, mapOf("Content-Type" to "video/mp4")))
        assertNull(directLabVideo(x, LabMediaOrigin.X, mapOf("Content-Type" to "text/html")))
        assertNull(directLabVideo(x, LabMediaOrigin.INSTAGRAM, mapOf("Content-Type" to "video/mp4")))
        assertNull(directLabMediaUrl("https://video.twimg.com/own/?fake=movie.mp4", LabMediaOrigin.X))
        assertNull(directLabMediaUrl("https://user@video.twimg.com/own/movie.mp4", LabMediaOrigin.X))
        assertNull(directLabMediaUrl("https://video.twimg.com.evil.example/own/movie.mp4", LabMediaOrigin.X))
        assertNotNull(directLabMediaUrl("https://s.cdninstagram.com/own/index.m3u8", LabMediaOrigin.INSTAGRAM))
    }
    @Test fun geckoExternalDeliveryDoesNotRequireAnAttachmentHeader() {
        val headers = mapOf("Content-Type" to "video/mp4")
        assertEquals(XLabResponse.NO_ATTACHMENT, classifyXResponse(post, post, origin, 200, headers))
        assertEquals(XLabResponse.MP4, classifyXResponse(post, post, origin, 200, headers, browserDelivery = true))
        assertEquals(XLabResponse.DENIED, classifyXResponse(post, post, origin, 403, headers, browserDelivery = true))
        val reel = DownloadPolicy.instagramPost("https://www.instagram.com/reel/ABC/")!!
        val reelCdn = "https://s.cdninstagram.com/movie.mp4"
        assertEquals(XLabResponse.MP4,
            classifyInstagramReelResponse(reel, reel, reelCdn, 200, headers, browserDelivery = true))
        assertEquals(XLabResponse.OTHER_FORMAT,
            classifyInstagramReelResponse(reel, reel, reelCdn, 200, headers + ("Content-Range" to "bytes 0-5/6"), browserDelivery = true))
    }
}
