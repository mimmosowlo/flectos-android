package com.flectos

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "CrashLog"
private const val FILE_NAME = "last-crash.txt"
private const val MAX_CHARS = 16_000

/**
 * Salva su file lo stack trace dell'ultimo crash, per poterlo leggere dall'app.
 *
 * Esiste perché logcat richiede un cavo USB e adb: chi usa l'app da remoto non ha modo
 * di dire *perché* è crashata, e un crash all'avvio non lascia nemmeno il tempo di
 * aprire una schermata. Il file viene scritto dall'handler globale delle eccezioni e
 * mostrato in Impostazioni → Diagnostica al riavvio successivo.
 *
 * Volutamente NON usa il database (è cifrato e può essere proprio ciò che non si apre)
 * né Hilt: deve funzionare anche quando l'inizializzazione dell'app fallisce.
 *
 * Contiene tipi di eccezione e stack trace. NON i messaggi delle eccezioni: quelli
 * in questo progetto finiscono per contenere pezzi di payload — Gson ci mette
 * dentro il frammento JSON malformato, gli uploader il corpo della risposta del
 * server — e "contiene tipi, non messaggi" era un'affermazione che nessuna riga
 * di codice faceva rispettare. Ora la fa rispettare [redigi].
 */
object CrashLog {

    fun install(context: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(context, thread, error) }
            // Si passa la palla all'handler di sistema: l'app deve comunque morire
            // come si aspetta Android, altrimenti resta in uno stato indefinito.
            previous?.uncaughtException(thread, error)
        }
    }

    /**
     * Dove scrivere il file: `filesDir`, cioè storage privato leggibile SOLO
     * dall'app.
     *
     * Prima si preferiva `getExternalFilesDir(null)` — `Android/data/<pkg>/files/`
     * — apposta perché fosse raggiungibile con un file manager senza root. Il
     * ragionamento (l'utente deve poter recuperare il crash anche se l'app non
     * si apre) è buono, ma il prezzo è che uno stack trace di un'app di
     * messaggistica cifrata diventa un file che altro software sul dispositivo
     * può leggere. Il recupero resta possibile: l'app lo mostra in Diagnostica e
     * lo copia negli appunti su richiesta.
     */
    private fun target(context: Context): File = File(context.filesDir, FILE_NAME)

    /**
     * Toglie dal testo i MESSAGGI delle eccezioni, tenendo tipi e stack trace.
     *
     * Un messaggio di eccezione qui dentro può contenere dati: Gson ci mette il
     * frammento JSON che non è riuscito a leggere (cioè pezzi di ciphertext o,
     * peggio, di plaintext appena decifrato), gli uploader ci mettono il corpo
     * della risposta del server, SQLCipher il nome del file. Il tipo e la riga
     * bastano a diagnosticare; il messaggio è quello che non deve uscire.
     *
     * Le righe di stack (`\tat pkg.Classe.metodo(File.kt:42)`) restano intatte.
     */
    private val EXCEPTION_CLASS_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_.$]*\\.[A-Za-z_][A-Za-z0-9_$]*$")

    internal fun redigi(testo: String): String {
        val out = mutableListOf<String>()
        var insideExceptionMessage = false
        for (riga in testo.lineSequence()) {
            val trimmed = riga.trimStart()
            if ((trimmed.startsWith("at ") && trimmed.contains('(')) || (trimmed.startsWith("... ") && trimmed.endsWith(" more"))) {
                insideExceptionMessage = false
                out += riga
                continue
            }
            val indent = riga.takeWhile { it == ' ' || it == '\t' }
            val linePrefix = when {
                trimmed.startsWith("Caused by: ") -> "Caused by: "
                trimmed.startsWith("Suppressed: ") -> "Suppressed: "
                else -> ""
            }
            if (insideExceptionMessage && linePrefix.isEmpty()) continue
            val rest = trimmed.removePrefix(linePrefix)
            val i = rest.indexOf(": ")
            if (i >= 0) {
                val cls = rest.substring(0, i)
                if (EXCEPTION_CLASS_REGEX.matches(cls)) {
                    out += "$indent$linePrefix$cls: [messaggio omesso]"
                    insideExceptionMessage = true
                    continue
                }
            }
            out += riga
        }
        return out.joinToString("\n")
    }

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val when_ = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val text = buildString {
            appendLine("$when_  thread=${thread.name}")
            appendLine("versione=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine()
            append(redigi(stack))
        }.take(MAX_CHARS)
        val file = target(context)
        file.writeText(text)
        Log.e(TAG, "Crash salvato in ${file.absolutePath}")
    }

    /** Ultimo crash registrato, o null. */
    fun read(context: Context): String? =
        target(context).takeIf { it.exists() }?.let {
            runCatching { it.readText() }.getOrNull()
        }

    /** Percorso mostrato all'utente, per andarlo a prendere con un file manager. */
    fun path(context: Context): String = target(context).absolutePath

    fun clear(context: Context) {
        runCatching { target(context).delete() }
    }
}
