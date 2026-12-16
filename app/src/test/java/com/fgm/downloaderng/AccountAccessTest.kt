package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class AccountAccessTest {
    @Test fun explicitAgeDiffersFromLoginAndUnknown() {
        val vid = "https://youtu.be/0123456789A?si=private"
        val age = classifyEngineIssue("ERROR: Sign in to confirm your age")
        assertEquals(EngineFailure.AGE_REQUIRED, age.failure)
        val route = accountAction(vid, age)
        assertEquals(AccountReason.AGE, route?.reason)
        assertEquals("https://www.youtube.com/watch?v=0123456789A", route?.url)
        assertEquals(EngineFailure.AUTH, classifyEngineIssue("ERROR: HTTP Error 401: Unauthorized").failure)
        assertNull(accountAction(vid, classifyEngineIssue("ERROR: HTTP Error 403")))
        val x = "https://twitter.com/test/status/12345?secret=hidden"
        assertEquals(AccountReason.UNCONFIRMED, accountAction(x, classifyEngineIssue("ERROR: unrelated failure"))?.reason)
        assertNull(accountAction(x, classifyEngineIssue("ERROR: video is DRM-protected, confirm your age")))
        assertNull(accountAction(x, classifyEngineIssue("ERROR: HTTP Error 429")))
        assertNull(accountAction(x, classifyEngineIssue("ERROR: Login required. Please complete CAPTCHA")))
        assertNull(accountAction("https://youtu.be.evil.example/0123456789A", age))
        assertNull(accountAction("https://www.youtube.com/watch?v=0123456789A&v=aaaaaaaaaaa", age))
    }

    @Test fun acceptsOnlyRealSameTabCompleteVideoAndAuthorizedHosts() {
        val p = AccountProvider.X
        val post = "https://x.com/test/status/123"
        val source = "https://video.twimg.com/native-file"
        val mp4 = mapOf("Content-Type" to "video/mp4", "Content-Length" to "24")
        assertNotNull(sessionVideo(p, post, post, source, 200, mp4))
        assertNotNull(sessionVideo(p, "https://x.com/i/web/status/123", post, source, 200, mp4))
        assertNull(sessionVideo(p, "https://x.com/test/status/124", post, source, 200, mp4))
        assertNull(sessionVideo(p, null, post, source, 200, mp4))
        assertNull(sessionVideo(p, post, post, source, 206, mp4))
        assertNull(sessionVideo(p, post, post, source, 403, mp4))
        assertNull(sessionVideo(p, post, post, source, 200, mp4 + ("content-range" to "bytes 0-23/40")))
        assertNull(sessionVideo(p, post, post, "https://video.twimg.com.evil.example/a", 200, mp4))
        assertNull(sessionVideo(p, post, post, source, 200, mapOf("Content-Type" to "application/vnd.apple.mpegurl")))
        assertNull(sessionVideo(AccountProvider.YOUTUBE, post, post, source, 200, mp4))
        val octet = mapOf("Content-Type" to "application/octet-stream")
        assertNull(sessionVideo(p, post, post, source, 200, octet))
        assertEquals("video/mp4", sessionVideo(p, post, post, source, 200,
            octet + ("Content-Disposition" to "attachment; filename=file.mp4"))?.mime)
        assertNull(sessionVideo(p, post, post, source, 200,
            octet + ("Content-Disposition" to "attachment; filename=file.mp4.exe")))
        val ig = "https://www.instagram.com/reel/Fixture/"
        assertNotNull(sessionVideo(AccountProvider.INSTAGRAM, ig, ig, "https://f.cdninstagram.com/file", 200, mp4))
    }

    @Test fun onlyAnExplicitBrowserBlobFromTheRequestedHttpsPostCanBeSaved() {
        val x = AccountProvider.X
        val post = "https://x.com/test/status/123"
        val blob = "blob:https://x.com/12345678-9abc-4def-8123-456789abcdef"
        val video = mapOf("Content-Type" to "video/mp4")
        val attachment = video + ("Content-Disposition" to "attachment; filename=demo.mp4")
        assertNotNull(sessionVideo(x, post, post, blob, 0, attachment, postDocument = post))
        assertNull(sessionVideo(x, post, post, blob, 0, video, postDocument = post))
        assertNull(sessionVideo(x, post, post, blob, 403, attachment, postDocument = post))
        assertNull(sessionVideo(x, post, null, blob, 0, attachment, postDocument = post))
        assertNull(sessionVideo(x, post, post, blob, 0, attachment, postDocument = "https://x.com/test/status/124"))
        assertNull(sessionVideo(x, post, post, blob.replace("x.com", "video.twimg.com"), 0, attachment, postDocument = post))
        assertNull(sessionVideo(x, post, post, blob + "?flag=1", 0, attachment, postDocument = post))
    }
}
