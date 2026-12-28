package com.flectos.data.notifications

import android.app.Notification
import android.content.Context
import androidx.core.app.NotificationCompat
import com.flectos.R
import com.flectos.data.push.NotificationContent
import com.flectos.data.push.PushSettings
import com.flectos.util.TestAndroidKeyStoreRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallNotifierTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test
    fun `buildIncoming usa CallStyle ongoing FSI e rispetta privacy NOTHING`() {
        val settings = PushSettings(context).apply { setContent(NotificationContent.NAME_ONLY) }
        val notifier = CallNotifier(context, settings)

        val normal = notifier.buildIncoming("Alice", video = false, acceptToken = "tok123")
        assertEquals(NotificationCompat.CATEGORY_CALL, normal.category)
        assertTrue((normal.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertNotNull(normal.fullScreenIntent)
        val template = normal.extras.getString(Notification.EXTRA_TEMPLATE).orEmpty()
        assertTrue("atteso template CallStyle, trovato: $template", template.contains("CallStyle"))
        assertEquals("Alice", normal.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())

        settings.setContent(NotificationContent.NOTHING)
        val hidden = notifier.buildIncoming("Alice", video = true, acceptToken = "tok456")
        assertEquals(
            context.getString(R.string.app_name),
            hidden.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
    }

    @Test
    fun `buildOngoing imposta ongoing e onlyAlertOnce`() {
        val notifier = CallNotifier(context, PushSettings(context))
        val notification = notifier.buildOngoing("Alice", video = false)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
    }

    @Test
    fun `buildLockedIncomingCall imposta CATEGORY_CALL FSI e deleteIntent`() {
        val notifier = CallNotifier(context, PushSettings(context))
        val notification = notifier.buildLockedIncomingCall()
        assertEquals(NotificationCompat.CATEGORY_CALL, notification.category)
        assertNotNull(notification.fullScreenIntent)
        assertNotNull(notification.deleteIntent)
    }

    @Test
    fun `buildMissed imposta VISIBILITY_SECRET senza alterare buildIncoming PRIV-13`() {
        val notifier = CallNotifier(context, PushSettings(context))
        val missed = notifier.buildMissed("Alice", "a".repeat(64))
        assertEquals(NotificationCompat.CATEGORY_MISSED_CALL, missed.category)
        assertEquals(Notification.VISIBILITY_SECRET, missed.visibility)

        val incoming = notifier.buildIncoming("Alice", video = false, acceptToken = "tok")
        assertEquals(Notification.VISIBILITY_PUBLIC, incoming.visibility)
    }
}
