package com.flectos.domain.drive

/**
 * Stato di un upload interrotto ma riprendibile.
 *
 * La chiave del file è ciò che rende riusabili i chunk già caricati: i chunk
 * sono cifrati con quella, quindi rigenerarla a ogni tentativo (com'era prima)
 * significa che il server non può riconoscere nulla e un retry riparte da zero.
 * Il campo vive in memoria, per la sessione dell'app: persisterlo vorrebbe dire
 * tenere una chiave di decifratura su disco e gestirne la pulizia, per coprire un
 * caso — l'app uccisa a metà upload — che l'utente risolve riprovando.
 *
 * [testaSha] è lo sha dei primi [DriveUploadResume.TESTA_BYTE] byte del file, e
 * [total] il numero di chunk in cui il file è stato spezzato: la lista [chunks]
 * contiene solo quelli CARICATI, e da sola non direbbe se la geometria è la
 * stessa (un file da 10 chunk interrotto al terzo ne ha tre, e senza [total]
 * sembrerebbe un file da tre).
 */
data class UploadResume(
    val fileKey: ByteArray,
    val total: Int,
    val chunks: List<DriveChunk>,
    val testaSha: String,
) {
    // `fileKey` è un ByteArray: equals/hashCode di default confrontano i
    // riferimenti, e il data class li genererebbe sbagliati. Questa classe non
    // finisce in set o mappe per valore (la mappa è per impronta), ma un equals
    // che mente è una trappola per il prossimo che la usa.
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is UploadResume &&
                    fileKey.contentEquals(other.fileKey) &&
                    total == other.total &&
                    chunks == other.chunks &&
                    testaSha == other.testaSha
                )

    override fun hashCode(): Int {
        var h = fileKey.contentHashCode()
        h = 31 * h + total
        h = 31 * h + chunks.hashCode()
        h = 31 * h + testaSha.hashCode()
        return h
    }
}

/**
 * Le decisioni della ripresa, pure e verificabili senza un server.
 *
 * Gemello di `improntaFile`/`testaSha`/`salta` in `src/lib/drive/driveService.ts`.
 *
 * ── Perché un'impronta non basta ────────────────────────────────────────────
 *
 * Nome, dimensione e data di modifica sono un INDIZIO, non una prova: due file
 * diversi possono condividerli. Riprendere significa riusare i chunk già
 * caricati per posizione, quindi un incrocio fra due file produrrebbe un file
 * corrotto che l'utente scoprirebbe solo al download — il modo peggiore di
 * scoprire un difetto. I primi 64 KiB di contenuto rendono l'incrocio
 * impossibile, e costano nulla anche su un file da GB.
 */
object DriveUploadResume {

    /** Byte di contenuto che si confrontano per riconoscere lo stesso file. */
    const val TESTA_BYTE = 64 * 1024

    /** Impronta del file: nome, dimensione e data di modifica (vedi sopra). */
    fun impronta(nome: String, size: Long, lastModified: Long): String = "$nome\u0000$size\u0000$lastModified"

    /**
     * Dimensione attesa del chunk [i].
     *
     * L'ultimo è quasi sempre più corto degli altri, e sbagliarlo di un byte
     * produce un file che si decifra male o non si decifra affatto. Qui è una
     * funzione sola, verificabile, invece di un `if` sparso nel ciclo.
     */
    fun dimensioneChunk(i: Int, fileSize: Long, chunkSize: Int): Int {
        val inizio = i.toLong() * chunkSize
        val rimanente = fileSize - inizio
        return minOf(chunkSize.toLong(), rimanente).coerceAtLeast(0L).toInt()
    }

    /**
     * Lo stato salvato si può usare per QUESTO upload?
     *
     * Quattro condizioni, tutte necessarie:
     *  - la geometria combacia: stesso numero di chunk TOTALI, non di chunk
     *    caricati (vedi [UploadResume.total]);
     *  - almeno un chunk è già su Blossom, e non tutti (con zero non c'è niente
     *    da riprendere, con tutti non c'è niente da fare);
     *  - i primi byte sono gli stessi (l'impronta da sola può combaciare per due
     *    file diversi: vedi sopra);
     *  - quei primi byte si sono POTUTI leggere.
     *
     * L'ultima condizione è la meno ovvia e la più importante. `testaDi`
     * restituisce stringa vuota quando lo stream non sa tornare indietro, cioè
     * quando il contenuto NON è stato verificato. Accettare due stringhe vuote
     * come «uguali» farebbe passare la verifica proprio nel caso in cui non è
     * stata fatta, e due file con lo stesso nome, la stessa dimensione e la
     * stessa data si scambierebbero i chunk — il file corrotto che tutta questa
     * classe esiste per impedire, ricomparso dalla porta di servizio.
     *
     * Senza verifica non si riprende: si ricarica da capo. Costa banda, non
     * dati.
     */
    fun riprendibile(stato: UploadResume?, total: Int, testaSha: String): Boolean =
        stato != null &&
            testaSha.isNotEmpty() &&
            stato.testaSha.isNotEmpty() &&
            stato.total == total &&
            stato.chunks.isNotEmpty() &&
            stato.chunks.size < total &&
            stato.testaSha == testaSha

    /** Byte da saltare nello stream per arrivare al primo chunk da caricare. */
    fun byteDaSaltare(chunkSize: Int, done: Int): Long = chunkSize.toLong() * done
}
