package com.flectos.ui.chat

import com.flectos.R
import com.flectos.data.remote.BlossomUploadException
import com.flectos.data.remote.CodiciApi
import com.flectos.util.ErroreUi

internal data class UploadErrorUi(
    val error: ErroreUi,
    val offerStorageUpgrade: Boolean = false,
)

/**
 * Translates Blossom and generic upload exceptions into localized UI errors
 * without leaking raw JSON bodies, and flags quota errors that should offer
 * the storage upgrade modal.
 */
internal object BlossomUploadErrorMapper {

    fun mapUploadException(e: Throwable): UploadErrorUi {
        if (e is BlossomUploadException) {
            return when (e.status) {
                413 -> UploadErrorUi(ErroreUi(R.string.chat_attachment_too_large))
                402 -> UploadErrorUi(
                    error = ErroreUi(R.string.chat_upload_out_of_space),
                    offerStorageUpgrade = true,
                )
                507 -> UploadErrorUi(
                    error = ErroreUi(R.string.api_blossom_free_tier_full),
                    offerStorageUpgrade = true,
                )
                429 -> UploadErrorUi(ErroreUi(R.string.api_blossom_upload_rate_limited))
                null -> UploadErrorUi(ErroreUi(R.string.chat_upload_offline))
                else -> mapBlossomHttpBody(e)
            }
        }
        val detail = e.message?.take(140)?.takeIf { it.isNotBlank() }
        return if (detail != null) {
            UploadErrorUi(ErroreUi(R.string.chat_upload_failed, detail))
        } else {
            UploadErrorUi(ErroreUi(R.string.chat_upload_failed_unknown))
        }
    }

    private fun mapBlossomHttpBody(e: BlossomUploadException): UploadErrorUi {
        val rawBody = e.responseBody ?: extractBodyFromMessage(e.message)
        val parsed = CodiciApi.estrai(rawBody)
        if (parsed != null) {
            return if (parsed.resId != null) {
                UploadErrorUi(
                    error = ErroreUi(parsed.resId, parsed.detail),
                    offerStorageUpgrade = parsed.code == "BLOSSOM_FREE_TIER_FULL",
                )
            } else {
                UploadErrorUi(ErroreUi(R.string.chat_upload_failed, parsed.code))
            }
        }
        val detail = rawBody?.trim()?.take(140)?.takeIf { it.isNotBlank() }
            ?: e.status?.toString()
        return if (detail != null) {
            UploadErrorUi(ErroreUi(R.string.chat_upload_failed, detail))
        } else {
            UploadErrorUi(ErroreUi(R.string.chat_upload_failed_unknown))
        }
    }

    private fun extractBodyFromMessage(message: String?): String? {
        if (message.isNullOrBlank()) return null
        val idx = message.indexOf('{')
        return if (idx >= 0) message.substring(idx) else null
    }
}
