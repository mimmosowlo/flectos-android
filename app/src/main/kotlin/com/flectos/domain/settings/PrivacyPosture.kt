package com.flectos.domain.settings

import androidx.annotation.StringRes
import com.flectos.R
import com.flectos.data.local.CallsAllowFrom

/**
 * Quali impostazioni, COM'È CONFIGURATA ADESSO l'app, espongono qualcosa.
 *
 * Gemello di `src/lib/settings/privacyPosture.ts` sul web.
 *
 * È la fonte unica sia per il riepilogo in cima alle Impostazioni sia per la
 * marcatura delle singole righe. Tenerle separate significherebbe che prima o
 * poi il riepilogo dice "3" mentre le righe marcate sono 2 — e in una schermata
 * che esiste per rispondere a «sono esposto?», un conteggio che non torna è
 * peggio del non averlo.
 *
 * Oggetto PURO: prende uno snapshot dei valori, non conosce repository né
 * ViewModel.
 *
 * REGOLA per aggiungere una voce: deve essere una condizione REVERSIBILE
 * dall'utente. Una cosa che espone e non si può cambiare non va qui — terrebbe
 * il contatore perennemente acceso, e un avviso che non si spegne mai smette di
 * essere letto.
 */
object PrivacyPosture {

    data class Input(
        val showExternalAvatars: Boolean,
        val showConversationPreview: Boolean,
        val relayDiscovery: Boolean,
        val uploadServer: String,
        /**
         * Host considerato "proprio". Un server di upload sotto il nostro
         * dominio non è un terzo: chi se lo self-hosta carica comunque in
         * chiaro, ma verso una macchina sua.
         */
        val ownHost: String,
        val notificationsEnabled: Boolean = false,
        val notificationShowsText: Boolean = false,
        val callsEnabled: Boolean = false,
        val callsAllowFrom: CallsAllowFrom = CallsAllowFrom.CONTACTS,
        val callsForceRelay: Boolean = false,
        val callsRelayStrangers: Boolean = true,
        val callsRelayAvailable: Boolean? = null,
    )

    /** Canonical categories matching Web SettingsPanel tab order. */
    enum class SettingsCategory { PRIVACY, CALLS, NETWORK, STORAGE, INFO }

    data class Exposure(
        val id: String,
        /** Testo breve, mostrato nell'elenco del riepilogo. */
        @StringRes val labelRes: Int,
        /** Categoria Impostazioni in cui l'utente può correggere questa voce. */
        val category: SettingsCategory,
    )

    /**
     * Host di un URL, senza `android.net.Uri`: quello restituisce null fuori da
     * un ambiente Android, e legarcelo renderebbe non testabile l'unico modulo
     * di questa funzione che ha senso testare.
     */
    fun hostOf(url: String): String? =
        Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://([^/?#:]+)").find(url.trim())?.groupValues?.get(1)

    fun isThirdPartyUpload(uploadServer: String, ownHost: String): Boolean {
        if (uploadServer.isBlank() || ownHost.isBlank()) return false
        // URL non interpretabile: non si può affermare che sia di terzi. Meglio
        // non segnalare che segnalare a caso — un falso positivo insegna a
        // ignorare l'avviso.
        val host = hostOf(uploadServer) ?: return false
        return !host.equals(ownHost, ignoreCase = true)
    }

    fun list(s: Input): List<Exposure> {
        val out = mutableListOf<Exposure>()

        if (s.showExternalAvatars) {
            out += Exposure("avatar-esterni", R.string.settings_posture_avatars, SettingsCategory.PRIVACY)
        }
        if (s.relayDiscovery) {
            out += Exposure("relay-discovery", R.string.settings_posture_relay_discovery, SettingsCategory.PRIVACY)
        }
        if (s.showConversationPreview) {
            out += Exposure("anteprima-elenco", R.string.settings_privacy_preview, SettingsCategory.PRIVACY)
        }
        if (s.notificationsEnabled && s.notificationShowsText) {
            out += Exposure("notifica-testo", R.string.settings_posture_notification_text, SettingsCategory.NETWORK)
        }
        if (isThirdPartyUpload(s.uploadServer, s.ownHost)) {
            out += Exposure("media-terzi", R.string.settings_posture_third_party, SettingsCategory.STORAGE)
        }
        if (s.callsEnabled) {
            if (s.callsAllowFrom == CallsAllowFrom.EVERYONE) {
                out += Exposure("chiamate-chiunque", R.string.settings_posture_calls_anyone, SettingsCategory.CALLS)
            }
            val protetto =
                s.callsRelayAvailable != false && (s.callsForceRelay || s.callsRelayStrangers)
            if (!protetto) {
                out += Exposure("chiamate-ip", R.string.settings_posture_calls_ip, SettingsCategory.CALLS)
            }
        }

        // NOTA — voci presenti sul web e non applicabili/assenti qui:
        //   · notifiche di tutte le identità (Android non ha push multi-account)
        //   · cifratura at-rest con signer esterno (su Android il DB è sempre
        //     cifrato con SQLCipher, quindi non è un'opzione e non va contata)

        return out
    }

    /** Testo del riepilogo. Vuoto = niente da segnalare. */
    /**
     * Quante impostazioni espongono, non la frase che lo dice.
     *
     * La frase e' un `<plurals>` e si risolve dove c'e' un `Context`: qui no, e
     * un `if (n == 1)` scritto a mano e' proprio cio' che il GLOSSARIO §3
     * vieta. Il caso zero lo gestisce gia' il banner, che ha un testo suo.
     */
    fun exposureCount(exposures: List<Exposure>): Int = exposures.size
}
