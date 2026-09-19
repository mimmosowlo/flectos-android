package com.flectos.i18n

import com.flectos.util.Lingua
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Rete 1: i due dizionari.
 *
 * L'inglese (`values/strings.xml`) e' la FONTE DELLE CHIAVI, l'italiano
 * (`values-it/strings.xml`) e' tipizzato su di esso per convenzione — una
 * convenzione che Android NON fa rispettare. A differenza dei dizionari del
 * sito, dove una chiave mancante in `it.ts` non compila, qui una traduzione
 * dimenticata produce una stringa VUOTA a schermo: nessun errore, nessun
 * crash, solo un'etichetta bianca che nessun test vede. Ecco perche' questo
 * file esiste.
 *
 * E' un test JVM puro e legge gli XML come TESTO: non serve un Context, non
 * serve Robolectric, e la proprieta' da controllare e' strutturale (le chiavi),
 * non di rendering.
 */
class DizionariTest {

    /**
     * Le chiavi che possono avere lo stesso valore nelle due lingue.
     *
     * Ognuna con la sua ragione: senza questa lista il test segnalerebbe come
     * "non tradotta" ogni parola che in inglese e in italiano si scrive uguale,
     * e la lista delle eccezioni diventerebbe il posto dove si nasconde la
     * pigrizia. Sono poche e devono restare poche.
     */
    private val identiche_ammesse = setOf(
        // Il wordmark, non una parola: GLOSSARIO §1.
        "app_name",
        // La frase e' `%1$s` e basta: porta il motivo che il SERVER ha gia'
        // mandato tradotto (`CodiciApi`). Non c'e' niente da tradurre, e
        // aggiungere una cornice direbbe due volte la stessa cosa.
        "nip05_error_reason",
        // Endonimi: ogni lingua si nomina nella propria lingua (GLOSSARIO §6.3).
        "settings_language_en",
        "settings_language_it",
        // «Chat» in un'interfaccia italiana e' la parola che si usa: tradurla in
        // «Conversazioni» cambierebbe un termine che nessuno in Italia scrive
        // diversamente. Le parole identiche nelle due lingue NON le vede il
        // guardiano del codice (che cerca l'italiano, non l'hardcoded): questa
        // lista e' l'unico posto dove sono dichiarate.
        "nav_chat",
        // «sats» e' un termine di protocollo (GLOSSARIO §1) e non si traduce: la
        // chiave esiste perche' il NUMERO e la forma stiano in un posto solo, non
        // perche' la parola cambi da una lingua all'altra.
        "sat_amount",
        // «Drive» e' il nome della funzione, come «Blossom» e «Nostr»: non si traduce.
        "settings_drive_title",
        // «Relay» e' un termine di protocollo (GLOSSARIO §1): NON si traduce, e
        // la sua identita' nelle due lingue e' la prova che la regola e' stata
        // applicata invece che aggirata.
        "conv_relay",
        // «Offline»: in italiano si usa la parola inglese, come su qualunque
        // telefono. Non e' una traduzione mancata, e' la resa giusta.
        "conv_offline",
        // «Video»: in italiano e' la stessa parola, come «chat» e «offline».
        "chat_video",
        // «OK»: internazionale, non si traduce in nessuna delle due lingue.
        "common_ok",
        // «admin»: in italiano si usa la parola inglese, come «chat» e «offline».
        "group_admin",
        // «Inbox» e «Flectos Inbox»: nomi propri del relay, GLOSSARIO §2.
        "settings_inbox",
        "settings_inbox_name",
        // «Backup», «Media» e «Privacy»: GLOSSARIO §2, identiche nelle due lingue.
        "settings_backup",
        "settings_media",
        "settings_privacy",
        // «Account»: adottata in italiano come «chat» e «admin».
        "settings_account",
        // «Backup: %1$s»: la parola e' la stessa, il TEMPLATE pure. Il dettaglio
        // che segue e' un errore di rete o di Blossom, e non si traduce.
        "settings_backup_run_error",
        // «%1$d sat · Lightning»: due termini di protocollo (GLOSSARIO §1) e un
        // separatore. Non c'e' una parola da tradurre.
        "settings_pay_sat_lightning",
        // «Drive»: nome della sezione, GLOSSARIO §2, non si traduce.
        "drive_title",
        // «Audio», «Video», «File»: parole identiche nelle due lingue, usate
        // come etichetta nel nome di un allegato indicizzato.
        "drive_attachment_audio",
        "drive_attachment_video",
        "drive_attachment_file",
        // ── Nomi di campo del profilo ────────────────────────────────────────
        // Tutte parole che in italiano si scrivono come in inglese: «Avatar»,
        // «Banner», «Username», «Bio», e i nomi tecnici dei campi del kind:0
        // (`NIP-05`, `lud16`, gli URL). Sono etichette di un modulo, e non
        // c'e' una parola da tradurre: dichiararle e' l'unico modo di dire
        // che l'identita' e' voluta.
        "profile_avatar",
        "profile_banner",
        "profile_field_username",
        "profile_field_bio",
        "profile_field_avatar_url",
        "profile_field_banner_url",
        "profile_field_nip05",
        "profile_field_lightning",
        // «Audio» e «Video»: i due nomi delle uscite e del pulsante video,
        // identici nelle due lingue.
        "call_audio",
        "call_video_start",
    )

    /**
     * Le chiavi in cui i tre punti NON sono un'ellissi ma un ESEMPIO: `nsec1...`,
     * `wss://...`, `https://...`. E' la forma in cui si scrive un segnaposto
     * all'utente, e l'ellissi tipografica li' sarebbe sbagliata — direbbe «e
     * cosi' via» invece di «qui va il resto».
     *
     * Elenco esplicito e non un'euristica: «i tre punti dopo una lettera non
     * contano» lascerebbe passare anche «Loading...», che e' esattamente cio'
     * che questa regola esiste per prendere.
     */
    private val TRE_PUNTI_DI_ESEMPIO = setOf(
        "auth_import_label",
        "settings_add_relay_hint",
        "settings_media_nip96",
        "settings_media_blossom",
    )

    private val radice: File by lazy {
        listOf(File("src/main/res"), File("app/src/main/res"))
            .firstOrNull { it.isDirectory }
            ?: error(
                "Non trovo `src/main/res`. Il working directory dei test unitari " +
                    "dovrebbe essere il modulo `app/`: se questo messaggio compare, " +
                    "e' cambiato il layout del progetto, non il test."
            )
    }

    private fun dizionario(cartella: String): Map<String, String> {
        val file = File(radice, "$cartella/strings.xml")
        assertTrue("manca ${file.path}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance()
            .apply { isNamespaceAware = false }
            .newDocumentBuilder()
            .parse(file)
        val radiceXml = doc.documentElement
        val nodi = radiceXml.getElementsByTagName("*")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodi.length) {
            val el = nodi.item(i) as? Element ?: continue
            val nome = el.getAttribute("name")
            if (nome.isBlank()) continue
            when (el.tagName) {
                "string" -> out[nome] = el.textContent
                // Un `<plurals>` vale come una chiave — confrontare solo i
                // `<string>` lascerebbe fuori proprio le forme plurali, che sono
                // le piu' facili da dimenticare in una lingua che ne ha due e in
                // un'altra che ne ha tre — ma il suo testo si legge per ITEM:
                // `textContent` concatena anche l'indentazione dell'XML, e
                // leggerla come testo produce «spazio doppio» su ogni plurale.
                "plurals" -> {
                    val items = el.getElementsByTagName("item")
                    out[nome] = (0 until items.length).joinToString("|") { i ->
                        items.item(i).textContent.trim()
                    }
                }
            }
        }
        return out
    }

    private val inglese by lazy { dizionario("values") }

    /**
     * La lingua di `values/`, dalla dichiarazione di AGP.
     *
     * Non si assume «en»: si legge, perche' e' l'unica fonte che dice quale
     * lingua l'app parla davvero quando nessun qualificatore corrisponde.
     */
    private val linguaDefault: String by lazy {
        val f = File(radice, "resources.properties")
        assertTrue("manca res/resources.properties", f.isFile)
        val props = java.util.Properties()
        f.inputStream().use { props.load(it) }
        props.getProperty("unqualifiedResLocale")?.trim()?.substringBefore('-')
            ?: error("resources.properties non dichiara `unqualifiedResLocale`")
    }

    /**
     * Tutte le lingue tranne quella di default, con il loro dizionario.
     *
     * Deriva da `Lingua.SUPPORTATE`, non da un elenco scritto qui: aggiungere
     * una lingua al codice la porta automaticamente sotto questi test. E' la
     * differenza fra un test che sorveglia due lingue e uno che sorveglia il
     * SISTEMA delle lingue.
     */
    private val altre: Map<String, Map<String, String>> by lazy {
        Lingua.SUPPORTATE.filter { it != linguaDefault }
            .associateWith { dizionario("values-$it") }
    }

    @Test
    fun `ogni dizionario esiste e non e' vuoto`() {
        assertTrue("values/strings.xml e' vuoto", inglese.size > 1)
        for ((lingua, d) in altre) {
            assertTrue("values-$lingua/strings.xml e' vuoto", d.size > 1)
        }
    }

    @Test
    fun `le chiavi di ogni lingua sono esattamente quelle dell'inglese`() {
        for ((lingua, d) in altre) {
            assertEquals(
                "Chiavi presenti in inglese e assenti in «$lingua». Una chiave " +
                    "mancante non e' un errore di compilazione: e' una stringa " +
                    "vuota a schermo, e la si scopre solo guardando.",
                emptyList<String>(),
                (inglese.keys - d.keys).sorted()
            )
            assertEquals(
                "Chiavi presenti in «$lingua» e non in inglese: l'inglese e' la " +
                    "fonte, quindi una chiave che esiste solo qui non ha un " +
                    "corrispettivo da mostrare a chi legge l'inglese.",
                emptyList<String>(),
                (d.keys - inglese.keys).sorted()
            )
        }
    }

    @Test
    fun `nessun valore e' vuoto in nessuna lingua`() {
        val vuote = ArrayList<String>()
        for ((lingua, d) in altre + mapOf(linguaDefault to inglese)) {
            d.filterValues { it.isBlank() }.keys.forEach { vuote.add("$lingua:$it") }
        }
        assertEquals("Chiavi dichiarate e non riempite", emptyList<String>(), vuote.sorted())
    }

    @Test
    fun `ogni lingua e' tradotta davvero, non copiata dall'inglese`() {
        for ((lingua, d) in altre) {
            val sospette = inglese.keys
                .filter { it !in identiche_ammesse }
                .filter { inglese[it]?.trim() == d[it]?.trim() }
                .sorted()
            assertEquals(
                "In «$lingua» queste chiavi hanno lo stesso valore dell'inglese. " +
                    "Se e' voluto (un nome proprio, un termine di protocollo) va " +
                    "aggiunto a `identiche_ammesse` con la sua ragione; altrimenti " +
                    "e' una traduzione che non e' stata fatta.",
                emptyList<String>(),
                sospette
            )
        }
    }

    /**
     * Due traduzioni non sono la STESSA traduzione.
     *
     * Il controllo «non copiata dall'inglese» non vede una `values-fr/` riempita
     * copiando `values-it/`: il francese sarebbe italiano, e ogni confronto con
     * l'inglese passerebbe. Qui si confrontano le lingue FRA LORO.
     *
     * Con una sola lingua oltre all'inglese non c'e' niente da confrontare, e il
     * test e' vuoto per costruzione: e' la guardia per la terza lingua, che si
     * attiva da sola quando arriva.
     */
    @Test
    fun `due traduzioni non sono la stessa traduzione`() {
        val lingue = altre.keys.sorted()
        for (i in lingue.indices) {
            for (j in i + 1 until lingue.size) {
                val a = altre.getValue(lingue[i])
                val b = altre.getValue(lingue[j])
                val identiche = inglese.keys.filter { a[it]?.trim() == b[it]?.trim() }.sorted()
                assertEquals(
                    "«${lingue[i]}» e «${lingue[j]}» hanno le stesse frasi: una " +
                        "delle due e' stata copiata invece che tradotta.",
                    emptyList<String>(),
                    identiche
                )
            }
        }
    }

    /**
     * I SEGNAPOSTO di una chiave sono gli stessi in ogni lingua.
     *
     * E' il difetto piu' cattivo che un dizionario puo' avere, e non si vede in
     * nessuno degli altri test:
     *
     *  - se la traduzione PERDE un segnaposto, la frase perde il suo dato: la
     *    schermata mostra «Upload failed» al posto di «Upload failed: 401»;
     *  - se ne cambia il TIPO (`%1$s` → `%1$d`), `String.format` lancia
     *    `IllegalFormatConversionException` — un crash, non un testo brutto;
     *  - se ne aggiunge uno che l'inglese non ha, il chiamante non passa
     *    l'argomento e compare un `%2$s` letterale in mezzo alla frase.
     *
     * Il confronto e' per insieme e non per posizione: «{name} e' ora tuo» e
     * «Now yours: {name}» sono entrambe corrette, e l'ordine cambia con la
     * lingua — e' esattamente il motivo per cui i segnaposto esistono invece
     * della concatenazione.
     */
    @Test
    fun `i segnaposto di una chiave sono gli stessi in ogni lingua`() {
        val segnaposto = Regex("%[0-9]+\\\$[sd]")
        for ((lingua, d) in altre) {
            val diversi = inglese.keys.filter { chiave ->
                val a = segnaposto.findAll(inglese[chiave] ?: "").map { it.value }.toSet()
                val b = segnaposto.findAll(d[chiave] ?: "").map { it.value }.toSet()
                a != b
            }.sorted()
            val dettaglio = diversi.joinToString("\n") { chiave ->
                "  $chiave: «${inglese[chiave]}» vs «${d[chiave]}»"
            }
            assertEquals(
                "In «$lingua» questi segnaposto non combaciano con l'inglese:\n$dettaglio",
                emptyList<String>(),
                diversi
            )
        }
    }

    /**
     * Igiene del testo: nessuno spazio doppio, nessuno spazio ai bordi, nessun
     * «...» al posto di «…».
     *
     * Sono difetti che si vedono a schermo e non si vedono nel codice: uno
     * spazio in coda sposta il testo di un pixel, uno doppio apre un buco in
     * mezzo alla frase, e tre punti in fila contro il carattere di ellissi
     * cambiano la spaziatura. Nessuno dei tre rompe niente, ed e' per questo
     * che nessuno li corregge mai.
     */
    @Test
    fun `nessuno spazio doppio, ai bordi o ellissi scritta a tre punti`() {
        val problemi = ArrayList<String>()
        for ((lingua, d) in altre + mapOf(linguaDefault to inglese)) {
            for ((chiave, valore) in d) {
                // Gli a capo e i tab sono voluti in alcune frasi (elenchi, note):
                // si TOLGONO, non si sostituiscono con uno spazio, altrimenti un
                // paragrafo diventa «spazio doppio» per colpa del test.
                val senzaEscape = valore.replace("\\n", "").replace("\\t", "")
                if (senzaEscape != senzaEscape.trim()) problemi.add("$lingua:$chiave spazio ai bordi")
                if (senzaEscape.contains("  ")) problemi.add("$lingua:$chiave spazio doppio")
                if (senzaEscape.contains("...") && chiave !in TRE_PUNTI_DI_ESEMPIO) {
                    problemi.add("$lingua:$chiave «...» invece di «…»")
                }
            }
        }
        assertEquals(
            "Igiene del testo:\n" + problemi.joinToString("\n"),
            emptyList<String>(),
            problemi.sorted()
        )
    }

    /**
     * Le lingue dichiarate nel codice e le cartelle di risorse devono
     * combaciare in ENTRAMBE le direzioni.
     *
     * E' l'unico modo perche' "aggiungere una lingua" resti una procedura e non
     * un gesto a meta': una cartella `values-fr/` senza voce in `Lingua`
     * esisterebbe senza poter essere scelta dal selettore; una voce in `Lingua`
     * senza cartella mostrerebbe all'utente una lingua che non cambia una
     * parola a schermo.
     */
    @Test
    fun `le lingue dichiarate in Lingua sono quelle con un dizionario`() {
        val cartelle = radice.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("values-") }
            ?.map { it.name.removePrefix("values-") }
            // `values-night`, `values-v26` e simili sono QUALIFICATORI, non
            // lingue: si tengono solo i codici di due lettere (piu' il caso
            // `b+xx` che Android usa per le varianti regionali).
            ?.filter { it.length == 2 && it.all { c -> c.isLetter() } }
            .orEmpty()
        assertEquals(
            "`Lingua.SUPPORTATE`, le cartelle `values-*` e `unqualifiedResLocale` " +
                "devono elencare le stesse lingue: vedi il commento in `util/Lingua.kt`.",
            Lingua.SUPPORTATE.sorted(),
            (cartelle + linguaDefault).sorted()
        )
    }

    /**
     * Tipografia (GLOSSARIO §4): il progetto ha un commit dedicato a togliere il
     * trattino lungo dal testo utente, e la regola vale in TUTTE le lingue.
     */
    @Test
    fun `nessun trattino lungo nel testo utente`() {
        val colpevoli = ArrayList<String>()
        for ((lingua, d) in altre + mapOf(linguaDefault to inglese)) {
            d.filterValues { it.contains('\u2014') }.keys.forEach { colpevoli.add("$lingua:$it") }
        }
        assertEquals(
            "Il trattino lungo (—) e' vietato nel testo utente. Si usa la " +
                "virgola, i due punti o il punto.",
            emptyList<String>(),
            colpevoli.sorted()
        )
    }

    /**
     * L'apostrofo italiano e' quello tipografico (’), non quello dritto.
     *
     * Non e' pignoleria: in `strings.xml` un apostrofo dritto va scritto `\'`,
     * e dimenticarsene non e' un errore di compilazione — AAPT fallisce con un
     * messaggio che rimanda a un file e una riga, giorni dopo, per una stringa
     * scritta da qualcun altro. L'apostrofo tipografico non ha il problema, e
     * per una volta la scelta tipografica e il vincolo tecnico coincidono.
     *
     * Vale per l'ITALIANO: e' una regola della sua tipografia, non del sistema.
     * Una terza lingua avra' le sue, e questo test e' il posto dove scriverle.
     */
    /**
     * Le chiavi in cui le virgolette DRITTE sono giuste anche in italiano.
     *
     * Non citano parole: citano LETTERALI — il nome di un campo JSON
     * (`"name"`), di un tag Nostr (`"t"`, `"expiration"`), il formato di un
     * header (`"Nostr <base64>"`), il valore di uno stato (`"pending"`).
     * Scriverli fra caporali direbbe una cosa falsa: «…» non e' un carattere
     * che si puo' digitare dentro un JSON, e chi copiasse la frase per
     * costruire la richiesta otterrebbe un corpo invalido.
     *
     * Sono tutte e sole voci `api_*`, cioe' frasi che descrivono il protocollo
     * verso il server. Elenco esplicito e non un `startsWith("api_")`: la
     * regola e' «qui dentro c'e' un letterale», non «questo prefisso e'
     * esonerato», e una futura `api_*` di sola prosa deve tornare a rispettare
     * la tipografia italiana.
     */
    private val VIRGOLETTE_DI_CODICE = setOf(
        "api_account_confirm_required",
        "api_auth_malformed",
        "api_auth_method_mismatch",
        "api_auth_payload_mismatch",
        "api_auth_url_mismatch",
        "api_blossom_auth_blob_mismatch",
        "api_blossom_auth_malformed",
        "api_blossom_auth_missing_expiration",
        "api_blossom_auth_verb_mismatch",
        "api_entitlement_status_not_renewable",
        "api_nip05_status_not_renewable",
        "api_request_endpoint_required",
        "api_request_name_and_pubkey_required",
        "api_request_name_required",
    )

    @Test
    fun `l'italiano usa l'apostrofo tipografico e le caporali`() {
        val it = altre["it"] ?: return
        assertEquals(
            "Apostrofo dritto (') in una stringa italiana: si usa ’ (U+2019).",
            emptyList<String>(),
            it.filterValues { v -> v.contains('\'') }.keys.sorted()
        )
        assertEquals(
            "Virgolette dritte in una stringa italiana: l'italiano usa «...», " +
                "l'inglese “...”.",
            emptyList<String>(),
            it.filterKeys { it !in VIRGOLETTE_DI_CODICE }
                .filterValues { v -> v.contains('"') }
                .keys.sorted()
        )
    }

    /**
     * Direzione opposta: la lingua di DEFAULT non deve contenere caratteri
     * italiani.
     *
     * Serve a prendere il caso piu' frequente della migrazione meccanica —
     * copiare la frase italiana nel file di default e tradurla "dopo" — che
     * farebbe partire l'app in italiano per tutti i paesi.
     */
    @Test
    fun `la lingua di default non contiene lettere accentate italiane ne caporali`() {
        val accenti = Regex("[àèéìòùÀÈÉÌÒÙ]")
        val colpevoli = inglese.filterValues { accenti.containsMatchIn(it) || it.contains('«') }.keys.sorted()
        assertEquals(
            "Testo italiano finito nel dizionario di DEFAULT. L'inglese e' la " +
                "lingua di partenza: un accento italiano qui significa che " +
                "l'app parlerebbe italiano a chiunque nel mondo.",
            emptyList<String>(),
            colpevoli
        )
    }
}
