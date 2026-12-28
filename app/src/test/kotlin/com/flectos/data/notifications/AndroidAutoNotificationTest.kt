package com.flectos.data.notifications

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.flectos.R
import com.flectos.data.push.NotificationContent
import com.flectos.data.push.PushSettings
import java.io.File
import kotlin.math.absoluteValue
import kotlinx.coroutines.runBlocking
import com.flectos.util.TestAndroidKeyStoreRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidAutoNotificationTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val dmPubkey = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val groupUuid = "123e4567-e89b-12d3-a456-426614174000"
    private val memberPubkey = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists()) dir = dir.parentFile ?: break
        return dir
    }

    @Test
    fun `DM usa MessagingStyle categorie e azioni semantiche Android Auto`() {
        val settings = PushSettings(context).apply { setContent(NotificationContent.NAME_ONLY) }
        val helper = NotificationHelper(context, settings)

        val notification = helper.buildMessageNotification(
            conversationId = dmPubkey,
            senderName = "Alice",
            preview = "Secret text",
            timestampMs = 1_700_000_000_000L,
            canUseQuickActions = true,
            canReply = true,
        )

        assertEquals(NotificationCompat.CATEGORY_MESSAGE, notification.category)
        assertEquals(NotificationCompat.VISIBILITY_SECRET, notification.visibility)

        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        assertNotNull(style)
        assertFalse(style!!.isGroupConversation)
        assertNull(style.conversationTitle)

        val actions = (0 until NotificationCompat.getActionCount(notification))
            .mapNotNull { NotificationCompat.getAction(notification, it) }
        assertEquals(2, actions.size)

        val reply = actions.first { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY }
        assertFalse(reply.showsUserInterface)
        assertFalse(reply.allowGeneratedReplies)
        assertTrue((reply.getIconCompat()?.resId ?: 0) != 0)
        assertNotNull(reply.remoteInputs)
        assertEquals(1, reply.remoteInputs!!.size)
        assertEquals(NotificationActionReceiver.KEY_TEXT_REPLY, reply.remoteInputs!![0].resultKey)

        val markRead = actions.first { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ }
        assertFalse(markRead.showsUserInterface)
        assertTrue((markRead.getIconCompat()?.resId ?: 0) != 0)
    }

    @Test
    fun `DM rispetta i tre livelli privacy e pulisce la cronologia`() {
        val settings = PushSettings(context)
        val helper = NotificationHelper(context, settings)
        val genericBody = context.getString(R.string.notif_new_message)
        val appName = context.getString(R.string.app_name)

        // NAME_ONLY: testo mai esposto e nessun accumulo ridondante.
        settings.setContent(NotificationContent.NAME_ONLY)
        helper.buildMessageNotification(dmPubkey, "Alice", preview = "Top secret 1", timestampMs = 1000L)
        val nameOnlySecond = helper.buildMessageNotification(dmPubkey, "Alice", preview = "Top secret 2", timestampMs = 2000L)
        val nameOnlyStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(nameOnlySecond)!!
        assertEquals(1, nameOnlyStyle.messages.size)
        assertEquals(genericBody, nameOnlyStyle.messages[0].text.toString())
        assertEquals("Alice", nameOnlyStyle.messages[0].person?.name?.toString())

        // NAME_AND_TEXT: accumulo cronologico.
        settings.setContent(NotificationContent.NAME_AND_TEXT)
        helper.buildMessageNotification(dmPubkey, "Alice", preview = "First message", timestampMs = 3000L)
        val stacked = helper.buildMessageNotification(dmPubkey, "Alice", preview = "Second message", timestampMs = 4000L)
        val stackedStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(stacked)!!
        assertEquals(2, stackedStyle.messages.size)
        assertEquals("First message", stackedStyle.messages[0].text.toString())
        assertEquals("Second message", stackedStyle.messages[1].text.toString())

        // Downgrade a NAME_ONLY: scarta immediatamente le anteprime bufferizzate.
        settings.setContent(NotificationContent.NAME_ONLY)
        val downgraded = helper.buildMessageNotification(dmPubkey, "Alice", preview = "Third secret", timestampMs = 5000L)
        val downgradedStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(downgraded)!!
        assertEquals(1, downgradedStyle.messages.size)
        assertEquals(genericBody, downgradedStyle.messages[0].text.toString())

        // cancelMessageNotification svuota anche la cronologia in memoria.
        settings.setContent(NotificationContent.NAME_AND_TEXT)
        helper.buildMessageNotification(dmPubkey, "Alice", preview = "Before cancel", timestampMs = 6000L)
        helper.cancelMessageNotification(dmPubkey)
        val afterCancel = helper.buildMessageNotification(dmPubkey, "Alice", preview = "After cancel", timestampMs = 7000L)
        val afterCancelStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(afterCancel)!!
        assertEquals(1, afterCancelStyle.messages.size)
        assertEquals("After cancel", afterCancelStyle.messages[0].text.toString())

        // NOTHING: anonimizza nome, chiave, titolo e testo.
        settings.setContent(NotificationContent.NOTHING)
        val hidden = helper.buildMessageNotification(dmPubkey, "Alice", preview = "Hidden secret", timestampMs = 8000L)
        val hiddenStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(hidden)!!
        assertFalse(hiddenStyle.isGroupConversation)
        assertNull(hiddenStyle.conversationTitle)
        assertEquals(1, hiddenStyle.messages.size)
        assertEquals(appName, hiddenStyle.messages[0].person?.name?.toString())
        assertNull(hiddenStyle.messages[0].person?.key)
        assertEquals(genericBody, hiddenStyle.messages[0].text.toString())
    }

    @Test
    fun `gruppo espone titolo e mittente reale oppure anonimizza con NOTHING`() {
        val settings = PushSettings(context)
        val helper = NotificationHelper(context, settings)
        val genericBody = context.getString(R.string.notif_new_message)
        val appName = context.getString(R.string.app_name)

        settings.setContent(NotificationContent.NAME_AND_TEXT)
        val groupText = helper.buildMessageNotification(
            conversationId = groupUuid,
            senderName = "Team Flectos",
            preview = "Ciao gruppo",
            isGroup = true,
            messageSenderName = "Bob",
            messageSenderKey = memberPubkey,
            timestampMs = 1000L,
        )
        val groupTextStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(groupText)!!
        assertTrue(groupTextStyle.isGroupConversation)
        assertEquals("Team Flectos", groupTextStyle.conversationTitle?.toString())
        assertEquals("Bob", groupTextStyle.messages[0].person?.name?.toString())
        assertEquals(memberPubkey, groupTextStyle.messages[0].person?.key)
        assertEquals("Ciao gruppo", groupTextStyle.messages[0].text.toString())

        settings.setContent(NotificationContent.NAME_ONLY)
        val groupNameOnly = helper.buildMessageNotification(
            conversationId = groupUuid,
            senderName = "Team Flectos",
            preview = "Secret group text",
            isGroup = true,
            messageSenderName = "Bob",
            messageSenderKey = memberPubkey,
            timestampMs = 2000L,
        )
        val groupNameOnlyStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(groupNameOnly)!!
        assertTrue(groupNameOnlyStyle.isGroupConversation)
        assertEquals("Team Flectos", groupNameOnlyStyle.conversationTitle?.toString())
        assertEquals("Bob", groupNameOnlyStyle.messages[0].person?.name?.toString())
        assertEquals(memberPubkey, groupNameOnlyStyle.messages[0].person?.key)
        assertEquals(genericBody, groupNameOnlyStyle.messages[0].text.toString())

        settings.setContent(NotificationContent.NOTHING)
        val groupHidden = helper.buildMessageNotification(
            conversationId = groupUuid,
            senderName = "Team Flectos",
            preview = "Secret group text",
            isGroup = true,
            messageSenderName = "Bob",
            messageSenderKey = memberPubkey,
            timestampMs = 3000L,
        )
        val groupHiddenStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(groupHidden)!!
        assertFalse(groupHiddenStyle.isGroupConversation)
        assertNull(groupHiddenStyle.conversationTitle)
        assertEquals(appName, groupHiddenStyle.messages[0].person?.name?.toString())
        assertNull(groupHiddenStyle.messages[0].person?.key)
        assertEquals(genericBody, groupHiddenStyle.messages[0].text.toString())
    }

    @Test
    fun `signer esterno omette Rispondi e DB bloccato omette entrambe le azioni`() {
        val settings = PushSettings(context).apply { setContent(NotificationContent.NAME_ONLY) }
        val helper = NotificationHelper(context, settings)

        val amber = helper.buildMessageNotification(
            conversationId = dmPubkey,
            senderName = "Alice",
            canUseQuickActions = true,
            canReply = false,
        )
        val amberActions = (0 until NotificationCompat.getActionCount(amber))
            .mapNotNull { NotificationCompat.getAction(amber, it) }
        assertEquals(1, amberActions.size)
        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ, amberActions[0].semanticAction)

        val locked = helper.buildMessageNotification(
            conversationId = dmPubkey,
            senderName = "Alice",
            canUseQuickActions = false,
            canReply = true,
        )
        assertEquals(0, NotificationCompat.getActionCount(locked))
    }

    @Test
    fun `AMBER_PENDING_ID non allega MessagingStyle ne azioni rapide`() {
        val helper = NotificationHelper(context, PushSettings(context))
        val pending = helper.buildMessageNotification(
            conversationId = NotificationHelper.AMBER_PENDING_ID,
            senderName = context.getString(R.string.notif_new_message),
            canUseQuickActions = true,
            canReply = true,
        )
        assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(pending))
        assertNull(pending.extras.getString(Notification.EXTRA_TEMPLATE))
        assertEquals(0, NotificationCompat.getActionCount(pending))
    }

    @Test
    fun `manifest e automotive_app_desc dichiarano supporto notifiche Android Auto`() {
        val manifest = File(repoRoot(), "app/src/main/AndroidManifest.xml").readText()
        assertTrue(
            "manca meta-data com.google.android.gms.car.application in AndroidManifest.xml",
            manifest.contains("com.google.android.gms.car.application") &&
                manifest.contains("@xml/automotive_app_desc"),
        )
        val desc = File(repoRoot(), "app/src/main/res/xml/automotive_app_desc.xml")
        assertTrue("manca res/xml/automotive_app_desc.xml", desc.isFile)
        assertTrue(
            "automotive_app_desc.xml deve dichiarare <uses name=\"notification\" />",
            desc.readText().contains("<uses name=\"notification\""),
        )
    }

    @Test
    fun `swipe di una notifica svuota la cronologia MessagingStyle al messaggio successivo`() {
        val settings = PushSettings(context).apply { setContent(NotificationContent.NAME_AND_TEXT) }
        val helper = NotificationHelper(context, settings)
        helper.ensureChannels()
        val manager = context.getSystemService(NotificationManager::class.java)

        helper.showMessageNotification(dmPubkey, "Alice", preview = "Msg 1", timestampMs = 1000L)
        helper.showMessageNotification(dmPubkey, "Alice", preview = "Msg 2", timestampMs = 2000L)

        val beforeDismiss = manager.activeNotifications.firstOrNull { it.tag == dmPubkey }?.notification
        assertNotNull(beforeDismiss)
        val beforeStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(beforeDismiss!!)!!
        assertEquals(listOf("Msg 1", "Msg 2"), beforeStyle.messages.map { it.text.toString() })

        // Simula lo swipe utente senza passare da helper.cancelMessageNotification.
        manager.cancel(dmPubkey, dmPubkey.hashCode().absoluteValue)

        helper.showMessageNotification(dmPubkey, "Alice", preview = "Msg 3", timestampMs = 3000L)
        val afterDismiss = manager.activeNotifications.firstOrNull { it.tag == dmPubkey }?.notification
        assertNotNull(afterDismiss)
        val afterStyle = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(afterDismiss!!)!!
        assertEquals(listOf("Msg 3"), afterStyle.messages.map { it.text.toString() })
    }

    @Test
    fun `executeNotificationAction apre DB a freddo e rispetta blocco biometrico`() = runBlocking {
        // Risposta DM a processo freddo con biometria spenta.
        var relayConnected = false
        var dmSent: String? = null
        var groupSent: String? = null
        var dmRead = false
        var groupRead = false
        var cancelled = false

        val coldReply = executeNotificationAction(
            isPubkey = true,
            replyText = "Ok arrivo",
            openDbIfAllowed = { true },
            ensureRelayConnected = { relayConnected = true },
            sendDm = { dmSent = it },
            sendGroup = { groupSent = it },
            markDmRead = { dmRead = true },
            markGroupRead = { groupRead = true },
            cancelNotification = { cancelled = true },
        )
        assertTrue(coldReply)
        assertTrue(relayConnected)
        assertEquals("Ok arrivo", dmSent)
        assertNull(groupSent)
        assertTrue(dmRead)
        assertFalse(groupRead)
        assertTrue(cancelled)

        // Blocco biometrico attivo: nessuna operazione eseguita.
        relayConnected = false
        dmSent = null
        groupSent = null
        dmRead = false
        groupRead = false
        cancelled = false

        val locked = executeNotificationAction(
            isPubkey = true,
            replyText = "Ok arrivo",
            openDbIfAllowed = { false },
            ensureRelayConnected = { relayConnected = true },
            sendDm = { dmSent = it },
            sendGroup = { groupSent = it },
            markDmRead = { dmRead = true },
            markGroupRead = { groupRead = true },
            cancelNotification = { cancelled = true },
        )
        assertFalse(locked)
        assertFalse(relayConnected)
        assertNull(dmSent)
        assertNull(groupSent)
        assertFalse(dmRead)
        assertFalse(groupRead)
        assertFalse(cancelled)

        // ACTION_MARK_READ su gruppo: nessun collegamento relay ne' invio.
        relayConnected = false
        dmSent = null
        groupSent = null
        dmRead = false
        groupRead = false
        cancelled = false

        val markReadGroup = executeNotificationAction(
            isPubkey = false,
            replyText = null,
            openDbIfAllowed = { true },
            ensureRelayConnected = { relayConnected = true },
            sendDm = { dmSent = it },
            sendGroup = { groupSent = it },
            markDmRead = { dmRead = true },
            markGroupRead = { groupRead = true },
            cancelNotification = { cancelled = true },
        )
        assertTrue(markReadGroup)
        assertFalse(relayConnected)
        assertNull(dmSent)
        assertNull(groupSent)
        assertFalse(dmRead)
        assertTrue(groupRead)
        assertTrue(cancelled)
    }
}
