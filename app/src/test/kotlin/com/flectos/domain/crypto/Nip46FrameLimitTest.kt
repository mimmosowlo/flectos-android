package com.flectos.domain.crypto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Nip46FrameLimitTest {

    @Test
    fun `nip46FrameAllowed enforces non-empty and max frame size bounds`() {
        assertFalse(nip46FrameAllowed(0))
        assertFalse(nip46FrameAllowed(-1))
        assertTrue(nip46FrameAllowed(1))
        assertTrue(nip46FrameAllowed(MAX_NIP46_FRAME_CHARS))
        assertFalse(nip46FrameAllowed(MAX_NIP46_FRAME_CHARS + 1))
    }
}
