package com.flectos.domain.settings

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
    )

    data class Exposure(
        val id: String,
        /** Testo breve, mostrato nell'elenco del riepilogo. */
        val label: String,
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
            out += Exposure("avatar-esterni", "Avatar caricati da server esterni")
        }
        if (s.relayDiscovery) {
            out += Exposure("relay-discovery", "Ricerca profili sui relay altrui")
        }
        if (s.showConversationPreview) {
            out += Exposure("anteprima-elenco", "Anteprima dei messaggi in elenco")
        }
        if (isThirdPartyUpload(s.uploadServer, s.ownHost)) {
            out += Exposure("media-terzi", "Media pubblici su un server di terzi")
        }

        // NOTA — voci presenti sul web e non ancora qui, da aggiungere INSIEME
        // alla funzione corrispondente, non prima:
        //   · testo del messaggio nella notifica
        //   · notifiche di tutte le identità
        //   · cifratura at-rest con signer esterno (su Android il DB è sempre
        //     cifrato con SQLCipher, quindi non è un'opzione e non va contata)
        //   · le tre voci delle chiamate (chi può chiamarti, indirizzo di rete)

        return out
    }

    /** Testo del riepilogo. Vuoto = niente da segnalare. */
    fun summary(exposures: List<Exposure>): String = when (exposures.size) {
        0 -> ""
        1 -> "1 impostazione ti espone."
        else -> "${exposures.size} impostazioni ti espongono."
    }
}
