package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class DeclaredVideoOfferTest {
    private val page = "https://x.com/example/status/123"
    private val file = "https://x.com/attachment/authorized.mp4"
    @Test fun siteDeclaredHttpsFileOnRequestedPost() {
        assertEquals(file, declaredVideoOffer(AccountProvider.X, page, page, page, file))
        val reel = "https://www.instagram.com/reel/Example/"
        val media = "https://www.instagram.com/file/authorized.webm"
        assertEquals(media, declaredVideoOffer(AccountProvider.INSTAGRAM, reel, reel, reel, media))
    }
    @Test fun rejectsOtherPostsAndMediaOrigins() {
        val other = "https://x.com/example/status/124"
        assertNull(declaredVideoOffer(AccountProvider.X, page, page, other, file))
        assertNull(declaredVideoOffer(AccountProvider.X, page, other, other, file))
        for (untrusted in listOf("https://video.twimg.com/x.mp4", "https://x.com.evil.example/a.mp4",
            "https://user@x.com/a.mp4", "https://x.com:444/a.mp4", "http://x.com/a.mp4",
            "https://x.com/play?name=a.mp4", "https://x.com/a.mp4#other", "https://x.com/a.m3u8")) {
            assertNull(untrusted, declaredVideoOffer(AccountProvider.X, page, page, page, untrusted))
        }
    }
}
