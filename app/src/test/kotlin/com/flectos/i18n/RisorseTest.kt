package com.flectos.i18n

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import android.app.NotificationManager
import com.flectos.R
import com.flectos.data.notifications.NotificationHelper
import com.flectos.data.remote.CodiciApi
import com.flectos.util.Lingua
import com.flectos.util.TestAndroidKeyStoreRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Rete 3: le risorse VERE, caricate dal sistema.
 *
 * Le altre due reti leggono gli XML come testo. Questa carica il pacchetto di
 * risorse e chiede le stringhe a `getString`, come fa l'app: e' l'unico modo di
 * accorgersi di un dizionario che *sembra* giusto e non e' agganciato — una
 * chiave scritta nel file sbagliato, un `values-it` che AAPT non vede, un
 * `<plurals>` senza la forma `other`.
 *
 * PERCHE' NON UN EMULATORE. La verifica a schermo «vera» (avviare l'app,
 * cambiare lingua dal selettore, fotografare) richiede un emulatore, e in
 * questo ambiente non c'e' `/dev/kvm`: senza accelerazione hardware l'emulatore
 * x86_64 gira in emulazione pura e resta bloccato all'avvio («detected a hanging
 * thread 'QEMU2 CPU0 thread'»). Provato, non ipotizzato. Questa rete copre la
 * parte che si puo' coprire senza: risoluzione delle risorse, plurali, e il
 * percorso di cambio lingua. Quello che NON copre e' l'aspetto: se una frase
 * inglese e' troppo lunga per il suo pulsante, qui non si vede.
 */
@RunWith(RobolectricTestRunner::class)
// SDK 34 e non 36: Robolectric rifiuta il 36 con Java 17 («Android SDK 36
// requires Java 21»), e in questo ambiente il 21 c'e' senza `javac`. Le
// risorse che questi test caricano sono le stesse in tutte le versioni.
@Config(sdk = [34])
class RisorseTest {

    @get:Rule
    val keyStoreRule = TestAndroidKeyStoreRule()

    private val contesto: Context = RuntimeEnvironment.getApplication()

    @After
    fun ripristina() {
        // La lingua e' stato globale del processo: senza ripristino, un test
        // che cambia lingua ne influenza un altro, e l'ordine di esecuzione
        // diventa parte del risultato.
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
    }

    /** Tutte le chiavi di `R.string` e `R.plurals`, per riflessione. */
    private fun chiaviStringa(): List<Pair<String, Int>> =
        R.string::class.java.fields.map { it.name to it.getInt(null) }

    private fun chiaviPlurale(): List<Pair<String, Int>> =
        R.plurals::class.java.fields.map { it.name to it.getInt(null) }

    /**
     * Ogni chiave risolve in ENTRAMBE le lingue, e nessuna e' vuota.
     *
     * E' il controllo che il test sui dizionari non puo' fare: lui confronta due
     * file, questo chiede al sistema. Una chiave che esiste nell'XML e non
     * risolve — per un refuso nel nome della risorsa, o perche' AAPT l'ha
     * scartata — qui diventa un fallimento con il nome della chiave.
     */
    @Test
    @Config(qualifiers = "en")
    fun `ogni chiave risolve in inglese e non e' vuota`() {
        val vuote = chiaviStringa().filter { contesto.getString(it.second).isBlank() }.map { it.first }
        assertEquals("Chiavi inglesi vuote", emptyList<String>(), vuote)
    }

    @Test
    @Config(qualifiers = "it")
    fun `ogni chiave risolve in italiano e non e' vuota`() {
        val vuote = chiaviStringa().filter { contesto.getString(it.second).isBlank() }.map { it.first }
        assertEquals("Chiavi italiane vuote", emptyList<String>(), vuote)
    }

    /**
     * Ogni plurale ha la forma `other`, in entrambe le lingue.
     *
     * `other` e' l'unica forma che Android pretende: senza, `getQuantityString`
     * lancia per qualunque numero che non sia `one`. Un `<plurals>` con la sola
     * forma `one` si scrive in trenta secondi e si scopre in produzione.
     */
    @Test
    @Config(qualifiers = "en")
    fun `ogni plurale ha la forma other in inglese`() {
        for ((nome, id) in chiaviPlurale()) {
            val testo = contesto.resources.getQuantityString(id, 5, 5)
            assertTrue("$nome: forma 'other' vuota o assente", testo.isNotBlank())
            assertTrue("$nome: il numero non compare in «$testo»", testo.contains("5"))
        }
    }

    @Test
    @Config(qualifiers = "it")
    fun `ogni plurale ha la forma other in italiano`() {
        for ((nome, id) in chiaviPlurale()) {
            val testo = contesto.resources.getQuantityString(id, 5, 5)
            assertTrue("$nome: forma 'other' vuota o assente", testo.isNotBlank())
            assertTrue("$nome: il numero non compare in «$testo»", testo.contains("5"))
        }
    }

    /**
     * La forma singolare, dove esiste, non dice «1 membri».
     *
     * Non si puo' sapere per quali lingue `one` esista senza chiederlo: per
     * l'inglese e l'italiano esiste sempre, e la differenza fra le due forme e'
     * il motivo per cui i plurali esistono.
     */
    @Test
    @Config(qualifiers = "it")
    fun `il singolare italiano e' diverso dal plurale`() {
        for ((nome, id) in chiaviPlurale()) {
            val uno = contesto.resources.getQuantityString(id, 1, 1)
            val molti = contesto.resources.getQuantityString(id, 5, 5)
            assertNotEquals("$nome: singolare e plurale identici («$uno»)", uno, molti)
        }
    }

    /**
     * Un contesto localizzato risolve le stringhe nella lingua chiesta.
     *
     * E' il meccanismo che Android usa davvero: `createConfigurationContext`
     * con la `Locale` scelta, e da li' in poi `getString` legge l'altro
     * dizionario. Se `values-it/` non fosse nel pacchetto, questo test
     * fallirebbe mentre tutti gli altri resterebbero verdi — che e' il motivo
     * per cui esiste.
     */
    @Test
    fun `un contesto italiano risolve le stringhe in italiano`() {
        val coppie = listOf(
            R.string.nav_settings to "Impostazioni",
            R.string.settings_language to "Lingua",
            R.string.settings_identity to "Identità",
            R.string.conv_search_placeholder to "Cerca conversazioni…",
            R.string.settings_inbox_name to "Flectos Inbox",
        )
        for ((id, atteso) in coppie) {
            assertEquals(atteso, contestoIn("it").getString(id))
        }
    }

    @Test
    fun `un contesto inglese risolve le stringhe in inglese`() {
        val coppie = listOf(
            R.string.nav_settings to "Settings",
            R.string.settings_language to "Language",
            R.string.settings_identity to "Identity",
            R.string.conv_search_placeholder to "Search conversations…",
            R.string.settings_inbox_name to "Flectos Inbox",
        )
        for ((id, atteso) in coppie) {
            assertEquals(atteso, contestoIn("en").getString(id))
        }
    }

    /**
     * Un contesto per una lingua senza dizionario ricade sull'inglese.
     *
     * E' il comportamento voluto: nessuna stringa vuota, nessun crash, la
     * lingua di default. Chi installa Flectos in Francia lo legge in inglese.
     */
    @Test
    fun `una lingua senza dizionario ricade sull'inglese`() {
        // «zz» non e' una lingua vera e non lo sara' mai: scegliere qui una
        // lingua reale (era «fr») lega il test al numero di lingue di oggi, e
        // il giorno che quella lingua si aggiunge il test fallisce per un
        // motivo che non e' un difetto.
        val sconosciuta = contestoIn("zz").getString(R.string.nav_settings)
        val inglese = contestoIn("en").getString(R.string.nav_settings)
        assertEquals(inglese, sconosciuta)
    }

    /**
     * SOTTO Android 13: la lingua viene applicata, e il manifest si dichiara
     * disponibile a conservarla.
     *
     * Da Android 13 la lingua per-app la conserva il sistema. Sotto, la conserva
     * appcompat — ma solo se `AppLocalesMetadataHolderService` e' dichiarato nel
     * manifest con `autoStoreLocales=true`. Questa coppia di fatti e' il modo in
     * cui la scelta sopravvive al riavvio su Android 12 e precedenti, ed e' anche
     * il difetto piu' insidioso possibile in un selettore di lingua: funziona, e
     * al riavvio non c'e' piu'.
     *
     * Verificato qui: la lingua viene applicata, e `isAutoStorageOptedIn` — il
     * metodo che appcompat legge dal `meta-data` del servizio — risponde **true**.
     * Cioe': il manifest fa la sua parte.
     *
     * NON verificato qui, e va provato su un dispositivo: la SCRITTURA effettiva
     * in `SharedPreferences`. Sotto Robolectric la cartella `shared_prefs`
     * dell'app resta vuota anche con l'opt-in a true, e non si sa se sia un
     * limite dell'ambiente o un difetto: dirlo «verificato» sarebbe dire una cosa
     * che non si e' misurata. La prova sta in `VERIFICA-a-schermo.md`, prova 2.
     */
    @Test
    @Config(sdk = [32])
    fun `sotto Android 13 la lingua si applica e il manifest si dichiara disponibile`() {
        Lingua.applica(Lingua.ITALIANO)

        assertEquals(
            "appcompat non ha applicato la lingua: il percorso pre-13 non funziona",
            "it",
            AppCompatDelegate.getApplicationLocales().toLanguageTags()
        )

        val optIn = runCatching {
            val m = AppCompatDelegate::class.java
                .getDeclaredMethod("isAutoStorageOptedIn", Context::class.java)
            m.isAccessible = true
            m.invoke(null, contesto) as Boolean
        }.getOrNull()
        assertEquals(
            "Il servizio AppLocalesMetadataHolderService non risulta dichiarato " +
                "con autoStoreLocales=true: sotto Android 13 la scelta non " +
                "verrebbe conservata.",
            true,
            optIn
        )
    }

    /**
     * I NOMI dei canali di notifica seguono la lingua.
     *
     * Questa e' la parte della prova 4 di `VERIFICA-a-schermo.md` che si puo'
     * chiudere senza un telefono: il nome del canale e' quello che l'utente legge
     * in Impostazioni di sistema → App → Flectos → Notifiche, ed e' l'unica parte
     * della notifica che il sistema conserva e che non si puo' ricalcolare a ogni
     * messaggio.
     *
     * L'asserzione che conta non e' «il nome non e' vuoto» ma «i due nomi sono
     * DIVERSI»: se `ensureChannels()` leggesse una risorsa senza passare dalla
     * lingua, i due contesti darebbero lo stesso nome e ogni altra asserzione
     * sarebbe verde lo stesso.
     *
     * Resta fuori, e serve il telefono: che il nome VENGA AGGIORNATO sul canale
     * gia' creato quando l'utente cambia lingua, cioe' che il servizio passi di
     * li' un'altra volta. Il codice lo fa a ogni `onCreate`, ma quale delle due
     * cose faccia Android a un canale esistente non lo decide Robolectric.
     */
    @Test
    fun `i nomi dei canali di notifica seguono la lingua`() {
        fun nomi(lingua: String): Pair<String, String> {
            val contesto = contestoIn(lingua)
            val gestore = contesto.getSystemService(NotificationManager::class.java)
            NotificationHelper(contesto, com.flectos.data.push.PushSettings(contesto)).ensureChannels()
            val messaggi = gestore.getNotificationChannel(NotificationHelper.CHANNEL_MESSAGES).name.toString()
            val servizio = gestore.getNotificationChannel(NotificationHelper.CHANNEL_SERVICE).name.toString()
            return messaggi to servizio
        }

        val (messaggiEn, servizioEn) = nomi("en")
        val (messaggiIt, servizioIt) = nomi("it")

        assertTrue("il nome del canale messaggi e' vuoto", messaggiEn.isNotBlank() && messaggiIt.isNotBlank())
        assertTrue("il nome del canale servizio e' vuoto", servizioEn.isNotBlank() && servizioIt.isNotBlank())
        assertTrue(
            "il canale dei messaggi ha lo stesso nome in inglese e in italiano: " +
                "il nome non passa dalla lingua corrente.\n  en=$messaggiEn\n  it=$messaggiIt",
            messaggiEn != messaggiIt,
        )
        assertTrue(
            "il canale del servizio ha lo stesso nome in inglese e in italiano.\n" +
                "  en=$servizioEn\n  it=$servizioIt",
            servizioEn != servizioIt,
        )
    }

    /** Un `Context` con la lingua chiesta, come lo costruisce Android. */
    private fun contestoIn(lingua: String): Context {
        val config = android.content.res.Configuration(contesto.resources.configuration)
        // `Locale(String)` e' deprecato da Java 19: interpreta la stringa come
        // codice lingua nudo, senza normalizzare ne' validare. `forLanguageTag`
        // applica le regole BCP 47, e sulle lingue di questo test ("en", "it")
        // produce lo stesso Locale.
        config.setLocale(java.util.Locale.forLanguageTag(lingua))
        return contesto.createConfigurationContext(config)
    }

    /**
     * QUELLO CHE QUESTA RETE NON VERIFICA, e va provato sul dispositivo.
     *
     * `AppCompatDelegate.setApplicationLocales` su API 33+ delega al
     * `LocaleManager` di sistema: Robolectric non ne implementa la persistenza,
     * quindi un test qui resterebbe verde per il motivo sbagliato — o rosso per
     * un motivo che non e' un difetto dell'app. Verificato: la chiamata non
     * registra nulla (`getApplicationLocales()` torna vuoto).
     *
     * Restano da provare a mano, in quest'ordine:
     *  1. il selettore in Impostazioni → Aspetto cambia la lingua dell'app;
     *  2. la scelta SOPRAVVIVE al riavvio (e' il servizio
     *     `AppLocalesMetadataHolderService`: sotto Android 13 e' l'unico posto
     *     dove la scelta vive);
     *  3. Impostazioni di sistema → App → Flectos → Lingua elenca English e
     *     Italiano (e' `locales_config.xml`, generato da AGP);
     *  4. le notifiche e le azioni della chiamata sono nella lingua nuova.
     */
    @Test
    fun `Lingua conosce le lingue che hanno un dizionario`() {
        // Non si fissa l'ELENCO: quello cambia con le traduzioni, e un test che
        // lo fissa va aggiornato ogni volta — cioe' non sorveglia niente.
        assertTrue("l'inglese e' il default e deve esserci", Lingua.SUPPORTATE.contains("en"))
        assertTrue("l'italiano deve esserci", Lingua.SUPPORTATE.contains("it"))
        assertEquals(
            "Nessuna lingua dichiarata due volte",
            Lingua.SUPPORTATE.size,
            Lingua.SUPPORTATE.toSet().size
        )
        assertEquals(null, Lingua.corrente())
    }

    /**
     * La mappa dei codici API e le stringhe `api_*` si coprono a vicenda.
     *
     * Sono due elenchi che dicono la stessa cosa in due file diversi, ed e'
     * esattamente la forma che diverge in silenzio: una stringa senza voce di
     * mappa e' una frase tradotta che nessuno mostrera' mai, e il codice
     * arriverebbe a schermo grezzo.
     *
     * Il verso opposto lo prende gia' il compilatore (una voce che punta a una
     * risorsa cancellata non compila), ma tenerlo qui rende la regola leggibile
     * in un posto solo.
     *
     * NON si fissa il numero: l'elenco e' il contratto del SERVER e cresce
     * quando cresce lui. Si pretende solo che i due lati restino uguali.
     */
    @Test
    fun `ogni stringa api ha la sua voce nella mappa dei codici`() {
        val contesto = RuntimeEnvironment.getApplication()
        val daiDizionari = nomiRisorseApi()
        assertTrue(
            "Nessuna stringa `api_*`: il test non sta guardando niente",
            daiDizionari.isNotEmpty()
        )
        assertEquals(
            "Le stringhe `api_*` del dizionario e le voci di `CodiciApi` devono " +
                "coincidere, nomi compresi (`api_<codice minuscolo>`).",
            daiDizionari,
            CodiciApi.codici.map { "api_" + it.lowercase() }.toSortedSet()
        )
        // E ognuna deve risolvere davvero: una voce di mappa che punta a un id
        // valido ma a una stringa vuota passerebbe il confronto qui sopra.
        for (codice in CodiciApi.codici) {
            val res = CodiciApi.risorsa(codice)!!
            assertTrue("`$codice` risolve in una stringa vuota", contesto.getString(res).isNotBlank())
        }
    }

    /** I nomi `api_*` letti dal dizionario di default, come li scrive AAPT. */
    private fun nomiRisorseApi(): java.util.SortedSet<String> {
        val file = listOf(
            java.io.File("src/main/res/values/strings.xml"),
            java.io.File("app/src/main/res/values/strings.xml"),
        ).first { it.isFile }
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            .newDocumentBuilder().parse(file)
        val nodi = doc.getElementsByTagName("string")
        val nomi = sortedSetOf<String>()
        for (i in 0 until nodi.length) {
            val nome = (nodi.item(i) as org.w3c.dom.Element).getAttribute("name")
            if (nome.startsWith("api_")) nomi.add(nome)
        }
        return nomi
    }
}
