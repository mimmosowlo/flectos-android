package com.flectos.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioDurationFormatTest {

    @Test
    fun formatAudioDuration_formatsSecondsAndMinutes() {
        assertEquals("0:00", formatAudioDuration(0))
        assertEquals("0:00", formatAudioDuration(-500))
        assertEquals("0:14", formatAudioDuration(14_900))
        assertEquals("1:05", formatAudioDuration(65_000))
        assertEquals("12:34", formatAudioDuration((12 * 60 + 34) * 1000))
    }
}
