package com.flectos.domain.crypto

import com.flectos.R
import com.flectos.domain.model.NostrEvent
import org.junit.Assert.*
import org.junit.Test

class GroupSignerTimestampTest {
    private fun request(kind: Int) = NostrEvent("", "a".repeat(64), 1_700_000_000L,
        kind, listOf(listOf("g", "group"), listOf("d", "group")), "encrypted", "")

    @Test fun `group metadata and roster refuse earlier or later signer timestamps`() {
        for (kind in listOf(39100, 39101)) for (delta in listOf(-1L, 1L, 90L)) {
            val template = request(kind)
            val error = runCatching { firmaLegata(template, template.copy(createdAt = template.createdAt + delta), template.pubkey) }.exceptionOrNull()
            assertTrue(error is SignerResponseMismatchException)
            error as SignerResponseMismatchException
            assertEquals(MotivoLegame.CREATED_AT, error.motivo)
            assertEquals(R.string.signer_error_group_timestamp, error.messaggio)
        }
    }

    @Test fun `exact group timestamps allow signer client tags`() {
        for (kind in listOf(39100, 39101)) {
            val template = request(kind)
            val signed = template.copy(tags = template.tags + listOf(listOf("client", "signer")))
            assertSame(signed, firmaLegata(template, signed, template.pubkey))
        }
    }

    @Test fun `other kinds retain their existing timestamp compatibility`() {
        for (kind in listOf(13, 14, 1060, 27235)) {
            val template = request(kind)
            val signed = template.copy(createdAt = template.createdAt + 30L)
            assertSame(signed, firmaLegata(template, signed, template.pubkey))
        }
    }
}
