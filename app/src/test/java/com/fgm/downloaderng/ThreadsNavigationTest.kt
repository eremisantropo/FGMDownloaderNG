package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class ThreadsNavigationTest {
    private val share = "https://www.threads.com/share/FixtureHandoff"
    private val malicious = "intent://evil.invalid/foo#Intent;scheme=evil;package=com.untrusted;S.browser_fallback_url=https%3A%2F%2Fevil.invalid%2F;end"

    @Test fun nonWebNavigationCannotSupplyAnExternalDestination() {
        assertEquals(ThreadsPolicy.BrowserNavigation.OFFER_EXTERNAL,
            ThreadsPolicy.browserNavigation(share, malicious, true))
        assertEquals(ThreadsPolicy.BrowserNavigation.OFFER_EXTERNAL,
            ThreadsPolicy.browserNavigation(share, "threads://post/other", true))
        assertEquals(ThreadsPolicy.BrowserNavigation.BLOCK,
            ThreadsPolicy.browserNavigation(share, malicious, false))
        for (destination in listOf("file:///data/local", "javascript:alert(1)", "data:text/html,test",
            "content://private/thing", "http://www.threads.com/post", "https://user@www.threads.com/share/FixtureHandoff")) {
            assertEquals(ThreadsPolicy.BrowserNavigation.BLOCK,
                ThreadsPolicy.browserNavigation(share, destination, true))
        }
        // The destination is derived only from the original HTTPS input.
        assertEquals(share, ThreadsPolicy.externalPost(share))
        assertNull(ThreadsPolicy.externalPost(malicious))
        assertNull(ThreadsPolicy.externalPost("https://www.threads.com.evil.invalid/share/FixtureHandoff"))
        assertNull(ThreadsPolicy.externalPost("https://www.threads.com/"))
        assertEquals(ThreadsPolicy.BrowserNavigation.ALLOW_HTTPS,
            ThreadsPolicy.browserNavigation(share, "https://www.threads.com/@user/post/ABC", true))
        // Generic browser retains its existing navigation behavior.
        assertEquals(ThreadsPolicy.BrowserNavigation.ALLOW_HTTPS,
            ThreadsPolicy.browserNavigation(null, malicious, true))
    }
}
