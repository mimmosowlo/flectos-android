package com.flectos

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FL-82 (audit 2026-09-21): la release pubblicava `SHA256SUMS` senza niente che
 * dicesse CHI l'aveva prodotto.
 *
 * Un checksum dice che il file non è corrotto, non che è uscito da questa build:
 * chiunque può pubblicare un APK e il suo SHA256SUMS. Da qui la firma Sigstore
 * keyless (`cosign sign-blob`) sul checksum, legata all'identità OIDC del
 * workflow: nessuna chiave privata da custodire, e la verifica si fa con due
 * comandi che stanno nel README.
 *
 * Il test è un guardiano EDITORIALE e STRUTTURALE, come `ReadmeLimitiTest`: la
 * pipeline non si può eseguire da qui, ma le proprietà che la rendono una
 * promessa mantenibile si leggono nel file. Fissa le quattro che, se sparissero,
 * lascerebbero una release che SEMBRA verificabile:
 *
 *  1. la firma viene PRIMA della pubblicazione (una release firmata a metà è
 *     peggio di una release non pubblicata);
 *  2. il file della firma è fra gli asset pubblicati;
 *  3. il job ha il permesso OIDC che la firma keyless richiede;
 *  4. ogni action è pinnata a un SHA (la politica di FL-13: il job tocca il
 *     keystore di firma, e un tag è mutabile).
 *
 * E che il README spieghi come verificare, in ENTRAMBE le lingue: una promessa
 * di verificabilità che nessuno sa come usare è una promessa a metà.
 */
class ReleaseProvenienzaTest {

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile
        while (!File(dir, "README.md").exists() && dir.parentFile != null) dir = dir.parentFile
        return dir
    }

    private val workflow: String = File(repoRoot(), ".github/workflows/release.yml").readText()
    private val readme: String = File(repoRoot(), "README.md").readText()

    private fun indiceDi(nome: String): Int {
        val i = workflow.indexOf("name: $nome")
        assertTrue("passo mancante nel workflow di release: «$nome»", i >= 0)
        return i
    }

    @Test
    fun `la firma del checksum viene prima della pubblicazione della release`() {
        val firma = indiceDi("Firma il checksum (Sigstore keyless)")
        val release = indiceDi("Create GitHub Release")
        assertTrue(
            "la firma deve venire PRIMA della release: altrimenti esce un APK pubblicato e non verificabile",
            firma < release,
        )
        assertTrue(
            "manca l'installazione di cosign prima della firma",
            indiceDi("Installa cosign") < firma,
        )
    }

    @Test
    fun `il file della firma e' fra gli asset pubblicati`() {
        assertTrue(
            "SHA256SUMS.sigstore.json non è fra i file della release: la firma non arriverebbe a nessuno",
            workflow.contains("SHA256SUMS.sigstore.json"),
        )
        // E la presenza degli asset si verifica DOPO: la release può restare
        // pubblicata e incompleta (successo il 2026-09-17), e prima mancava "un
        // file in più" mentre ora mancherebbe la prova.
        assertTrue(
            "manca il controllo che gli asset siano tutti presenti",
            indiceDi("Verifica che gli asset siano tutti presenti") > indiceDi("Create GitHub Release"),
        )
    }

    @Test
    fun `il job ha il permesso OIDC e ogni action e' pinnata a un SHA`() {
        assertTrue(
            "manca `id-token: write`: la firma keyless non può autenticarsi",
            Regex("""^\s*id-token: write\s*$""", RegexOption.MULTILINE).containsMatchIn(workflow),
        )
        val uses = Regex("""^\s*uses:\s*(\S+).*$""", RegexOption.MULTILINE).findAll(workflow).map { it.groupValues[1] }
        val nonPinnate = uses.filterNot { Regex("""^[\w.-]+/[\w.-]+@[0-9a-f]{40}$""").matches(it) }.toList()
        assertTrue(
            "action non pinnate a un SHA: $nonPinnate — un tag è mutabile, e questo job tocca il keystore",
            nonPinnate.isEmpty(),
        )
    }

    @Test
    fun `il README spiega come verificare, in entrambe le lingue`() {
        // I comandi: senza questi, la firma esiste e nessuno la controlla.
        assertTrue("manca `cosign verify-blob` nel README", readme.contains("cosign verify-blob"))
        assertTrue("manca `sha256sum -c SHA256SUMS` nel README", readme.contains("sha256sum -c SHA256SUMS"))
        assertTrue(
            "l'identità del certificato non è documentata: senza, la verifica non dice nulla",
            readme.contains("--certificate-identity-regexp") &&
                readme.contains("token.actions.githubusercontent.com"),
        )
        assertTrue(
            // Il README lo scrive come REGEX (i punti sono escapati): è il valore
            // passato a `--certificate-identity-regexp`, non una stringa da
            // confrontare con `==`. Si verifica la forma reale, non quella
            // "leggibile".
            "il repository dell'azione di release non compare nell'identità attesa",
            readme.contains("""mimmosowlo/flectos-android/\.github/workflows/release\.yml@refs/tags/v"""),
        )
        // Bilingue: la stessa promessa in italiano.
        assertTrue(
            "manca la versione italiana della verifica",
            readme.contains("Verifica di ciò che hai scaricato") || readme.contains("Verifica di cio' che hai scaricato"),
        )
    }
}
