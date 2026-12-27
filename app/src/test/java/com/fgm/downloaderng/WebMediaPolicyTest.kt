package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class WebMediaPolicyTest {
    private val page = "https://fixture.invalid/media/page"
    @Test fun recognizesOnlyExplicitOffersAndExactHttpsOrigin() {
        assertNotNull(WebMediaPolicy.attachment("https://cdn.invalid/file.webm", "attachment; filename=file.webm", "video/webm"))
        assertNotNull(WebMediaPolicy.attachment("https://cdn.invalid/image.png", "attachment", "application/octet-stream"))
        assertNull(WebMediaPolicy.attachment("https://cdn.invalid/system", "inline", "video/mp4"))
        assertNull(WebMediaPolicy.attachment("https://cdn.invalid/page?fake=.mp4", "attachment", "application/octet-stream"))
        assertNotNull(WebMediaPolicy.declared(page, "https://fixture.invalid/video.mp4?token=redacted", "video/mp4"))
        assertNotNull(WebMediaPolicy.declared(page, "https://fixture.invalid/file.mpd", "application/dash+xml"))
        assertNull(WebMediaPolicy.declared(page, "https://fixture.invalid.evil/test.mp4", null))
        assertNull(WebMediaPolicy.declared(page, "https://fixture.invalid/test.mp4#fragment", null))
        assertNull(WebMediaPolicy.declared(page, "http://fixture.invalid/test.mp4", null))
        assertNull(WebMediaPolicy.declared(page, "https://fixture.invalid/page?file=video.mp4", null))
    }

    @Test fun opaqueOfferRequiresExplicitMediaTypeAndGenericSameOrigin() {
        val opaque = "https://fixture.invalid/media/attachment?id=42"
        assertNotNull(WebMediaPolicy.declared(page, opaque, "video/mp4"))
        assertNotNull(WebMediaPolicy.declared(page, opaque, "application/vnd.apple.mpegurl"))
        assertNull(WebMediaPolicy.declared(page, opaque, null))
        assertNull(WebMediaPolicy.declared(page, opaque, "text/html"))
        assertNull(WebMediaPolicy.declared(page, "https://other.invalid/media/attachment", "video/mp4"))
        assertNull(WebMediaPolicy.declared("https://www.threads.com/@fixture/post/1",
            "https://www.threads.com/attachment?id=42", "video/mp4"))
    }

    @Test fun validatesEntireHlsManifestBeforeAnySegments() {
        val url = "https://fixture.invalid/media/index.m3u8"
        val clear = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-PLAYLIST-TYPE:VOD
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:1.0,
            s0.m4s
            #EXTINF:1.0,
            s1.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val plan = WebMediaPolicy.hls(url, clear)!!
        assertEquals("https://fixture.invalid/media/init.mp4", plan.initialization)
        assertEquals(2_000_000L, plan.declaredDurationUs)
        assertEquals(listOf("https://fixture.invalid/media/s0.m4s", "https://fixture.invalid/media/s1.m4s"), plan.segments)
        assertNull(WebMediaPolicy.hls(url, clear.replace("#EXTINF:1.0,", "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:1.0,")))
        assertNull(WebMediaPolicy.hls(url, clear.replace("s1.m4s","https://evil.invalid/s1.m4s")))
        assertNull(WebMediaPolicy.hls(url, clear.replace("#EXT-X-ENDLIST","")))
        assertNull(WebMediaPolicy.hls(url, clear.replace("s0.m4s","#EXT-X-BYTERANGE:10@0\ns0.m4s")))
        assertNull(WebMediaPolicy.hls(url, clear.replace("s0.m4s","missing.m4s\nother.m4s")))
        assertNull(WebMediaPolicy.hls(url, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000\nchild.m3u8\n#EXT-X-ENDLIST"))
    }

    @Test fun dashOnlyAcceptsStaticClearSingleRepresentationSegmentList() {
        val url = "https://fixture.invalid/media/index.mpd"
        val xml = """<MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static" mediaPresentationDuration="PT2S"><Period><AdaptationSet mimeType="video/mp4"><Representation id="v">
            <SegmentList><Initialization sourceURL="init.mp4"/><SegmentURL media="a.m4s"/><SegmentURL media="b.m4s"/></SegmentList>
            </Representation></AdaptationSet></Period></MPD>"""
        assertEquals(listOf("https://fixture.invalid/media/a.m4s", "https://fixture.invalid/media/b.m4s"), WebMediaPolicy.dash(url, xml)?.segments)
        assertEquals(2_000_000L, WebMediaPolicy.dash(url, xml)?.declaredDurationUs)
        assertNull(WebMediaPolicy.dash(url, xml.replace("<Representation", "<ContentProtection schemeIdUri=\"drm\"/><Representation")))
        assertNull(WebMediaPolicy.dash(url, xml.replace("type=\"static\"", "type=\"dynamic\"")))
        assertNull(WebMediaPolicy.dash(url, xml.replace("media=\"a.m4s\"", "media=\"https://evil.invalid/a.m4s\"")))
        assertNull(WebMediaPolicy.dash(url, xml.replace("sourceURL=", "range=\"0-10\" sourceURL=")))
        assertNull(WebMediaPolicy.dash(url, "<!DOCTYPE MPD [<!ENTITY x SYSTEM \"https://evil.invalid/secret\">]>" + xml))
    }

    @Test fun genericBrowserFallbackDoesNotRetryDenialsOrNamedPlatforms() {
        val generic = "https://fixture.invalid/fallback/page"
        assertEquals(generic, genericBrowserFallback(generic, EngineIssue(EngineFailure.SITE_HTTP, 403)))
        assertEquals(generic, genericBrowserFallback(generic, EngineIssue(EngineFailure.UNSUPPORTED)))
        for (issue in listOf(EngineIssue(EngineFailure.PROTECTION), EngineIssue(EngineFailure.AGE_REQUIRED),
            EngineIssue(EngineFailure.AUTH, 401), EngineIssue(EngineFailure.SITE_CHECK),
            EngineIssue(EngineFailure.SITE_HTTP, 429), EngineIssue(EngineFailure.STORAGE))) {
            assertNull(genericBrowserFallback(generic, issue))
        }
        for (url in listOf("https://www.instagram.com/reel/Test/", "https://x.com/user/status/123",
            "https://youtu.be/0123456789A", "https://www.facebook.com/watch/?v=123",
            "https://www.threads.com/share/Test")) {
            assertNull(genericBrowserFallback(url, EngineIssue(EngineFailure.SITE_HTTP, 403)))
        }
    }

    @Test fun canonicalThreadsRoutingIsolatedFromOtherPlatforms() {
        assertTrue(ThreadsPolicy.isThreads("https://threads.net/@abc/post/Test"))
        assertTrue(ThreadsPolicy.isThreads("https://www.threads.com/share/Test/?xmt=abc"))
        assertFalse(ThreadsPolicy.isThreads("https://threads.com.evil.invalid/@abc/post/Test"))
        assertNull(ThreadsPolicy.target("https://www.threads.com/@abc"))
        assertEquals("Test", ThreadsPolicy.target("https://threads.net/@Abc/post/Test?xmt=abc")?.code)
        assertEquals("https://threads.net/@Abc/post/Test", ThreadsPolicy.target("https://threads.net/@Abc/post/Test?xmt=abc")?.url)
        assertEquals(DownloadSite.THREADS, downloadSite("https://www.threads.com/@abc/post/Test"))
        assertEquals(DownloadSite.INSTAGRAM, downloadSite("https://www.instagram.com/reel/Test/"))
        assertEquals(DownloadSite.YOUTUBE, downloadSite("https://youtu.be/0123456789A"))
    }
}
