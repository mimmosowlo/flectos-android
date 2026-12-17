package com.flectos.ui.navigation

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingShareTest {

    @After
    fun tearDown() {
        IncomingShare.clearAll()
    }

    @Test
    fun allowsOnlyContentScheme() {
        assertTrue(IncomingShare.isAllowedUriScheme("content"))
        assertTrue(IncomingShare.isAllowedUriScheme("CONTENT"))
        assertFalse(IncomingShare.isAllowedUriScheme("file"))
        assertFalse(IncomingShare.isAllowedUriScheme("http"))
        assertFalse(IncomingShare.isAllowedUriScheme("https"))
        assertFalse(IncomingShare.isAllowedUriScheme(""))
        assertFalse(IncomingShare.isAllowedUriScheme(null))
    }

    @Test
    fun sanitizesFileNamesAgainstTraversalAndControls() {
        assertEquals("report.pdf", IncomingShare.sanitizeFileName("report.pdf"))
        assertEquals("_.._etc_passwd", IncomingShare.sanitizeFileName("../../etc/passwd"))
        assertFalse(IncomingShare.sanitizeFileName("../../etc/passwd").contains('/'))
        assertFalse(IncomingShare.sanitizeFileName("a\\b\\c.txt").contains('\\'))
        assertFalse(IncomingShare.sanitizeFileName("bad\u0000name\n.jpg").contains('\u0000'))
        assertFalse(IncomingShare.sanitizeFileName("bad\u0000name\n.jpg").contains('\n'))
        assertEquals("file", IncomingShare.sanitizeFileName("   "))
        assertEquals("file", IncomingShare.sanitizeFileName("..."))
        assertEquals("file", IncomingShare.sanitizeFileName(null))
    }

    @Test
    fun offerDispatchAndConsumeLifecycle() {
        val text = IncomingShare.SharedPayload.Text("https://example.org/article")
        IncomingShare.offer(text)
        assertEquals(text, IncomingShare.pendingPick.value)

        IncomingShare.dispatchToChat("pk1", text)
        assertNull(IncomingShare.pendingPick.value)
        // Target sbagliato non consuma il payload.
        assertNull(IncomingShare.consumeForChat("pk2"))
        // Target giusto lo consuma una volta sola.
        assertEquals(text, IncomingShare.consumeForChat("pk1"))
        assertNull(IncomingShare.consumeForChat("pk1"))
    }

    @Test
    fun groupDispatchAndClearAll() {
        val text = IncomingShare.SharedPayload.Text("ciao gruppo")
        IncomingShare.dispatchToGroup("grp-1", text)
        assertNull(IncomingShare.consumeForGroup("grp-2"))
        assertEquals(text, IncomingShare.consumeForGroup("grp-1"))
        assertNull(IncomingShare.consumeForGroup("grp-1"))

        IncomingShare.offer(text)
        IncomingShare.clearAll()
        assertNull(IncomingShare.pendingPick.value)
    }
}
