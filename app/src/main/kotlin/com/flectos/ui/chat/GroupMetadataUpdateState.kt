package com.flectos.ui.chat

import com.flectos.R
import com.flectos.domain.crypto.SignerResponseMismatchException
import com.flectos.util.ErroreUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** L'errore di pubblicazione resta visibile fino alla conferma dell'utente. */
internal class GroupMetadataUpdateState {
    private val mutableError = MutableStateFlow<ErroreUi?>(null)
    val error = mutableError.asStateFlow()

    fun dismissError() { mutableError.value = null }

    suspend fun update(operation: suspend () -> Unit) {
        mutableError.value = null
        try {
            operation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SignerResponseMismatchException) {
            mutableError.value = ErroreUi(e.messaggio)
        } catch (_: Exception) {
            // Non promette rollback o consegna atomica: dopo la scrittura locale
            // la pubblicazione può ancora fallire. Nessun dettaglio del signer nei log/UI.
            mutableError.value = ErroreUi(R.string.group_metadata_update_failed)
        }
    }
}
