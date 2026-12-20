package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class DirectAttachmentPolicyTest {
    @Test fun onlyExplicitRetryForCurrentCompleteAttachment() {
        val attachment = "attachment; filename=offered.mp4"
        assertTrue(canSaveRequestedAttachment("retry", true, 200, attachment, true))
        for (entry in listOf(null, "post", "account", "globe"))
            assertFalse(canSaveRequestedAttachment(entry, true, 200, attachment, true))
        for (status in listOf(0, 206, 401, 403))
            assertFalse(canSaveRequestedAttachment("retry", true, status, attachment, true))
        assertFalse(canSaveRequestedAttachment("retry", false, 200, attachment, true))
        assertFalse(canSaveRequestedAttachment("retry", true, 200, attachment, false))
        assertFalse(canSaveRequestedAttachment("retry", true, 200, "inline", true))
    }
}
