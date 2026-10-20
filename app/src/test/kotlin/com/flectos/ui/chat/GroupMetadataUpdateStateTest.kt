package com.flectos.ui.chat

import com.flectos.R
import com.flectos.domain.crypto.MotivoLegame
import com.flectos.domain.crypto.SignerResponseMismatchException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GroupMetadataUpdateStateTest {
    @Test fun `a refused group timestamp remains visible until dismissed`() = runBlocking {
        val state = GroupMetadataUpdateState()
        state.update { throw SignerResponseMismatchException(R.string.signer_error_group_timestamp, MotivoLegame.CREATED_AT) }
        assertEquals(R.string.signer_error_group_timestamp, state.error.value?.messaggio)
        assertNull(state.error.value?.dettaglio)
        state.dismissError()
        assertNull(state.error.value)
    }

    @Test fun `retry success clears the previous error`() = runBlocking {
        val state = GroupMetadataUpdateState()
        state.update { error("network error") }
        assertEquals(R.string.group_metadata_update_failed, state.error.value?.messaggio)
        state.update { }
        assertNull(state.error.value)
    }

    @Test fun `untrusted exception text never becomes the visible error`() = runBlocking {
        val state = GroupMetadataUpdateState()
        state.update { error("private signer payload") }
        assertEquals(R.string.group_metadata_update_failed, state.error.value?.messaggio)
        assertNull(state.error.value?.dettaglio)
    }

    @Test fun `cancellation is propagated without reporting an operation failure`() = runBlocking {
        val state = GroupMetadataUpdateState()
        val result = runCatching { state.update { throw CancellationException("cancelled") } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertNull(state.error.value)
    }
}
