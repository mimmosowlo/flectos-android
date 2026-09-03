# Bouncy Castle
-keep class org.bouncycastle.** { *; }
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

# SQLCipher (native library + JNI)
-keep class net.sqlcipher.** { *; }
-keep class net.sqlcipher.database.* { *; }
-dontwarn net.sqlcipher.**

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

# Le classi con metodi chiamati dal nativo sono annotate: la regola sopra le
# copre gia' tutte, questa e' la rete di sicurezza se un domani si restringesse.
-keepclasseswithmembernames class * {
    @org.webrtc.CalledByNative <methods>;
}
