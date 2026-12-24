package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class LocalAuthTargetTest {
    @Test fun exactPostAndOriginIsolation() {
        val ig = checkNotNull(localAuthTarget("https://www.instagram.com/reel/abc/?igsh=demo"))
        val x = checkNotNull(localAuthTarget("https://x.com/owner/status/123?s=19"))
        assertEquals(AccountProvider.INSTAGRAM, ig.provider)
        assertEquals(AccountProvider.X, x.provider)
        assertTrue(ig.matches("https://www.instagram.com/reel/abc/"))
        assertTrue(x.matches("https://x.com/owner/status/123"))
        assertFalse(x.matches("https://x.com/owner/status/124"))
        assertFalse(ig.ownsOrigin(x.url))
        assertFalse(x.ownsOrigin(ig.url))
        assertFalse(x.ownsOrigin("https://x.com:444/"))
        assertFalse(x.ownsOrigin("https://api.x.com/"))
        assertFalse(x.ownsOrigin("https://twitter.com/"))
        assertNull(localAuthTarget("https://www.instagram.com/p/abc/"))
        assertNull(localAuthTarget("https://example.com/owner/status/123"))
        assertNull(localAuthTarget("https://youtube.com/watch?v=abcdefghijk"))
    }
}
