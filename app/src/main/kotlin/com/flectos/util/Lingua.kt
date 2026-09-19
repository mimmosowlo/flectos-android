package com.flectos.util

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * La lingua dell'interfaccia.
 *
 * non c'e' uno store nostro, e non e' una dimenticanza: la preferenza ha GIA'
 * un proprietario, ed e' il sistema. Da Android 13 (API 33) la lingua per-app
 * la conserva il framework; sotto, la conserva appcompat nelle sue
 * SharedPreferences — a patto che il servizio `AppLocalesMetadataHolderService`
 * sia dichiarato nel manifest con `autoStoreLocales=true` (vedi
 * AndroidManifest.xml). Tenerne una seconda copia in DataStore significherebbe
 * due fonti di verita' che possono divergere: l'utente cambia la lingua dal
 * menu di sistema (API 33+), e la nostra copia rimane indietro.
 *
 * `corrente()` risponde quindi a una domanda sola, "cosa ha scelto l'utente?",
 * e risponde `null` quando non ha scelto niente e l'app segue il sistema. E'
 * la separazione che il sito chiama «il percorso decide la lingua della
 * pagina, la preferenza resta dell'utente»: qui il "percorso" e' la lingua del
 * telefono.
 */
object Lingua {

    /** L'app segue la lingua del sistema. Non e' una lingua, e' l'assenza di scelta. */
    const val SISTEMA = ""

    const val INGLESE = "en"
    const val ITALIANO = "it"

    /**
     * Le lingue che l'app parla davvero.
     *
     * Deve restare allineata alle cartelle `values-*`: dichiarare qui una
     * lingua senza dizionario la farebbe scegliere all'utente e non
     * cambierebbe una parola a schermo. Il test di parita' lo verifica.
     */
    val SUPPORTATE = listOf(INGLESE, ITALIANO)

    /**
     * Applica la scelta.
     *
     * `AppCompatDelegate` ricrea da solo l'Activity quando la lingua cambia, e
     * questo e' il motivo per cui non serve notificare niente a mano: i
     * `stringResource` si rileggono al ricrearsi della composizione. Su API < 33
     * appcompat fa la stessa cosa per conto suo, quindi il percorso e' uno solo.
     *
     * Un tag non supportato viene applicato lo stesso dal framework (che
     * risolverebbe le risorse nella lingua di default): qui si filtra, cosi' la
     * scelta resta una delle due dichiarate.
     */
    fun applica(tag: String?) {
        val scelta = when {
            tag.isNullOrBlank() -> LocaleListCompat.getEmptyLocaleList()
            tag !in SUPPORTATE -> {
                // Non si applica una lingua che non esiste: si torna al sistema,
                // che e' l'unico stato onesto.
                LocaleListCompat.getEmptyLocaleList()
            }
            else -> LocaleListCompat.forLanguageTags(tag)
        }
        AppCompatDelegate.setApplicationLocales(scelta)
    }

    /**
     * La lingua scelta dall'utente, o `null` se segue il sistema.
     *
     * `getApplicationLocales()` restituisce una LISTA (Android ne permette piu'
     * di una, con fallback). Noi ne impostiamo sempre una sola, ma la lista
     * puo' arrivare popolata anche dal sistema su API 33+: si prende la prima,
     * che e' quella con priorita' massima.
     */
    fun corrente(): String? {
        val tag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (tag.isBlank()) return null
        return tag.substringBefore(',')
    }

    /** Codice ISO a due lettere della lingua attualmente in uso, per i test e la diagnostica. */
    fun effettiva(): String =
        corrente() ?: java.util.Locale.getDefault().language
}
