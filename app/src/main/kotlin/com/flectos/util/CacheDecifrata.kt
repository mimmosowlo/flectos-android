package com.flectos.util

import android.content.Context
import java.io.File

/**
 * FL-39 (audit 2026-09-21): le copie in CHIARO dei media decifrati su disco.
 *
 * I media E2EE arrivano cifrati e vengono decifrati in una cartella di cache per
 * poter essere mostrati: il file su disco è plaintext, e il database cifrato non
 * c'entra niente. Fino a qui quelle cartelle si svuotavano al logout e nella
 * "cancellazione per recupero", ma **non quando l'app si blocca**: fra il blocco e
 * il logout — che può non arrivare mai — su un telefono sbloccato restavano
 * leggibili da chiunque aprisse la cartella dell'app.
 *
 * ── Perché una lista e non quattro righe duplicate ────────────────────────
 *
 * Le cartelle erano elencate a mano in due punti, e una era stata dimenticata:
 * `drive_preview` non la svuotava nessuno finché qualcuno non se n'è accorto
 * (FL-83). È lo stesso difetto di forma di `file_paths.xml`, dove la root mancante
 * rendeva muta la condivisione. Qui la lista è UNA, e il test che la accompagna
 * fallisce se qualcuno scrive una terza cartella di media decifrati senza
 * dichiararla.
 *
 * Resta fuori, di proposito, `voice_*.tmp`: è la registrazione in CORSO, cioè un
 * file dell'utente e non un contenuto decifrato di terzi, e cancellarlo mentre il
 * registratore ci scrive dentro romperebbe la registrazione. Il percorso normale
 * lo elimina dopo l'invio (ChatScreen); un'app uccisa a metà registrazione può
 * lasciarne uno, ed è il residuo noto di questa scelta.
 */

/** Le cartelle di cache che contengono copie in chiaro di contenuti DECIFRATI. */
fun cacheDecifrate(): List<String> = listOf("enc_media", "drive_preview")

/**
 * Svuota le copie in chiaro. Best-effort: non lancia mai.
 *
 * Va chiamata in OGNI punto in cui i file decifrati non servono più: al blocco
 * (la schermata che li mostrava è sparita), al logout e nella cancellazione per
 * recupero. Ritorna quante cartelle esistevano, così un test può pretendere che
 * il lavoro sia stato fatto invece di fidarsi.
 */
fun svuotaCacheDecifrata(context: Context): Int {
    var rimosse = 0
    for (nome in cacheDecifrate()) {
        val dir = File(context.cacheDir, nome)
        if (!dir.exists()) continue
        if (runCatching { dir.deleteRecursively() }.getOrDefault(false)) rimosse++
    }
    return rimosse
}

/**
 * Pulisce i residui locali aggiuntivi al logout o alla cancellazione per recupero
 * (cache HTTP immagini Coil, registrazioni vocali temporanee, ultimo crash log e
 * marker di pulizia chiamate). NON va chiamata al semplice blocco app.
 */
fun svuotaResiduiLogout(context: Context) {
    runCatching { context.cacheDir.resolve("image_cache").deleteRecursively() }
    runCatching {
        context.cacheDir.listFiles { _, name -> name.startsWith("voice_") && name.endsWith(".tmp") }
            ?.forEach { it.delete() }
    }
    runCatching { context.filesDir.resolve("last-crash.txt").delete() }
    runCatching { context.filesDir.resolve("relay-diag.log").delete() }
    runCatching {
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        prefsDir.listFiles { _, name -> name.startsWith("flectos_calls_cleared_") && name.endsWith(".xml") }
            ?.forEach { f -> context.deleteSharedPreferences(f.name.removeSuffix(".xml")) }
    }
}
