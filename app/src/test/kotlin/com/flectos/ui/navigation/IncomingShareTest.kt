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
    fun rejectsSelfFileProviderAndUnsafeSchemes() {
        val pkg = "com.flectos"
        assertTrue(IncomingShare.isAllowedUri("content", "com.android.providers.media.documents", pkg))
        assertTrue(IncomingShare.isAllowedUri("CONTENT", "com.other.app.fileprovider", pkg))
        assertFalse(IncomingShare.isAllowedUri("file", null, pkg))
        assertFalse(IncomingShare.isAllowedUri("https", "flectos.com", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "com.flectos", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "com.flectos.fileprovider", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "COM.FLECTOS.FILEPROVIDER", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "com.flectos.debug.fileprovider", "com.flectos.debug"))
        assertFalse(IncomingShare.isAllowedUri("content", "0@com.flectos.fileprovider", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "10@COM.FLECTOS.FILEPROVIDER", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", "", pkg))
        assertFalse(IncomingShare.isAllowedUri("content", null, pkg))
    }

    @Test
    fun sanitizesFileNamesAgainstTraversalBidiReservedAndControls() {
        assertEquals("report.pdf", IncomingShare.sanitizeFileName("report.pdf"))
        assertEquals("passwd", IncomingShare.sanitizeFileName("../../etc/passwd"))
        assertFalse(IncomingShare.sanitizeFileName("../../etc/passwd").contains('/'))
        assertEquals("c.txt", IncomingShare.sanitizeFileName("a\\b\\c.txt"))
        assertFalse(IncomingShare.sanitizeFileName("bad\u0000name\n.jpg").contains('\u0000'))
        assertFalse(IncomingShare.sanitizeFileName("bad\u0000name\n.jpg").contains('\n'))
        assertFalse(IncomingShare.sanitizeFileName("safe\u202Egpj.exe").contains('\u202E'))
        assertEquals("_CON.txt", IncomingShare.sanitizeFileName("CON.txt"))
        assertEquals("attachment.bin", IncomingShare.sanitizeFileName("   "))
        assertEquals("attachment.pdf", IncomingShare.sanitizeFileName("...", "application/pdf"))
        assertEquals("attachment.bin", IncomingShare.sanitizeFileName(null))
    }

    @Test
    fun composesSubjectAndTextWithoutDuplicating() {
        assertNull(IncomingShare.composeSharedText(null, null))
        assertNull(IncomingShare.composeSharedText("   ", "  "))
        assertEquals("Report", IncomingShare.composeSharedText("Report", null))
        assertEquals("https://example.org", IncomingShare.composeSharedText(null, "https://example.org"))
        assertEquals("Title\nhttps://example.org", IncomingShare.composeSharedText("Title", "https://example.org"))
        assertEquals("Read Title here", IncomingShare.composeSharedText("Title", "Read Title here"))
    }

    @Test
    fun capsSharedFilesToMaxLimit() {
        val items = (1..15).toList()
        val capped = IncomingShare.capSharedFiles(items)
        assertEquals(IncomingShare.MAX_SHARED_FILES, capped.size)
        assertEquals((1..10).toList(), capped)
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
    fun groupDispatchDriveDispatchAndClearAll() {
        val text = IncomingShare.SharedPayload.Text("ciao gruppo")
        IncomingShare.dispatchToGroup("grp-1", text)
        assertNull(IncomingShare.consumeForGroup("grp-2"))
        assertEquals(text, IncomingShare.consumeForGroup("grp-1"))
        assertNull(IncomingShare.consumeForGroup("grp-1"))

        IncomingShare.dispatchToDrive(emptyList())
        assertNull(IncomingShare.consumeForDrive())

        IncomingShare.offer(text)
        IncomingShare.clearAll()
        assertNull(IncomingShare.pendingPick.value)
        assertNull(IncomingShare.pendingForDrive.value)
    }
}
