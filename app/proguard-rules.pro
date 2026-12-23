# Bouncy Castle (F-64): lo usiamo SOLO via import diretti (KeyManager, DriveCrypto,
# NostrCurveParams...), mai come provider JCE né via riflessione. I riferimenti
# diretti bastano a R8 per tenere ciò che serve: il blanket keep de-obfuscava
# l'intera superficie crypto nell'APK di release, regalando una mappa pronta
# del codice che questa app protegge. Se un domani si registrasse BC come
# provider (Security.addProvider) servirebbe di nuovo un keep — e andrebbe
# scritto qui perché il motivo si dimentica.
-dontwarn org.bouncycastle.**

# Gson
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes EnclosingMethod
-keepattributes InnerClasses
-dontwarn sun.misc.**
-keep class com.google.gson.** { *; }

# Mantieni i campi delle classi serializzate/deserializzate con Gson.
# SENZA queste regole, R8 rinomina id/pubkey/kind/tags/content/sig di NostrEvent
# e Gson emette JSON con nomi obfuscati che TUTTI i relay Nostr rifiutano.
-keep class com.flectos.domain.model.** { <fields>; }
-keep class com.flectos.data.local.entities.** { <fields>; }

# Backup: BackupSnapshot e' serializzata con Gson nel restore del formato v1
# legacy. Senza questa regola R8 ne rinomina i campi (pubkey/dbVersion/
# createdAt/tables) e il restore falliva con "Snapshot senza 'tables'" SOLO
# nelle build minificate (il formato canonico v2 costruisce JsonObject espliciti
# e non dipende dalla riflessione, ma il percorso legacy resta).
-keep class com.flectos.data.backup.** { *; }

# Modelli Gson che vivono FUORI dai due package qui sopra. Senza queste regole R8
# ne rinomina i campi — che Gson cerca per nome — e può fondere o rendere astratte
# le classi. In release l'app falliva così, aprendo il piano inbox:
#   "Abstract classes can't be instantiated! ... Class name: q6.x3"
# (vedi https://github.com/google/gson/blob/main/Troubleshooting.md#r8-abstract-class)
#
# Il guasto esiste SOLO nelle build minificate: il build-check di debug non lo
# vede, quindi va tenuto in conto quando si aggiunge un modello nuovo.
#
# Entitlement e piani (inbox, Blossom): risposte di /api/entitlement/* e
# /api/blossom/usage. Rotte queste, l'app crede di non avere alcun piano attivo.
-keep class com.flectos.data.repository.Entitlement* { *; }
-keep class com.flectos.data.repository.Blossom* { *; }
-keep class com.flectos.data.repository.StorageUsage { *; }
-keep class com.flectos.data.repository.TiersResponse { *; }
# Registro multi-account: serializzato in JSON nello store cifrato. Se si rompe,
# gli account registrati diventano invisibili.
-keep class com.flectos.data.repository.AccountsRepository$Account { *; }
# Manifest del Drive e descrittori di condivisione.
-keep class com.flectos.domain.drive.** { *; }
# Budget degli squilli (F-20): serializzato in JSON nello store cifrato. Se R8
# ne rinomina i campi, Gson non li ritrova e a ogni riavvio il budget riparte da
# zero — cioe' il limite anti-molestia smette di essere persistente proprio nelle
# build che gli utenti installano, e in silenzio.
-keep class com.flectos.domain.calls.StatoSquilli { *; }
# Manifest degli aggiornamenti in-app (varianti directPlay / directFoss).
-keep class com.flectos.domain.update.** { *; }
# Blob backup passkey NIP-78 (kind:30078, interoperabile col sito web).
-keep class com.flectos.domain.crypto.PasskeyBlob { *; }

# Preserva i campi annotati con @SerializedName anche se la classe viene obfuscata.
-keepclassmembers,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}

# TypeToken di Gson (necessario per generics)
-keep,allowobfuscation,allowshrinking class com.google.gson.reflect.TypeToken
-keep,allowobfuscation,allowshrinking class * extends com.google.gson.reflect.TypeToken

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Hilt
-keep class dagger.hilt.** { *; }

# SQLCipher (native library + JNI) — coordinate net.zetetic dal F-38.
# I metodi nativi si conservano per nome (il .so li risolve a runtime); le
# classi Java non servono interamente in chiaro, non sono riflessive.
-keepclasseswithmembernames class net.zetetic.database.** {
    native <methods>;
}
-dontwarn net.zetetic.**

# Biometric (androidx.biometric): FragmentActivity cast e callback interni
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# WebRTC (io.github.webrtc-sdk:android) — libreria NATIVA con callback JNI.
#
# Il C++ risolve queste classi e questi metodi PER NOME a runtime: R8 non li
# vede referenziati da nessuna parte del codice Kotlin e li rinomina o li
# elimina. Il guasto non compare in debug — dove la minificazione e' spenta — ma
# solo nell'APK di release, sotto forma di crash o di chiamata che non si
# aggancia mai. Stessa classe di trappola gia' incontrata con i modelli Gson.
#
# Da tenere finche' la libreria e' in uso: aggiungerla e' gratis, toglierla per
# sbaglio si paga in produzione.
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# jni_zero: il ponte JNI generato che libwebrtc si porta dietro. NON e' sotto
# org.webrtc, quindi la regola qui sopra non lo copriva — ed e' esattamente cosi'
# che l'app moriva.
#
# La primissima cosa che fa JNI_OnLoad e' cercare `org.jni_zero.JniZero` e
# chiamarne il metodo statico `init()[Ljava/lang/Object;`. Nessuna riga di Kotlin
# la nomina: R8 la eliminava per intero, la FindClass tornava null, e la JVM
# abortiva dentro GetStaticMethodID — SIGABRT immediato all'apertura della prima
# chiamata, solo in release:
#
#   JNI DETECTED ERROR IN APPLICATION: java_class == null
#       in call to GetStaticMethodID
#
# Verificato sul dex dell'APK installato: 434 classi org.webrtc presenti, zero
# classi org.jni_zero. Serve tutto il package: init() restituisce un array che
# il nativo riempie con altre classi dello stesso (JniZero$Natives, CommonApis).
-keep class org.jni_zero.** { *; }
-keepclassmembers class org.jni_zero.** { *; }
-dontwarn org.jni_zero.**

# Le classi con metodi chiamati dal nativo sono annotate: le regole sopra le
# coprono gia' tutte, questa e' la rete di sicurezza se un domani si
# restringessero. L'annotazione esiste in entrambi i package.
-keepclasseswithmembernames class * {
    @org.webrtc.CalledByNative <methods>;
}
-keepclasseswithmembernames class * {
    @org.jni_zero.CalledByNative <methods>;
}

# ── Log ─────────────────────────────────────────────────────────────────────
# In release i ~200 Log.* dell'app finivano in logcat. La disciplina sui
# contenuti è buona (niente plaintext, niente chiavi, pubkey troncate), ma quel
# che resta — URL di relay, domini NIP-05, id di gruppo, kind delle chiamate —
# racconta comunque CON CHI si parla e QUANDO, che è esattamente ciò che questa
# app esiste per non far sapere. Da Android 11 logcat non è più leggibile da
# un'app qualsiasi senza permessi di sistema, ma resta accessibile via adb, nei
# bug report e ai processi OEM privilegiati.
#
# `assumenosideeffects` dice a R8 che queste chiamate non hanno effetti
# osservabili, quindi può eliminarle del tutto — argomenti compresi, incluse le
# interpolazioni di stringa che li costruiscono. Vale SOLO per la build
# minificata: in debug i log restano tutti.
#
# `Log.e` e `Log.wtf` NON sono qui: un crash o un guasto grave deve restare
# diagnosticabile, ed è la categoria che l'utente ci riporta.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
}
