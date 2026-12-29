package com.flectos.domain.settings

import com.flectos.data.local.CallsAllowFrom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyPostureTest {

    private fun baseInput(
        notificationsEnabled: Boolean = false,
        notificationShowsText: Boolean = false,
        callsEnabled: Boolean = false,
        callsAllowFrom: CallsAllowFrom = CallsAllowFrom.CONTACTS,
        callsForceRelay: Boolean = false,
        callsRelayStrangers: Boolean = true,
        callsRelayAvailable: Boolean? = null,
    ) = PrivacyPosture.Input(
        showExternalAvatars = false,
        showConversationPreview = false,
        relayDiscovery = false,
        uploadServer = "https://flectos.com/upload",
        ownHost = "flectos.com",
        notificationsEnabled = notificationsEnabled,
        notificationShowsText = notificationShowsText,
        callsEnabled = callsEnabled,
        callsAllowFrom = callsAllowFrom,
        callsForceRelay = callsForceRelay,
        callsRelayStrangers = callsRelayStrangers,
        callsRelayAvailable = callsRelayAvailable,
    )

    @Test
    fun `notification preview counts only when notifications are enabled`() {
        assertTrue(PrivacyPosture.list(baseInput(notificationsEnabled = false, notificationShowsText = true)).isEmpty())
        assertTrue(PrivacyPosture.list(baseInput(notificationsEnabled = true, notificationShowsText = false)).isEmpty())
        val ids = PrivacyPosture.list(baseInput(notificationsEnabled = true, notificationShowsText = true)).map { it.id }
        assertEquals(listOf("notifica-testo"), ids)
    }

    @Test
    fun `call exposures count only when calls are enabled and reflect relay availability`() {
        assertTrue(
            PrivacyPosture.list(
                baseInput(
                    callsEnabled = false,
                    callsAllowFrom = CallsAllowFrom.EVERYONE,
                    callsRelayAvailable = false,
                )
            ).isEmpty()
        )

        val protectedWithUnknownRelay = PrivacyPosture.list(
            baseInput(
                callsEnabled = true,
                callsAllowFrom = CallsAllowFrom.CONTACTS,
                callsRelayStrangers = true,
                callsRelayAvailable = null,
            )
        )
        assertTrue(protectedWithUnknownRelay.isEmpty())

        val exposedEveryoneAndNoRelay = PrivacyPosture.list(
            baseInput(
                callsEnabled = true,
                callsAllowFrom = CallsAllowFrom.EVERYONE,
                callsRelayStrangers = true,
                callsRelayAvailable = false,
            )
        ).map { it.id }
        assertEquals(listOf("chiamate-chiunque", "chiamate-ip"), exposedEveryoneAndNoRelay)

        val exposedDirectCalls = PrivacyPosture.list(
            baseInput(
                callsEnabled = true,
                callsAllowFrom = CallsAllowFrom.CONTACTS,
                callsForceRelay = false,
                callsRelayStrangers = false,
                callsRelayAvailable = true,
            )
        ).map { it.id }
        assertEquals(listOf("chiamate-ip"), exposedDirectCalls)

        val protectedForceRelay = PrivacyPosture.list(
            baseInput(
                callsEnabled = true,
                callsAllowFrom = CallsAllowFrom.CONTACTS,
                callsForceRelay = true,
                callsRelayStrangers = false,
                callsRelayAvailable = true,
            )
        ).map { it.id }
        assertFalse(protectedForceRelay.contains("chiamate-ip"))
    }

    @Test
    fun `every exposure maps to its canonical settings category`() {
        val all = PrivacyPosture.list(
            PrivacyPosture.Input(
                showExternalAvatars = true,
                showConversationPreview = true,
                relayDiscovery = true,
                uploadServer = "https://other.example/upload",
                ownHost = "flectos.com",
                notificationsEnabled = true,
                notificationShowsText = true,
                callsEnabled = true,
                callsAllowFrom = CallsAllowFrom.EVERYONE,
                callsForceRelay = false,
                callsRelayStrangers = false,
                callsRelayAvailable = false,
            ),
        )
        val byId = all.associate { it.id to it.category }
        assertEquals(PrivacyPosture.SettingsCategory.PRIVACY, byId["avatar-esterni"])
        assertEquals(PrivacyPosture.SettingsCategory.PRIVACY, byId["relay-discovery"])
        assertEquals(PrivacyPosture.SettingsCategory.PRIVACY, byId["anteprima-elenco"])
        assertEquals(PrivacyPosture.SettingsCategory.NETWORK, byId["notifica-testo"])
        assertEquals(PrivacyPosture.SettingsCategory.STORAGE, byId["media-terzi"])
        assertEquals(PrivacyPosture.SettingsCategory.CALLS, byId["chiamate-chiunque"])
        assertEquals(PrivacyPosture.SettingsCategory.CALLS, byId["chiamate-ip"])
    }
}
