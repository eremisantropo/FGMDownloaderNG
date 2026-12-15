package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class XVideoOfferTest {
    private val post = xPost("https://x.com/author/status/123?s=20")!!
    private val attachment = mapOf("Content-Disposition" to "attachment; filename=demo.mp4",
        "Content-Type" to "video/mp4", "Content-Length" to "16")
    private val cdn = "https://video.twimg.com/example.mp4?token=synthetic"

    @Test fun recognizesExactPostWithoutTrackingOrForeignHosts() {
        assertEquals("https://x.com/author/status/123", post.url)
        assertEquals(post.id, xPost("https://www.twitter.com/i/web/status/123/video/1")?.id)
        assertNull(xPost("https://x.com/messages"))
        assertNull(xPost("https://x.com.other.example/user/status/123"))
        assertNull(xPost("https://user@x.com/author/status/123"))
    }

    @Test fun acceptsExplicitCompleteAttachmentFromTheDisplayedPost() {
        val offer = XVideoOffer.fromResponse(post, post, cdn, 200, attachment)!!
        assertEquals(XVideoOffer("video/mp4", "mp4", 16L), offer)
        val generic = attachment + ("Content-Type" to "application/octet-stream")
        assertEquals(offer, XVideoOffer.fromResponse(post, post, cdn, 200, generic))
        val webm = attachment + ("Content-Type" to "video/webm")
        assertEquals("webm", XVideoOffer.fromResponse(post, post, cdn, 200, webm)?.extension)
        assertTrue(offer.looksLikeVideo(byteArrayOf(0,0,0,16,102,116,121,112,105,115,111,109)))
        assertFalse(offer.looksLikeVideo(ByteArray(12)))
    }

    @Test fun neverAcceptsDeniedPartialInlineOrUnrelatedResponses() {
        for (code in listOf(206, 302, 401, 403, 429)) {
            assertNull(XVideoOffer.fromResponse(post, post, cdn, code, attachment))
        }
        assertNull(XVideoOffer.fromResponse(post, null, cdn, 200, attachment))
        assertNull(XVideoOffer.fromResponse(post, xPost("https://x.com/user/status/124"), cdn, 200, attachment))
        assertNull(XVideoOffer.fromResponse(post, post, "https://video.twimg.com.other.example/video", 200, attachment))
        assertNull(XVideoOffer.fromResponse(post, post, cdn, 200, attachment + ("Content-Disposition" to "inline")))
        assertNull(XVideoOffer.fromResponse(post, post, cdn, 200, attachment + ("Content-Type" to "text/html")))
        assertNull(XVideoOffer.fromResponse(post, post, cdn, 200, attachment + ("Content-Range" to "bytes 0-5/16")))
        assertNull(XVideoOffer.fromResponse(post, post, cdn, 200, attachment + ("Content-Length" to "-1")))
    }
}
