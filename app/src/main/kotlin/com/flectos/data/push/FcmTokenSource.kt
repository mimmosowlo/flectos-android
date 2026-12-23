package com.flectos.data.push

/**
 * Il token Google (FCM) del dispositivo. L'implementazione vera sta solo nella
 * versione play (`app/src/play`); la foss ne ha una che dice "non disponibile",
 * cosi' il resto dell'app non sa nulla di Firebase.
 */
interface FcmTokenSource {
    /** False nella versione foss, o se Google Play Services manca. */
    val available: Boolean

    /** Il token attuale, generandolo se serve. Null se non ottenibile. */
    suspend fun token(): String?

    /** Butta via il token: chi passa ad altra modalita' non resta raggiungibile da Google. */
    suspend fun delete()
}
