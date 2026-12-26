package com.flectos.data.push

import com.flectos.data.push.BackgroundStart.Vendor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundStartTest {

    @Test
    fun `i sotto-marchi finiscono nella famiglia giusta`() {
        assertEquals(Vendor.OPPO_FAMILY, BackgroundStart.vendorOf("realme"))
        assertEquals(Vendor.OPPO_FAMILY, BackgroundStart.vendorOf("OnePlus"))
        assertEquals(Vendor.OPPO_FAMILY, BackgroundStart.vendorOf("OPPO"))
        assertEquals(Vendor.XIAOMI, BackgroundStart.vendorOf("Xiaomi", "POCO"))
        assertEquals(Vendor.XIAOMI, BackgroundStart.vendorOf("unknown", "Redmi"))
        assertEquals(Vendor.HUAWEI, BackgroundStart.vendorOf("HONOR"))
        assertEquals(Vendor.VIVO, BackgroundStart.vendorOf("vivo"))
        assertEquals(Vendor.OTHER, BackgroundStart.vendorOf("Google", "google"))
        assertEquals(Vendor.OTHER, BackgroundStart.vendorOf("samsung"))
    }

    @Test
    fun `la guida compare solo se la consegna dipende da una sveglia push`() {
        assertTrue(BackgroundStart.shouldGuide(PushMode.GOOGLE, Vendor.OPPO_FAMILY, false))
        assertTrue(BackgroundStart.shouldGuide(PushMode.UNIFIED_PUSH, Vendor.XIAOMI, false))
        // Connessione diretta: c'e' il servizio sempre acceso, niente sveglie.
        assertFalse(BackgroundStart.shouldGuide(PushMode.DIRECT, Vendor.OPPO_FAMILY, true))
        assertFalse(BackgroundStart.shouldGuide(PushMode.OFF, Vendor.OPPO_FAMILY, true))
    }

    @Test
    fun `lo swipe dalle recenti non e' un arresto forzato, la Force stop si'`() {
        val userRequested = android.app.ApplicationExitInfo.REASON_USER_REQUESTED
        assertFalse(BackgroundStart.isForceStop(userRequested, "remove task"))
        assertFalse(BackgroundStart.isForceStop(userRequested, "Remove Task"))
        assertTrue(BackgroundStart.isForceStop(userRequested, "stop com.flectos due to from pid 1234"))
        assertTrue(BackgroundStart.isForceStop(userRequested, null))
        assertFalse(BackgroundStart.isForceStop(android.app.ApplicationExitInfo.REASON_LOW_MEMORY, null))
    }

    @Test
    fun `su un telefono qualsiasi compare solo se Android conferma l'arresto forzato`() {
        assertFalse(BackgroundStart.shouldGuide(PushMode.GOOGLE, Vendor.OTHER, false))
        assertTrue(BackgroundStart.shouldGuide(PushMode.GOOGLE, Vendor.OTHER, true))
    }

    @Test
    fun `guida permessi chiamata compare su Xiaomi o senza full-screen intent`() {
        assertTrue(BackgroundStart.shouldGuideCallPermissions(Vendor.XIAOMI, true))
        assertTrue(BackgroundStart.shouldGuideCallPermissions(Vendor.OTHER, false))
        assertFalse(BackgroundStart.shouldGuideCallPermissions(Vendor.OTHER, true))
    }

    @Test
    fun `xiaomiPermissionsIntent imposta action ed extra_pkgname`() {
        val intent = BackgroundStart.xiaomiPermissionsIntent("com.flectos.app")
        assertEquals("miui.intent.action.APP_PERM_EDITOR", intent.action)
        assertEquals("com.flectos.app", intent.getStringExtra("extra_pkgname"))
    }

    @Test
    fun `directOemOf classifica anche Samsung e i sotto-marchi`() {
        assertEquals(BackgroundStart.DirectOem.XIAOMI, BackgroundStart.directOemOf("Xiaomi", "Redmi"))
        assertEquals(BackgroundStart.DirectOem.XIAOMI, BackgroundStart.directOemOf("unknown", "POCO"))
        assertEquals(BackgroundStart.DirectOem.SAMSUNG, BackgroundStart.directOemOf("samsung"))
        assertEquals(BackgroundStart.DirectOem.OPPO_FAMILY, BackgroundStart.directOemOf("OPPO"))
        assertEquals(BackgroundStart.DirectOem.OPPO_FAMILY, BackgroundStart.directOemOf("realme"))
        assertEquals(BackgroundStart.DirectOem.OPPO_FAMILY, BackgroundStart.directOemOf("OnePlus"))
        assertEquals(BackgroundStart.DirectOem.HUAWEI, BackgroundStart.directOemOf("HONOR"))
        assertEquals(BackgroundStart.DirectOem.VIVO, BackgroundStart.directOemOf("vivo", "iQOO"))
        assertEquals(BackgroundStart.DirectOem.OTHER, BackgroundStart.directOemOf("Google", "google"))
    }

    @Test
    fun `avviso OEM per DIRECT compare solo in modalita DIRECT e sui produttori noti`() {
        assertTrue(BackgroundStart.shouldShowDirectOemWarning(PushMode.DIRECT, BackgroundStart.DirectOem.XIAOMI))
        assertTrue(BackgroundStart.shouldShowDirectOemWarning(PushMode.DIRECT, BackgroundStart.DirectOem.SAMSUNG))
        assertTrue(BackgroundStart.shouldShowDirectOemWarning(PushMode.DIRECT, BackgroundStart.DirectOem.OPPO_FAMILY))
        assertFalse(BackgroundStart.shouldShowDirectOemWarning(PushMode.DIRECT, BackgroundStart.DirectOem.OTHER))
        assertFalse(BackgroundStart.shouldShowDirectOemWarning(PushMode.GOOGLE, BackgroundStart.DirectOem.SAMSUNG))
        assertFalse(BackgroundStart.shouldShowDirectOemWarning(PushMode.UNIFIED_PUSH, BackgroundStart.DirectOem.XIAOMI))
        assertFalse(BackgroundStart.shouldShowDirectOemWarning(PushMode.OFF, BackgroundStart.DirectOem.OPPO_FAMILY))
    }
}
