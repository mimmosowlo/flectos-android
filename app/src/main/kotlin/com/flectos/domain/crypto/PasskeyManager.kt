package com.flectos.domain.crypto

import android.app.Activity
import android.os.Build
import android.util.Log
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.flectos.data.remote.PasskeyRelayBackup
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

sealed interface PasskeyLoginResult {
    data class Success(val privkeyHex: String, val pubkeyHex: String) : PasskeyLoginResult
    data object Cancelled : PasskeyLoginResult
    data object NoCredential : PasskeyLoginResult
    data object PrfUnsupported : PasskeyLoginResult
    data object BackupMissing : PasskeyLoginResult
    data object DecryptFailed : PasskeyLoginResult
    data object Error : PasskeyLoginResult
}

sealed interface PasskeyEnrollResult {
    data object Success : PasskeyEnrollResult
    data object Cancelled : PasskeyEnrollResult
    data object PrfUnsupported : PasskeyEnrollResult
    data object RelayPublishFailed : PasskeyEnrollResult
    data object Error : PasskeyEnrollResult
}

/**
 * Coordina Android Credential Manager (Passkey WebAuthn + estensione PRF) con
 * [PasskeyCrypto] e [PasskeyRelayBackup] (`kind:30078` interoperabile col Web).
 *
 * - Su Android 14+ (API 34+) funziona nativamente anche nelle varianti FOSS con
 *   provider di sistema (Proton Pass, Bitwarden, KeePassDX).
 * - Su Android 9–13 nelle varianti Play usa il bridge Play Services.
 */
@Singleton
class PasskeyManager @Inject constructor(
    private val keyManager: KeyManager,
    private val relayBackup: PasskeyRelayBackup,
) {
    private companion object {
        const val TAG = "PasskeyManager"
    }

    /** True sui dispositivi che supportano Jetpack Credential Manager (Android 9+). */
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    /**
     * Accesso con Passkey (discoverable, RP ID `flectos.com`):
     * 1. Credential Manager restituisce `userHandle` (= pubkey Nostr) + output PRF (32 byte).
     * 2. Scarica e verifica il backup cifrato `kind:30078` dai relay.
     * 3. Decifra la `nsec` e verifica che derivi esattamente `userHandle`.
     * 4. Se il blob era v1 (legacy), lo ri-avvolge silenziosamente a v2 (best-effort).
     */
    suspend fun loginWithPasskey(activity: Activity): PasskeyLoginResult {
        if (!isSupported) return PasskeyLoginResult.PrfUnsupported
        val cm = CredentialManager.create(activity)
        val req = GetCredentialRequest(
            listOf(GetPublicKeyCredentialOption(PasskeyCrypto.buildGetRequestJson()))
        )
        val assertion = try {
            val res = cm.getCredential(activity, req)
            val cred = res.credential as? PublicKeyCredential
                ?: return PasskeyLoginResult.Error
            PasskeyCrypto.parseGetResponse(cred.authenticationResponseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (_: GetCredentialCancellationException) {
            return PasskeyLoginResult.Cancelled
        } catch (_: NoCredentialException) {
            return PasskeyLoginResult.NoCredential
        } catch (e: GetCredentialException) {
            Log.w(TAG, "getCredential fallito: ${e.type} - ${e.message}")
            return PasskeyLoginResult.Error
        } catch (e: Exception) {
            Log.w(TAG, "parse getCredential fallito", e)
            return PasskeyLoginResult.Error
        }

        val prf = assertion.prfOutput ?: return PasskeyLoginResult.PrfUnsupported
        val pubkey = assertion.userHandlePubkeyHex ?: return PasskeyLoginResult.Error

        val blob = relayBackup.fetchBackup(pubkey) ?: return PasskeyLoginResult.BackupMissing
        val privkeyHex = try {
            PasskeyCrypto.decryptPrivkey(prf, blob)
        } catch (e: Exception) {
            Log.w(TAG, "decifratura backup passkey fallita", e)
            return PasskeyLoginResult.DecryptFailed
        }

        // Difesa in profondita': la privkey decifrata DEVE derivare la pubkey nello userHandle.
        val derivedPub = runCatching { keyManager.derivePublicKey(privkeyHex) }.getOrNull()
        if (!derivedPub.equals(pubkey, ignoreCase = true)) {
            Log.w(TAG, "pubkey derivata non coincide con userHandle")
            return PasskeyLoginResult.DecryptFailed
        }

        // Auto-migrazione v1 → v2 (parita' web FL-10): best-effort, non blocca il login.
        if (PasskeyCrypto.needsRewrap(blob)) {
            runCatching {
                val upgraded = PasskeyCrypto.encryptPrivkey(
                    prfOutput = prf,
                    privkeyHex = privkeyHex,
                    credentialIdB64 = assertion.credentialIdB64,
                    loginMethod = blob.loginMethod ?: "nsec",
                )
                relayBackup.publishBackup(upgraded, pubkey, privkeyHex)
            }
        }

        return PasskeyLoginResult.Success(privkeyHex = privkeyHex, pubkeyHex = pubkey)
    }

    /**
     * Registra una nuova Passkey su `flectos.com` per l'identità attiva (solo chiavi locali)
     * e pubblica il backup cifrato v2 (`kind:30078`) sui relay per il login da Web/iOS/Android.
     */
    suspend fun enrollPasskey(activity: Activity): PasskeyEnrollResult {
        if (!isSupported) return PasskeyEnrollResult.PrfUnsupported
        val pubkey = keyManager.getPublicKeyHex() ?: return PasskeyEnrollResult.Error
        val privkey = keyManager.getPrivateKeyHex() ?: return PasskeyEnrollResult.Error

        val cm = CredentialManager.create(activity)
        val reg = try {
            val createReq = CreatePublicKeyCredentialRequest(
                PasskeyCrypto.buildCreateRequestJson(pubkey)
            )
            val createRes = cm.createCredential(activity, createReq) as? CreatePublicKeyCredentialResponse
                ?: return PasskeyEnrollResult.Error
            PasskeyCrypto.parseCreateResponse(createRes.registrationResponseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (_: CreateCredentialCancellationException) {
            return PasskeyEnrollResult.Cancelled
        } catch (e: CreateCredentialNoCreateOptionException) {
            Log.w(TAG, "nessun provider passkey disponibile: ${e.message}")
            return PasskeyEnrollResult.PrfUnsupported
        } catch (e: CreateCredentialException) {
            Log.w(TAG, "createCredential fallito: ${e.type} - ${e.message}")
            return PasskeyEnrollResult.Error
        } catch (e: Exception) {
            Log.w(TAG, "parse createCredential fallito", e)
            return PasskeyEnrollResult.Error
        }

        // Alcuni autenticatore non restituiscono il PRF al create(): eseguiamo una get() mirata.
        val prf: ByteArray = reg.prfOutput ?: try {
            val getReq = GetCredentialRequest(
                listOf(
                    GetPublicKeyCredentialOption(
                        PasskeyCrypto.buildGetRequestJson(listOf(reg.credentialIdB64Url))
                    )
                )
            )
            val getRes = cm.getCredential(activity, getReq)
            val cred = getRes.credential as? PublicKeyCredential
                ?: return PasskeyEnrollResult.PrfUnsupported
            PasskeyCrypto.parseGetResponse(cred.authenticationResponseJson).prfOutput
                ?: return PasskeyEnrollResult.PrfUnsupported
        } catch (e: CancellationException) {
            throw e
        } catch (_: GetCredentialCancellationException) {
            return PasskeyEnrollResult.Cancelled
        } catch (e: Exception) {
            Log.w(TAG, "get() post-create per PRF fallito", e)
            return PasskeyEnrollResult.PrfUnsupported
        }

        val blob = PasskeyCrypto.encryptPrivkey(
            prfOutput = prf,
            privkeyHex = privkey,
            credentialIdB64 = reg.credentialIdB64,
            loginMethod = "nsec",
        )
        val published = relayBackup.publishBackup(blob, pubkey, privkey)
        return if (published) PasskeyEnrollResult.Success else PasskeyEnrollResult.RelayPublishFailed
    }
}
