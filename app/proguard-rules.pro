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
