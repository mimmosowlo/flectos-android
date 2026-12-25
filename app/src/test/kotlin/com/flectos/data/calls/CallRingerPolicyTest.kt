package com.flectos.data.calls

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallRingerPolicyTest {

    @Test
    fun `ringtoneCandidates mette defaultUri prima deduplica e salta null`() {
        val defaultUri = Uri.parse("content://settings/system/ringtone")
        val actualUri = Uri.parse("content://media/external/audio/media/42")
        val alarmUri = Uri.parse("content://settings/system/alarm_alert")
        val notifUri = Uri.parse("content://settings/system/notification_sound")

        assertEquals(
            listOf(defaultUri, actualUri, alarmUri, notifUri),
            CallRingerPolicy.ringtoneCandidates(defaultUri, actualUri, alarmUri, notifUri),
        )
        assertEquals(
            listOf(defaultUri, alarmUri),
            CallRingerPolicy.ringtoneCandidates(defaultUri, defaultUri, alarmUri, null),
        )
        assertEquals(
            listOf(alarmUri, notifUri),
            CallRingerPolicy.ringtoneCandidates(null, null, alarmUri, notifUri),
        )
    }

    @Test
    fun `shouldUseVibrationAttributes vale da API 33 in poi`() {
        assertFalse(CallRingerPolicy.shouldUseVibrationAttributes(32))
        assertTrue(CallRingerPolicy.shouldUseVibrationAttributes(33))
        assertTrue(CallRingerPolicy.shouldUseVibrationAttributes(36))
    }
}
