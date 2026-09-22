package com.flectos.util

import okhttp3.ResponseBody
import okio.Buffer
import java.io.IOException

/**
 * Legge un corpo HTTP con un TETTO di dimensione, mentre lo legge.
 *
 * FL-46 (audit 2026-09-21): il download del backup usava `body.bytes()` senza
 * limite. Il server da cui si scarica arriva dal PUNTATORE del backup, e il
 * puntatore è sì firmato dall'utente ma è pur sempre un input: un server ostile
 * (o solo rotto) può rispondere con uno stream infinito, e `bytes()` se lo tiene
 * tutto in memoria finché l'app muore.
 *
 * Perché due controlli e non uno: `contentLength()` può MANCARE (risposte
 * chunked) o MENTIRE (è un'affermazione del server). Il controllo sul valore
 * dichiarato evita di allocare quando il server è onesto; il tetto durante la
 * lettura è quello che vale davvero. Stesso schema di `BlossomUploader.download`
 * (lì il limite è `MAX_MEDIA_BYTES`), che era già scritto bene.
 *
 * Nota: questo NON limita la memoria che il socket bufferizza a monte; quello
 * dipende dal client HTTP. Limita la copia che facciamo noi e l'allocazione
 * dell'array finale, che è la parte che cresce senza tetto con `bytes()`.
 */
fun leggiCorpoConTetto(body: ResponseBody, maxBytes: Long, etichetta: String): ByteArray {
    val dichiarati = body.contentLength()
    if (dichiarati > maxBytes) {
        throw IOException("$etichetta troppo grande: $dichiarati byte (oltre $maxBytes)")
    }
    val out = Buffer()
    var letti = 0L
    val source = body.source()
    while (true) {
        val n = source.read(out, 64L * 1024L)
        if (n == -1L) break
        letti += n
        if (letti > maxBytes) {
            throw IOException("$etichetta troppo grande: oltre $maxBytes byte")
        }
    }
    return out.readByteArray()
}
