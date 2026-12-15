package com.fgm.downloaderng

import org.junit.Assert.*
import org.junit.Test

class TabSaveGateTest {
    @Test fun onlyOneMatchingPostMayUseTheSaveIntentBeforeItExpires() {
        var time = 10L
        val gate = TabSaveGate({ time }, 90L)
        gate.arm("x:42")
        assertFalse(gate.consume(null))
        assertFalse(gate.consume("x:43"))
        assertFalse(gate.consume("reel:42"))
        assertTrue(gate.isArmedFor("x:42"))
        assertTrue(gate.consume("x:42"))
        assertFalse(gate.consume("x:42"))
        gate.arm("reel:1")
        time += 90
        assertFalse(gate.consume("reel:1"))
    }
}
