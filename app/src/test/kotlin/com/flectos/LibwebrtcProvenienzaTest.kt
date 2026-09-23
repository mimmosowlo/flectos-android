package com.flectos

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-79 (audit 2026-09-21): `io.github.webrtc-sdk:android` e' un AAR
 * **PRECOMPILATO** che si porta dentro una libreria nativa —
 * `jni/<abi>/libjingle_peerconnection_so.so`, quattro ABI, ~48 MB. In questa repo
 * WebRTC non si compila dai sorgenti, quindi la provenienza non e' il codice: e'
 * il BINARIO. Un binario non lo revisiona nessuno, non lo compila nessuno, e
 * finche' nessuno confronta il suo hash puo' cambiare sotto i piedi.
 *
 * La remediation scelta non e' un bump di versione — la versione e' gia' la piu'
 * recente — ma due cose:
 *
 *  1. il PIN: `gradle/verification-metadata.xml` fissa lo SHA-256 dell'AAR, e
 *     Gradle lo confronta a ogni build (e' la stessa macchina di FL-69 per il
 *     `gradle-wrapper.jar`). Un AAR diverso da quello pinnato fa fallire la build;
 *  2. il CANALE: quando esce una CVE di WebRTC bisogna sapere DOVE guardare, e
 *     quale milestone Chromium si sta eseguendo. Senza il canale scritto accanto
 *     alla versione, il pin dice «questo binario non e' cambiato», non «questo
 *     binario e' aggiornato».
 *
 * Questo test e' un guardiano EDITORIALE e STRUTTURALE, come
 * `ReleaseProvenienzaTest` e `ComposeBomTest`: la verifica di Gradle non si puo'
 * eseguire da qui (servirebbe risolvere le dipendenze), ma le proprieta' che la
 * rendono una promessa mantenibile si leggono nei file. Fissa tre cose che, se
 * sparissero, lascerebbero una pin che SEMBRA una garanzia:
 *
 *  1. il pin esiste, e' per la versione dichiarata nel catalog, ed e' un
 *     `<sha256>` a 64 esadecimali dell'AAR giusto. E' il controllo che fa
 *     rosseggiare un bump fatto a meta': si cambia la versione nel catalog e ci
 *     si dimentica di rigenerare il pin, oppure si rigenera il pin e ci si
 *     dimentica il catalog, e le due versioni divergono;
 *  2. accanto alla versione c'e' scritto il PERCHE': il riferimento FL-79, la
 *     milestone Chromium che la versione segue, e il nome del canale di advisory
 *     dove si guarda quando esce una CVE. Senza, chi fa il bump non sa dove
 *     guardare e il numero `150` resta un numero;
 *  3. il README documenta canali e procedura di bump IN ENTRAMBE le lingue. Una
 *     procedura che vive solo nella testa di chi l'ha scritta e' la ragione per
 *     cui questo audit e' arrivato a FL-79.
 *
 * Il perimetro e' volutamente stretto: qui non si verifica che la versione sia
 * «abbastanza recente» (non lo puo' sapere un test offline) ne' che l'upstream
 * abbia corretto qualcosa. Si verifica che le tre cose che rendono la
 * provenienza verificabile siano ancora al loro posto.
 */
class LibwebrtcProvenienzaTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists() && dir.parentFile != null) dir = dir.parentFile
        return dir
    }

    private val catalog: String = File(repoRoot(), "gradle/libs.versions.toml").readText()
    private val pins: String = File(repoRoot(), "gradle/verification-metadata.xml").readText()
    private val readme: String = File(repoRoot(), "README.md").readText()

    /** La versione di una chiave del `[versions]`, senza il commento accanto. */
    private fun versione(chiave: String): String {
        val m = Regex("""^$chiave\s*=\s*"([^"]+)"""", RegexOption.MULTILINE).find(catalog)
        assertTrue("manca la chiave $chiave nel version catalog", m != null)
        return m!!.groupValues[1]
    }

    /**
     * Il blocco `<component ...>...</component>` del pin, o `null` se non c'e'.
     *
     * Si ritaglia dal primo `</component>` dopo l'apertura invece di leggere
     * l'XML: il file e' generato da Gradle, e il test deve fallire se NON c'e'.
     * Un parser che solleva un'eccezione renderebbe il messaggio d'errore
     * illeggibile proprio nel caso che conta — il pin assente.
     */
    private fun bloccoComponente(gruppo: String, nome: String, versione: String): String? {
        val apertura = Regex(
            """<component group="${Regex.escape(gruppo)}" name="${Regex.escape(nome)}" version="${Regex.escape(versione)}">"""
        ).find(pins) ?: return null
        val chiusura = pins.indexOf("</component>", apertura.range.last)
        if (chiusura < 0) return null
        return pins.substring(apertura.range.first, chiusura)
    }

    @Test
    fun `il pin di verifica corrisponde alla versione dichiarata nel catalog`() {
        // Prima di tutto: la coordinata sorvegliata qui sotto e' quella che l'app
        // usa davvero. Se cambiasse, il test continuerebbe a trovare un pin per
        // un artefatto che l'app non dipende piu', e sarebbe verde a vuoto.
        val libreria = Regex(
            """^webrtc\s*=\s*\{\s*group\s*=\s*"([^"]+)"\s*,\s*name\s*=\s*"([^"]+)"""",
            RegexOption.MULTILINE,
        ).find(catalog)
        assertTrue(
            "la libreria `webrtc` non e' piu' dichiarata nel `[libraries]` del version catalog",
            libreria != null,
        )
        val gruppo = libreria!!.groupValues[1]
        val nome = libreria.groupValues[2]
        assertTrue(
            "la libreria `webrtc` non punta piu' a io.github.webrtc-sdk/android: il pin " +
                "sorveglierebbe un artefatto che l'app non usa",
            gruppo == "io.github.webrtc-sdk" && nome == "android",
        )

        val v = versione("webrtc")
        val blocco = bloccoComponente(gruppo, nome, v)
        assertTrue(
            "in gradle/verification-metadata.xml non c'e' il componente $gruppo:$nome versione $v. " +
                "Le due possibilita' sono entrambe un guasto: la versione nel catalog e' stata " +
                "cambiata senza rigenerare il pin (e Gradle rifiutera' l'artefatto nuovo), " +
                "oppure il pin e' sparito e la provenienza del binario nativo non e' piu' " +
                "verificata da nessuno. Rigenera con " +
                "`./gradlew --write-verification-metadata sha256 test lint assembleDebug assembleRelease` " +
                "e riprova (la procedura sta nel README).",
            blocco != null,
        )

        val aar = Regex.escape("android-$v.aar")
        val sha = Regex("""<artifact name="$aar">\s*<sha256 value="([0-9a-fA-F]{64})"""").find(blocco!!)
        assertTrue(
            "il pin per $gruppo:$nome $v non ha un <sha256> a 64 esadecimali per `android-$v.aar`: " +
                "senza l'hash Gradle non ha niente da confrontare, e l'AAR precompilato " +
                "(che porta la libreria nativa libjingle_peerconnection_so.so) puo' cambiare " +
                "senza che nessuno se ne accorga.",
            sha != null,
        )
    }

    @Test
    fun `accanto alla versione ci sono FL-79, la milestone e il canale di advisory`() {
        // La riga della versione, con il commento che la precede.
        val indice = catalog.indexOf("webrtc = \"")
        assertTrue(
            "la versione di webrtc non e' piu' nel version catalog",
            indice >= 0,
        )
        // La finestra e' generosa perche' il commento e' lungo di proposito.
        val contesto = catalog.substring(maxOf(0, indice - 2000), indice)

        assertTrue(
            "manca il riferimento FL-79 accanto a webrtc: chi rifa' il bump non sa che la " +
                "scelta del pin e del canale di advisory e' una decisione presa in un audit, " +
                "e la riapre da zero.",
            contesto.contains("FL-79"),
        )
        assertTrue(
            "il commento non dice che la versione segue la milestone Chromium: senza, " +
                "`150.7871.01` resta un numero e non si sa quale upstream si sta eseguendo " +
                "quando esce una CVE di WebRTC.",
            contesto.contains("milestone") && contesto.contains("Chromium"),
        )
        assertTrue(
            "il commento non nomina il canale di advisory (il fork webrtc-sdk/webrtc): " +
                "e' l'unico posto dove una correzione del precompilato si vede, e chi fa il " +
                "bump deve saperlo senza leggere il README.",
            contesto.contains("webrtc-sdk/webrtc"),
        )
        assertTrue(
            "il commento non fissa la regola di allineamento col pin: la versione qui e il " +
                "componente in gradle/verification-metadata.xml devono muoversi insieme, e " +
                "`LibwebrtcProvenienzaTest` e' il test che fallisce se divergono.",
            contesto.contains("verification-metadata.xml") &&
                contesto.contains("LibwebrtcProvenienzaTest"),
        )
    }

    @Test
    fun `il README documenta canali e procedura di bump, in entrambe le lingue`() {
        // La sezione sta DENTRO `## Security / Sicurezza`: fuori da li' e' una
        // nota tecnica che nessuno collega alla supply chain.
        val sicurezza = readme.indexOf("## Security / Sicurezza")
        val licenza = readme.indexOf("## License / Licenza")
        val sezione = readme.indexOf("### libwebrtc")
        assertTrue(
            "manca la sezione `### libwebrtc` nel README",
            sezione > 0,
        )
        assertTrue(
            "la sezione libwebrtc non e' dentro `## Security / Sicurezza`, fra la segnalazione " +
                "delle vulnerabilita' e la licenza: li' e' dove la si cerca.",
            sicurezza in 0 until sezione && sezione < licenza,
        )

        // 1. Cos'e' davvero questa dipendenza: un binario, non codice compilato qui.
        assertTrue(
            "il README non nomina la coordinata esatta (io.github.webrtc-sdk:android)",
            readme.contains("io.github.webrtc-sdk:android"),
        )
        assertTrue(
            "il README non dice che e' un AAR PRECOMPILATO con libreria nativa: la " +
                "differenza fra 'dipendenza' e 'binario di terzi non revisionabile' e' " +
                "tutto il finding.",
            readme.contains("prebuilt") && readme.contains("AAR"),
        )
        assertTrue(
            "il README non dice che la versione segue la milestone Chromium (150.7871.01 = M150): " +
                "e' il legame con l'upstream, ed e' l'unico modo di risalire da una CVE di WebRTC " +
                "a questa build.",
            readme.contains("150.7871.01") && readme.contains("M150") && readme.contains("milestone"),
        )

        // 2. I canali di advisory, con gli URL esatti. `webrtc-sdk/webrtc` NON
        // pubblica Release GitHub: il canale reale e' la pagina delle Security
        // Advisories piu' il branch per milestone. Scriverlo com'e' evita che il
        // prossimo cerchi una pagina di release che non esiste.
        val canali = listOf(
            "https://github.com/webrtc-sdk/webrtc/security/advisories",
            "https://github.com/webrtc-sdk/webrtc/tree/m150_release",
            "https://github.com/flutter-webrtc/flutter-webrtc/releases",
            "https://chromereleases.googleblog.com/",
        )
        for (canale in canali) {
            assertTrue(
                "il README non indica il canale di advisory $canale: senza i canali, il pin " +
                    "dice solo 'il binario non e' cambiato', non 'il binario e' aggiornato'.",
                readme.contains(canale),
            )
        }

        // 3. La procedura di bump, col comando vero e il file vero.
        assertTrue(
            "il README non indica il comando che rigenera il pin " +
                "(`--write-verification-metadata sha256`): un pin che nessuno sa rigenerare " +
                "viene aggirato al primo bump.",
            readme.contains("--write-verification-metadata sha256"),
        )
        assertTrue(
            "il README non nomina gradle/verification-metadata.xml fra i passi del bump",
            readme.contains("gradle/verification-metadata.xml"),
        )
        assertTrue(
            "il README non nomina il catalog fra i passi del bump (la versione si cambia li')",
            readme.contains("gradle/libs.versions.toml"),
        )
        assertTrue(
            "il README non dice che la verifica del checksum e' AUTOMATICA: chi legge deve " +
                "sapere che non c'e' niente da lanciare a mano, e' Gradle che legge il pin " +
                "a ogni build e fa fallire un artefatto diverso da quello pinnato.",
            readme.contains("automatic"),
        )
        assertTrue(
            "il README non nomina LibwebrtcProvenienzaTest come la guardia che fallisce se " +
                "catalog e pin divergono",
            readme.contains("LibwebrtcProvenienzaTest"),
        )

        // 4. Bilingue: la stessa promessa in italiano. Il README di questo
        // progetto le scrive sempre tutte e due (vedi `ReadmeLimitiTest` e
        // `ReleaseProvenienzaTest`), e l'italiano non deve restare indietro su
        // una cosa che riguarda la sicurezza.
        assertTrue(
            "manca la versione italiana della sezione (i canali)",
            readme.contains("Canali di advisory da seguire"),
        )
        assertTrue(
            "manca la versione italiana della procedura di bump",
            readme.contains("Procedura di aggiornamento"),
        )
    }
}
