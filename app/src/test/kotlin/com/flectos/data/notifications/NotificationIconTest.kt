package com.flectos.data.notifications

import android.content.Context
import com.flectos.R
import com.flectos.data.push.PushSettings
import com.flectos.util.TestAndroidKeyStoreRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationIconTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val expectedAccent: Int = 0xFF7C3AED.toInt()

    @Test
    fun `risorsa icona e colore accento notifiche sono validi`() {
        assertNotNull(context.getDrawable(R.drawable.ic_notification))
        assertEquals(expectedAccent, context.getColor(R.color.notification_accent))
    }

    @Test
    fun `NotificationHelper usa icona orbitale e accento viola`() {
        val helper = NotificationHelper(context, PushSettings(context))
        val notification = helper.buildServiceNotification()
        assertEquals(R.drawable.ic_notification, notification.smallIcon.resId)
        assertEquals(expectedAccent, notification.color)
    }

    @Test
    fun `CallNotifier usa icona orbitale e accento viola`() {
        val notifier = CallNotifier(context, PushSettings(context))
        val notification = notifier.buildOngoing("Alice", video = false)
        assertEquals(R.drawable.ic_notification, notification.smallIcon.resId)
        assertEquals(expectedAccent, notification.color)
    }
}
