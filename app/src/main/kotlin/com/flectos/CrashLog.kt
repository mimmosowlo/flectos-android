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
 * Il file resta nello storage privato dell'app. Contiene tipi ed eccezioni, non
 * messaggi né chiavi; viene condiviso solo se l'utente lo copia esplicitamente.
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
     * Dove scrivere il file. Si preferisce lo storage esterno PRIVATO dell'app
     * (`Android/data/<pkg>/files/`): è raggiungibile con un file manager senza root,
     * quindi l'utente può leggere e inviare il crash anche quando l'app non si apre
     * più — che è esattamente il caso in cui serve. Se non disponibile (storage non
     * montato) si ripiega su filesDir, leggibile solo dall'app stessa.
     */
    private fun target(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, FILE_NAME)

    private fun write(context: Context, thread: Thread, error: Throwable) {
        val when_ = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val text = buildString {
            appendLine("$when_  thread=${thread.name}")
            appendLine("versione=${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine()
            append(stack)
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
