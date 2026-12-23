package com.flectos.util

import com.flectos.domain.crypto.AmberCryptoProvider
import com.flectos.domain.crypto.AmberSignerManager
import com.flectos.domain.crypto.GroupCryptoService
import com.flectos.domain.crypto.KeyManager
import com.flectos.domain.crypto.KeystoreSecretCrypto
import com.flectos.domain.crypto.MediaCrypto
import com.flectos.domain.crypto.Nip17
import com.flectos.domain.crypto.Nip44
import com.flectos.domain.crypto.Nip46SignerManager
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SafeMimeTest {

    @Test
    fun `sanitize allows safe media and downgrades active or unknown types to octet-stream`() {
        assertEquals("image/png", SafeMime.sanitize("IMAGE/PNG; charset=utf-8"))
        assertEquals("audio/mpeg", SafeMime.sanitize("audio/mpeg"))
        assertEquals("video/mp4", SafeMime.sanitize("video/mp4"))
        assertEquals("application/pdf", SafeMime.sanitize("application/pdf"))
        assertEquals("text/plain", SafeMime.sanitize("text/plain"))

        assertEquals(SafeMime.OCTET, SafeMime.sanitize("image/svg+xml"))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize("text/html"))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize("application/javascript"))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize("application/zip"))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize("application/x-7z-compressed"))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize(null))
        assertEquals(SafeMime.OCTET, SafeMime.sanitize("invalid"))
    }

    @Test
    fun `normalizeDeclared preserves valid arbitrary MIME types and falls back to octet-stream`() {
        assertEquals("application/octet-stream", SafeMime.normalizeDeclared(null))
        assertEquals("application/octet-stream", SafeMime.normalizeDeclared(""))
        assertEquals("application/octet-stream", SafeMime.normalizeDeclared("   "))
        assertEquals("application/octet-stream", SafeMime.normalizeDeclared("*/*"))
        assertEquals("application/octet-stream", SafeMime.normalizeDeclared("garbage"))
        assertEquals(
            "application/x-7z-compressed",
            SafeMime.normalizeDeclared("Application/X-7Z-Compressed; version=1"),
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            SafeMime.normalizeDeclared("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        )
    }

    @Test
    fun `mediaCategory separates safe inline previews from file downloads`() {
        assertEquals("image", SafeMime.mediaCategory("image/png"))
        assertEquals("audio", SafeMime.mediaCategory("audio/ogg"))
        assertEquals("video", SafeMime.mediaCategory("video/webm"))

        assertEquals("file", SafeMime.mediaCategory("image/svg+xml"))
        assertEquals("file", SafeMime.mediaCategory("image/tiff"))
        assertEquals("file", SafeMime.mediaCategory("video/x-msvideo"))
        assertEquals("file", SafeMime.mediaCategory("audio/midi"))
        assertEquals("file", SafeMime.mediaCategory("application/pdf"))
        assertEquals("file", SafeMime.mediaCategory("text/plain"))
        assertEquals("file", SafeMime.mediaCategory("text/html"))
        assertEquals("file", SafeMime.mediaCategory("application/zip"))
        assertEquals("file", SafeMime.mediaCategory("application/octet-stream"))
    }

    @Test
    fun `startsAsMarkup and effectiveMime downgrade disguised SVG images`() {
        val svgWithBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "  <svg onload=\"alert(1)\"></svg>".toByteArray()
        assertTrue(SafeMime.startsAsMarkup(svgWithBom))
        assertEquals(SafeMime.OCTET, SafeMime.effectiveMime("image/png", svgWithBom))
        assertEquals("file", SafeMime.mediaCategory(SafeMime.effectiveMime("image/png", svgWithBom)))

        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertFalse(SafeMime.startsAsMarkup(pngHeader))
        assertEquals("image/png", SafeMime.effectiveMime("image/png", pngHeader))
    }

    @Test
    fun `sanitizeFileName neutralizes traversal, controls, BiDi spoofing, dotfiles and reserved names`() {
        assertEquals("passwd", SafeMime.sanitizeFileName("../../etc/passwd"))
        assertEquals("report.pdf", SafeMime.sanitizeFileName("C:\\secret\\report.pdf"))
        assertEquals("evilname.zip", SafeMime.sanitizeFileName("evil\u0000name\n.zip"))
        assertEquals("invoicefdp.exe", SafeMime.sanitizeFileName("invoice\u202efdp.exe"))
        assertEquals("htaccess", SafeMime.sanitizeFileName(".htaccess"))
        assertEquals("hidden.txt", SafeMime.sanitizeFileName("...hidden.txt"))
        assertEquals("a_b_c_d_e_f_g_h.bin", SafeMime.sanitizeFileName("a:b*c?d\"e<f>g|h.bin"))
        assertEquals("_CON.txt", SafeMime.sanitizeFileName("CON.txt"))
        assertEquals("_nul", SafeMime.sanitizeFileName("nul"))
        assertEquals("evil.exe", SafeMime.sanitizeFileName("evil.exe."))
        assertEquals("report.pdf", SafeMime.sanitizeFileName("report.pdf..."))
        assertEquals("_CON .txt", SafeMime.sanitizeFileName("CON .txt"))
        assertEquals("_NUL .doc", SafeMime.sanitizeFileName("NUL   .doc"))
        assertEquals("fattura.pdf.exe", SafeMime.sanitizeFileName("fattura.p\u200Bdf.exe"))
        assertEquals("doc.exe", SafeMime.sanitizeFileName("doc.\uFEFFexe"))
        assertEquals("soft.bat", SafeMime.sanitizeFileName("soft\u00AD.bat"))

        val longName = "a".repeat(180) + ".archive"
        val truncated = SafeMime.sanitizeFileName(longName)
        assertTrue(truncated.length <= 120)
        assertTrue(truncated.endsWith(".archive"))

        assertEquals("attachment.pdf", SafeMime.sanitizeFileName("", "application/pdf"))
        assertEquals("attachment.7z", SafeMime.sanitizeFileName("   ", "application/x-7z-compressed"))
        assertEquals("attachment.bin", SafeMime.sanitizeFileName("...", "application/unknown-type"))
    }

    @Test
    fun `isRiskyExtension flags risky extensions and MIME types across spoofed names while allowing benign files`() {
        val riskyCases = listOf(
            "invoice.pdf.exe" to "application/pdf",
            "setup.msi" to null,
            "dropper.bat" to "text/plain",
            "script.cmd" to null,
            "shell.ps1" to null,
            "payload.apk" to "application/octet-stream",
            "tool.sh" to "application/octet-stream",
            "installer.dmg" to null,
            "disk.iso" to null,
            "page.html" to "text/plain",
            "vector.svg" to "image/png",
            "macro.docm" to "application/octet-stream",
            "sheet.xlsm" to null,
            "evil.exe." to null,
            "fattura.p\u200Bdf.exe" to null,
            "invoice\u202efdp.exe" to null,
            "innocent.bin" to "application/vnd.android.package-archive",
            "innocent.txt" to "text/html",
            "innocent.png" to "image/svg+xml",
            "innocent.bin" to "application/x-msdownload",
        )
        for ((name, mime) in riskyCases) {
            assertTrue("$name ($mime)", SafeMime.isRiskyExtension(name, mime))
        }

        val benignCases = listOf(
            "report.pdf" to "application/pdf",
            "photo.jpg" to "image/jpeg",
            "clip.mp4" to "video/mp4",
            "voice.ogg" to "audio/ogg",
            "notes.txt" to "text/plain",
            "archive.zip" to "application/zip",
            "backup.7z" to "application/x-7z-compressed",
            "document.docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "blob.bin" to "application/octet-stream",
        )
        for ((name, mime) in benignCases) {
            assertFalse("$name ($mime)", SafeMime.isRiskyExtension(name, mime))
        }
    }

    @Test
    fun `MediaCrypto decrypts deterministic cross-client vector, handles empty files and rejects invalid inputs`() {
        val mediaCrypto = MediaCrypto()
        val keyHex = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        val nonceHex = "a0a1a2a3a4a5a6a7a8a9aaab"
        val ctHex = "8074194e31a471920117e8a07457a3b219c93764bfd63618fd6d4eeb1ac5012ca4473727a2621fb4327de75011f314620bba"
        val ctBytes = ctHex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val sha256Hex = "ee15324766c2f86044ed10e46e6b8025d3d5ab0498b5eeabaae93b9135b99f83"

        assertEquals(sha256Hex, mediaCrypto.sha256Hex(ctBytes))
        assertEquals(
            "flectos-cross-client-attachment-v1",
            String(mediaCrypto.decrypt(ctBytes, keyHex, nonceHex, sha256Hex), Charsets.UTF_8),
        )

        val payload = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        val enc = mediaCrypto.encrypt(payload, "", "../../backup\u202e.7z")
        assertEquals(SafeMime.OCTET, enc.meta.fileType)
        assertEquals("backup.7z", enc.meta.fileName)
        assertArrayEquals(
            payload,
            mediaCrypto.decrypt(enc.ciphertext, enc.meta.decryptionKey, enc.meta.decryptionNonce, enc.meta.hash),
        )

        val encEmpty = mediaCrypto.encrypt(ByteArray(0), SafeMime.OCTET, "empty.bin")
        assertEquals(0L, encEmpty.meta.size)
        assertEquals(
            0,
            mediaCrypto.decrypt(encEmpty.ciphertext, encEmpty.meta.decryptionKey, encEmpty.meta.decryptionNonce, encEmpty.meta.hash).size,
        )

        try {
            mediaCrypto.decrypt(ctBytes, "short", nonceHex, sha256Hex)
            fail("Expected IllegalArgumentException for malformed key")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            mediaCrypto.decrypt(ctBytes, keyHex, "00".repeat(4), sha256Hex)
            fail("Expected IllegalArgumentException for malformed nonce")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        try {
            mediaCrypto.decrypt(ctBytes, keyHex, nonceHex, "00".repeat(32))
            fail("Expected IllegalArgumentException for hash mismatch")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `Nip17 kind 15 gift wrap roundtrips file metadata and ignores blank file names`() {
        val crypto = Nip44()
        val context = RuntimeEnvironment.getApplication()
        val keys = KeyManager(context, KeystoreSecretCrypto())
        val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
        val nip46 = Nip46SignerManager(keys, crypto, OkHttpClient())
        val nip17 = Nip17(crypto, keys, amber, nip46)
        val fixture = JsonParser.parseReader(
            javaClass.getResourceAsStream("/giftwrap-golden.json")!!.bufferedReader(),
        ).asJsonObject
        val me = fixture.getAsJsonObject("mittente")
        val sec = me["sec"].asString
        val pub = me["pub"].asString

        val meta = Nip17.FileMeta(
            fileType = "application/x-7z-compressed",
            decryptionKey = "aa".repeat(32),
            decryptionNonce = "bb".repeat(12),
            hash = "cc".repeat(32),
            size = 2048L,
            fileName = "../../evil\u202e.7z",
        )
        val pair = nip17.createGiftWraps("https://flectos.com/blossom/x", sec, pub, pub, file = meta)
        val unwrapped = nip17.unwrapGiftWrap(pair.toSelf, sec)
        assertEquals(15, unwrapped.kind)
        assertEquals("application/x-7z-compressed", unwrapped.file?.fileType)
        assertEquals("evil.7z", unwrapped.file?.fileName)
        assertEquals(2048L, unwrapped.file?.size)

        val blankPair = nip17.createGiftWraps(
            "https://flectos.com/blossom/y",
            sec,
            pub,
            pub,
            file = meta.copy(fileName = "   "),
        )
        val unwrappedBlank = nip17.unwrapGiftWrap(blankPair.toSelf, sec)
        assertNull(unwrappedBlank.file?.fileName)

        val missingPair = nip17.createGiftWraps(
            "https://flectos.com/blossom/z",
            sec,
            pub,
            pub,
            file = meta.copy(fileName = null),
        )
        val unwrappedMissing = nip17.unwrapGiftWrap(missingPair.toSelf, sec)
        assertNull(unwrappedMissing.file?.fileName)
    }

    @Test
    fun `extensionBadge and formatSize produce concise labels`() {
        assertEquals("GZ", SafeMime.extensionBadge("archive.tar.gz", "application/gzip"))
        assertEquals("PDF", SafeMime.extensionBadge("noext", "application/pdf"))
        assertEquals("BIN", SafeMime.extensionBadge("noext", "application/octet-stream"))
        assertEquals("512 B", SafeMime.formatSize(512L))
        assertEquals("2.0 KB", SafeMime.formatSize(2048L))
        assertEquals("3.00 MB", SafeMime.formatSize(3L * 1024L * 1024L))
    }

    @Test
    fun `GroupCryptoService roundtrips fileName and size and handles legacy envelopes`() {
        val crypto = Nip44()
        val context = RuntimeEnvironment.getApplication()
        val keys = KeyManager(context, KeystoreSecretCrypto())
        val amber = AmberSignerManager(AmberCryptoProvider(context, keys), keys)
        val nip46 = Nip46SignerManager(keys, crypto, OkHttpClient())
        val service = GroupCryptoService(crypto, Nip17(crypto, keys, amber, nip46))
        val meta = Nip17.FileMeta(
            fileType = "application/x-7z-compressed",
            decryptionKey = "aa".repeat(32),
            decryptionNonce = "bb".repeat(12),
            hash = "cc".repeat(32),
            size = 4096L,
            fileName = "../../evil\u202e.7z",
        )
        val encoded = service.encodeGroupFileContent("https://flectos.com/blossom/x", meta)
        val decoded = service.parseGroupContent(encoded)
        assertEquals("application/x-7z-compressed", decoded.file?.fileType)
        assertEquals("evil.7z", decoded.file?.fileName)
        assertEquals(4096L, decoded.file?.size)

        val legacy = """{"__flectosFile":1,"url":"https://flectos.com/blossom/y","file":{"fileType":"","encryptionAlgorithm":"aes-gcm","decryptionKey":"${"aa".repeat(32)}","decryptionNonce":"${"bb".repeat(12)}","hash":"${"cc".repeat(32)}"}}"""
        val decodedLegacy = service.parseGroupContent(legacy)
        assertEquals("application/octet-stream", decodedLegacy.file?.fileType)
        assertNull(decodedLegacy.file?.fileName)
    }
}
