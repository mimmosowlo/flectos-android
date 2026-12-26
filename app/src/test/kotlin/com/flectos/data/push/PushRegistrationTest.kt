package com.flectos.data.push

import com.flectos.data.notifications.notificationText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Le regole che decidono chi il server sveglia. Un errore qui non si vede in
 * prova: o le notifiche smettono di arrivare in silenzio, o lo stesso telefono
 * resta legato a due identita' (la correlazione che il multi-account evita).
 */
class PushRegistrationTest {
    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private val fcm = "fcm:tok"
    private val up = "https://ntfy.sh/upXYZ"

    @Test fun `prima registrazione - si registra`() {
        val p = PushRegistrar.planRegistration(null, a, fcm, "f1")
        assertNull(p.delete); assertFalse(p.clear); assertTrue(p.post)
    }

    @Test fun `niente cambiato - nessuna richiesta, niente firme inutili`() {
        val p = PushRegistrar.planRegistration(PushRegistration(a, fcm, "f1"), a, fcm, "f1")
        assertNull(p.delete); assertFalse(p.clear); assertFalse(p.post)
    }

    @Test fun `relay cambiati - si riregistra senza cancellare`() {
        val p = PushRegistrar.planRegistration(PushRegistration(a, fcm, "f1"), a, fcm, "f2")
        assertNull(p.delete); assertFalse(p.clear); assertTrue(p.post)
    }

    @Test fun `cambio modalita - la vecchia si toglie dal server e la nuova si registra`() {
        val old = PushRegistration(a, fcm, "f1")
        val p = PushRegistrar.planRegistration(old, a, up, "f2")
        assertEquals(old, p.delete); assertTrue(p.clear); assertTrue(p.post)
    }

    @Test fun `passaggio a diretta o spente - si toglie e basta`() {
        val old = PushRegistration(a, up, "f1")
        val p = PushRegistrar.planRegistration(old, a, null, "")
        assertEquals(old, p.delete); assertTrue(p.clear); assertFalse(p.post)
    }

    @Test fun `registrazione di un'altra identita - si dimentica ma non si firma a suo nome`() {
        val p = PushRegistrar.planRegistration(PushRegistration(b, fcm, "f1"), a, fcm, "f1")
        assertNull(p.delete); assertTrue(p.clear); assertTrue(p.post)
    }

    @Test fun `senza identita - non si registra niente`() {
        val p = PushRegistrar.planRegistration(PushRegistration(a, fcm, "f1"), null, fcm, "f1")
        assertNull(p.delete); assertTrue(p.clear); assertFalse(p.post)
    }

    @Test fun `relay - solo wss, senza doppioni, al massimo otto come vuole il server`() {
        val list = listOf("wss://a.example", "ws://insicuro.example", "wss://a.example") + (1..10).map { "wss://r$it.example" }
        val out = PushRegistrar.pushRelays(list)
        assertEquals(8, out.size)
        assertEquals("wss://a.example", out[0])
        assertTrue(out.all { it.startsWith("wss://") })
    }

    @Test fun `modalita sconosciuta o assente - segue il default del flavor`() {
        assertEquals(PushMode.DIRECT, PushSettings.parseMode(null, hasFcm = false))
        assertEquals(PushMode.DIRECT, PushSettings.parseMode("FUTURA", hasFcm = false))
        assertEquals(PushMode.DIRECT, PushSettings.parseMode("GOOGLE", hasFcm = false))
        assertEquals(PushMode.GOOGLE, PushSettings.parseMode(null, hasFcm = true))
        assertEquals(PushMode.GOOGLE, PushSettings.parseMode("FUTURA", hasFcm = true))
        assertEquals(PushMode.GOOGLE, PushSettings.parseMode("GOOGLE", hasFcm = true))
        assertEquals(PushMode.OFF, PushSettings.parseMode("OFF", hasFcm = true))
        assertEquals(PushMode.UNIFIED_PUSH, PushSettings.parseMode("UNIFIED_PUSH", hasFcm = false))
        assertEquals(
            if (com.flectos.BuildConfig.HAS_FCM) PushMode.GOOGLE else PushMode.DIRECT,
            PushSettings.defaultMode(),
        )
        assertTrue(PushMode.DIRECT.keepsServiceRunning)
        assertFalse(PushMode.GOOGLE.keepsServiceRunning)
        assertFalse(PushMode.UNIFIED_PUSH.keepsServiceRunning)
        assertFalse(PushMode.OFF.keepsServiceRunning)
    }
}

class NotificationTextTest {
    private fun t(level: NotificationContent, name: String = "Anna", preview: String? = "ciao, ci vediamo?") =
        notificationText(level, name, "Nuovo messaggio", preview, appName = "Flectos", genericBody = "Nuovo messaggio")

    @Test fun `default solo il nome - il testo non esce mai`() {
        assertEquals("Anna" to "Nuovo messaggio", t(NotificationContent.NAME_ONLY))
    }

    @Test fun `nome e testo - mostra il testo, se c'e'`() {
        assertEquals("Anna" to "ciao, ci vediamo?", t(NotificationContent.NAME_AND_TEXT))
        assertEquals("Anna" to "Nuovo messaggio", t(NotificationContent.NAME_AND_TEXT, preview = "  "))
        assertEquals("Anna" to "Nuovo messaggio", t(NotificationContent.NAME_AND_TEXT, preview = null))
        assertEquals(200, t(NotificationContent.NAME_AND_TEXT, preview = "x".repeat(500)).second.length)
    }

    @Test fun `nessun dettaglio - spariscono nome e testo`() {
        assertEquals("Flectos" to "Nuovo messaggio", t(NotificationContent.NOTHING))
    }

    @Test fun `nome vuoto - titolo dell'app, mai un titolo vuoto`() {
        assertEquals("Flectos", t(NotificationContent.NAME_ONLY, name = "").first)
    }
}
