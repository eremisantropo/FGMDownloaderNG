package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class DownloadPolicyTest {
    @Test fun onlySiteOfferedDirectVideoPasses() {
        val url = "https://media.example/watch?signature=synthetic"
        assertTrue(DownloadPolicy.directOffer(url, "attachment; filename=demo.MP4", "Video/MP4; charset=binary"))
        assertFalse(DownloadPolicy.directOffer(url, "inline", "video/mp4"))
        assertFalse(DownloadPolicy.directOffer(url, "attachment", "application/vnd.apple.mpegurl"))
        assertFalse(DownloadPolicy.directOffer(url, "attachment", "text/html"))
        assertFalse(DownloadPolicy.directOffer("http://media.example/demo.mp4", "attachment", "video/mp4"))
        assertFalse(DownloadPolicy.directOffer("https://user:pass@media.example/demo.mp4", "attachment", "video/mp4"))
    }

    @Test fun canonicalPostAndAccountHosts() {
        assertEquals("https://www.instagram.com/reel/C0de-1/", DownloadPolicy.instagramPost(
            "https://www.instagram.com/reel/C0de-1/?token=synthetic")?.url)
        assertNull(DownloadPolicy.instagramPost("https://www.instagram.com/p/ABC/extra"))
        assertNull(DownloadPolicy.instagramPost("https://www.instagram.com.evil.example/p/ABC/"))
        assertNull(DownloadPolicy.accountUrl("https://someone@x.com/", false))
        assertEquals("https://x.com/author/status/123", DownloadPolicy.accountUrl("https://x.com/author/status/123", false))
        assertNull(DownloadPolicy.accountUrl("https://x.com/author/status/123", true))
    }
}
