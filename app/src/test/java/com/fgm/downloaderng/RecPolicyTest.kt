package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class RecPolicyTest {
    @Test fun onlyAnOpenPlayingPostWithoutAnOfferCanShowConfirmation() {
        fun allowed(lab: Boolean = true, post: Boolean = true, loaded: Boolean = true,
                    play: Boolean = true, drm: Boolean = false, response: Boolean = false,
                    result: BrowserTransferOutcome = BrowserTransferOutcome.NO_OFFER) =
            canOfferRec(lab, post, loaded, play, drm, response, result)
        assertTrue(allowed())
        assertFalse(allowed(lab = false))
        assertFalse(allowed(post = false))
        assertFalse(allowed(loaded = false))
        assertFalse(allowed(play = false))
        assertFalse(allowed(drm = true))
        assertFalse(allowed(response = true))
        BrowserTransferOutcome.entries.filter { it != BrowserTransferOutcome.NO_OFFER }
            .forEach { assertFalse(allowed(result = it)) }
    }
}
