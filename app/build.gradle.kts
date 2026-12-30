import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
    alias(libs.plugins.screenshot)
}

// Legge local.properties per le credenziali keystore (mai nel repo)
val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) load(f.inputStream())
}

android {
    namespace = "com.flectos"
    compileSdk = 37
    compileSdkMinor = 1

    // Le anteprime Compose chiedono QUESTA riga E quella in `gradle.properties`:
    // il plugin controlla due volte, e i due messaggi d'errore dicono quale manca.
    //
    // Senza la property in `gradle.properties` (verificato togliendola):
    //   Please enable screenshotTest source set first to apply the screenshot test
    //   plugin. Add "android.experimental.enableScreenshotTest=true" to gradle.properties
    // — fallisce all'APPLICAZIONE del plugin, prima che `android {}` esista.
    //
    // Senza questa riga (verificato commentandola):
    //   Please enable screenshotTest source set in module first to apply the
    //   screenshot test plugin. Add "experimentalProperties[...] = true" to the
    //   android block of the module's build file
    // — la property di progetto c'e' gia', ma la source set del modulo no.
    //
    // Nessuna delle due e' ridondante: non toglietene una "per pulizia".
    // Il warning "option setting ... is experimental" che la property si porta
    // dietro e' silenziato in `gradle.properties`; vedi li' per il perche'.
    experimentalProperties["android.experimental.enableScreenshotTest"] = true

    defaultConfig {
        applicationId = "com.flectos.app"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // Solo 64 bit. `armeabi-v7a` è stato tolto in vista delle chiamate
            // (NIP-AC), che portano dentro libwebrtc: una libreria nativa da
            // diversi MB PER ARCHITETTURA.
            //
            // Il punto non è il download. Con minSdk 26 e AGP moderno le
            // librerie native non vengono estratte all'installazione: restano
            // dentro l'APK, che il sistema conserva intero. In un APK universale
            // la copia `armeabi-v7a` occuperebbe quindi spazio per sempre anche
            // sui telefoni a 64 bit, senza essere mai eseguita.
            //
            // Chi resta fuori: solo device a 32 bit puri, cioè hardware
            // economico anteriore al 2016. Con minSdk 26 (Android 8.0, fine
            // 2017) la sovrapposizione con i device supportati è minima — il
            // 64 bit era già lo standard.
            //
            // L'alternativa erano gli split per ABI: dimezzano il peso ma
            // impongono un versionCode diverso per architettura, più artefatti
            // per release, la riconfigurazione di Obtainium per chi ha già
            // l'app, e un "che APK hai installato?" in più a ogni segnalazione.
            // Restano disponibili se un domani il peso tornerà a essere un tema.
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Il keystore c'è solo dove la release va firmata davvero (macchina del
    // maintainer, job di release). In CI non c'è, ed è voluto: il build-check
    // fa `assembleRelease` NON firmata per far girare R8 — è l'unico modo di
    // accorgersi dei difetti che esistono solo nelle build minificate, e per
    // quello la firma non serve. Con signingConfig sempre agganciata, AGP
    // fallirebbe con "missing required property 'storeFile'".
    val keystorePath = localProperties.getProperty("KEYSTORE_PATH")
    val keystoreFile = keystorePath?.let { rootProject.file(it) }?.takeIf { it.exists() }

    signingConfigs {
        create("release") {
            storeFile = keystoreFile
            storePassword = localProperties.getProperty("KEYSTORE_PASSWORD")
            keyAlias = localProperties.getProperty("KEY_ALIAS")
            keyPassword = localProperties.getProperty("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            // F-64: senza shrink delle risorse, l'APK di release si portava
            // dietro tutto ciò che R8 aveva già sganciato dal codice.
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // null = APK non firmato. Vedi il commento su keystoreFile.
            signingConfig = if (keystoreFile != null) signingConfigs.getByName("release") else null
        }
        debug {
            // debug usa il debug keystore automatico di Android Studio
            applicationIdSuffix = ".debug"
        }
    }

    // Quattro varianti con lo stesso applicationId e la stessa firma:
    //  - play:        Play Store (FCM attivo, NESSUN self-updater, NESSUN REQUEST_INSTALL_PACKAGES).
    //  - foss:        F-Droid (zero codice Google, NESSUN self-updater, NESSUN REQUEST_INSTALL_PACKAGES).
    //  - directPlay:  distribuzione diretta beta con FCM + self-updater verificato via flectos.com/R2.
    //  - directFoss:  distribuzione diretta beta senza Google + self-updater verificato via flectos.com/R2.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_FCM", "true")
            buildConfigField("boolean", "HAS_SELF_UPDATE", "false")
            buildConfigField("String", "UPDATE_VARIANT", "\"\"")
        }
        create("foss") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_FCM", "false")
            buildConfigField("boolean", "HAS_SELF_UPDATE", "false")
            buildConfigField("String", "UPDATE_VARIANT", "\"\"")
        }
        create("directPlay") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_FCM", "true")
            buildConfigField("boolean", "HAS_SELF_UPDATE", "true")
            buildConfigField("String", "UPDATE_VARIANT", "\"directPlay\"")
        }
        create("directFoss") {
            dimension = "distribution"
            buildConfigField("boolean", "HAS_FCM", "false")
            buildConfigField("boolean", "HAS_SELF_UPDATE", "true")
            buildConfigField("String", "UPDATE_VARIANT", "\"directFoss\"")
        }
    }

    // Condivisione pulita dei moduli per canale/notifiche senza duplicare sorgenti:
    // - `src/store/kotlin` -> NoOpAppUpdater (play, foss)
    // - `src/direct/kotlin` -> DirectAppUpdater (directPlay, directFoss)
    // - `src/play/kotlin` -> FCM (play, directPlay)
    // - `src/foss/kotlin` -> FcmModule no-op (foss, directFoss)
    sourceSets {
        getByName("play") {
            kotlin.directories.add("src/store/kotlin")
        }
        getByName("foss") {
            kotlin.directories.add("src/store/kotlin")
        }
        getByName("directPlay") {
            kotlin.directories.add("src/play/kotlin")
            kotlin.directories.add("src/direct/kotlin")
        }
        getByName("directFoss") {
            kotlin.directories.add("src/foss/kotlin")
            kotlin.directories.add("src/direct/kotlin")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }


    buildFeatures {
        compose = true
        buildConfig = true
    }

    // F-Droid: disabilita il blocco cifrato DEPENDENCY_INFO_BLOCK che AGP
    // inserisce di default nell'APK/AAB (leggibile solo da Google) e che
    // impedirebbe la build riproducibile e l'approvazione su F-Droid.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        // Genera `res/xml/locales_config.xml` dalle cartelle `values-*` e lo
        // dichiara nell'`<application>` del manifest unificato.
        //
        // Serve a due cose distinte, e la seconda e' quella che si dimentica:
        // il selettore DENTRO l'app funziona anche senza (usa
        // `AppCompatDelegate`), ma senza questo file il sistema non sa quali
        // lingue Flectos parla, quindi Impostazioni di sistema → App → Flectos →
        // Lingua mostrerebbe una lista vuota o sbagliata, e su Android 13+ e'
        // li' che l'utente cerca la lingua per prima.
        //
        // Aggiungere una lingua = aggiungere `values-xx/`. Non si tocca questo
        // file, e non si tocca il manifest.
        generateLocaleConfig = true
    }

    // Room schema export: genera un JSON della struttura DB ad ogni versione.
    // Utile per audit delle migrazioni e debugging.
    //
    // La cartella e' UNA SOLA per tutte le varianti, e non e' configurabile per
    // variante con KSP. Vedi il vincolo di ordinamento in fondo al file: senza,
    // kspDebugKotlin e kspReleaseKotlin ci scrivono dentro insieme.
    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    testOptions {
        unitTests {
            // Richiesto da Robolectric per caricare il pacchetto di risorse.
            isIncludeAndroidResources = true
        }
    }

    // Guardrail Lint: promuove a errore bloccante le categorie di bug/performance/igiene
    // gia' azzerate, cosi' non possono rientrare silenziosamente in nessun commit.
    lint {
        error += setOf(
            "Wakelock",
            "WakelockTimeout",
            "AutoboxingStateCreation",
            "ComposableNaming",
            "ApplySharedPref",
            "UnusedResources",
        )
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
        jniLibs {
            // Queste quattro librerie arrivano precompilate (AndroidX, DataStore,
            // libwebrtc, SQLCipher) senza le sezioni di debug che `llvm-strip` si
            // aspetta. AGP tentava di stripparle a ogni build, falliva e lo diceva
            // ad alta voce:
            //
            //   Unable to strip the following libraries, packaging them as they are:
            //   libandroidx.graphics.path.so, libdatastore_shared_counter.so,
            //   libjingle_peerconnection_so.so, libsqlcipher.so
            //
            // Il messaggio "packaging them as they are" e' la descrizione esatta di
            // cio' che succedeva: l'APK conteneva il file originale. Dichiararle qui
            // non cambia un byte dell'output — dice ad AGP di non provarci, che e'
            // l'unica cosa che il warning chiedeva. Il peso non aumenta: era gia'
            // quello. Se un domani servisse stripparle davvero, la strada e' il
            // `debugSymbolLevel` in `ndk {}`, non un tentativo a ogni build.
            keepDebugSymbols += listOf(
                "**/libandroidx.graphics.path.so",
                "**/libdatastore_shared_counter.so",
                "**/libimage_processing_util_jni.so",
                "**/libjingle_peerconnection_so.so",
                "**/libsqlcipher.so",
                "**/libsurface_util_jni.so",
            )
        }
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.extended)
    implementation(libs.activity.compose)
    implementation(libs.navigation.compose)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.okhttp)
    debugImplementation(libs.okhttp.logging)

    implementation(libs.bouncycastle)
    implementation(libs.coroutines.android)

    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.lifecycle.runtime.compose)

    implementation(libs.coil.compose)
    // Coil 3 esternalizza il network fetcher: senza questo modulo AsyncImage
    // non scarica HTTPS — l'avatar resta vuoto anche con flag attivo.
    implementation(libs.coil.network.okhttp)
    implementation(libs.gson)
    // Chiamate voce/video (NIP-AC): libwebrtc precompilata.
    implementation(libs.webrtc)
    implementation(libs.datastore.preferences)
    // SECURITY (C-1): database SQLite cifrato at rest. La passphrase è derivata
    // da una chiave random in EncryptedSharedPreferences (Android Keystore).
    implementation(libs.sqlcipher)
    implementation(libs.sqlite)

    // QR Code (S49)
    implementation(libs.zxing)
    // Scansione QR (anteprima + analisi fotogrammi); la decodifica e' zxing.
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)

    // Sveglia push. UnifiedPush in tutte; Firebase SOLO nelle varianti play e directPlay.
    implementation(libs.unifiedpush.connector)
    "playImplementation"(libs.firebase.messaging)
    "directPlayImplementation"(libs.firebase.messaging)

    // Passkey (Credential Manager + WebAuthn PRF). Core AndroidX in tutte le varianti;
    // il bridge Play Services SOLO in play / directPlay (zero codice Google in foss).
    implementation(libs.androidx.credentials)
    "playImplementation"(libs.androidx.credentials.play.services.auth)
    "directPlayImplementation"(libs.androidx.credentials.play.services.auth)

    implementation(libs.biometric)
    implementation(libs.appcompat)

    // Test harness JVM-only (no instrumented). Per i moduli puri (logica di trust,
    // anti-rollback) basta JUnit.
    testImplementation(libs.junit)
    // Robolectric serve a UNA cosa sola: `android.util.Base64`, usata da Nip44 per
    // il payload NIP-44. Senza, i vettori ufficiali di decifratura e il payload
    // d'oro condiviso col web non sono eseguibili in JVM puro.
    //
    // L'alternativa era passare a java.util.Base64 (minSdk 26 lo permette), ma
    // avrebbe cambiato il percorso di decifratura di OGNI messaggio per comodita'
    // di test: un decoder anche solo piu' severo su padding o spazi renderebbe
    // illeggibile cio' che oggi si legge. Robolectric esegue invece la VERA
    // implementazione AOSP, quindi il comportamento spedito non cambia di una riga.
    testImplementation(libs.robolectric)
    // Test STRUMENTATI (FL-73). Girano sul device o sull'emulatore
    // (`./gradlew :app:connectedDebugAndroidTest`), non in JVM: sono l'unico posto
    // dove SQLCipher apre un file vero, l'AndroidKeyStore custodisce una chiave
    // vera e la cache dell'app e' un filesystem vero. In JVM quei tre moduli sono
    // finti, ed e' esattamente il buco che FL-73 segnalava.
    //
    // Il runner e' gia' dichiarato in `defaultConfig`
    // (`androidx.test.runner.AndroidJUnitRunner`): senza queste due dipendenze
    // non ci sarebbe niente da eseguire, senza il runner l'instrumentazione non
    // partirebbe.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    screenshotTestImplementation(libs.compose.ui.tooling)
    screenshotTestImplementation(libs.screenshot.validation.api)
}

// Room scrive lo schema in `$projectDir/schemas`, una cartella sola per TUTTE
// le varianti — KSP non permette di darne una per variante.
//
// `Database.exportSchema` rilegge il file se esiste, per confrontarlo con quello
// nuovo. Ma kspDebugKotlin e kspReleaseKotlin girano in PARALLELO e ci scrivono
// dentro insieme: una task crea il file, e prima che ci abbia scritto l'altra lo
// legge a zero byte. Il guasto e' questo, testualmente:
//
//     androidx.room.vo.Database.exportSchema
//     JsonDecodingException: Expected start of the object '{', but had 'EOF'
//     JSON input:
//
// Non si vedeva finche' nessun comando costruiva le due varianti insieme.
// `./gradlew test` lo fa (compila i test unitari di debug E di release), ed e'
// il primo che sia mai girato in CI. assembleDebug e assembleRelease sono
// invocazioni separate e sequenziali, quindi non collidevano.
//
// Il vincolo e' d'ordine, non di dipendenza: non forza a eseguire l'altra task,
// dice solo che se ci sono entrambe non devono sovrapporsi.
//
// Con le quattro varianti (play/foss/directPlay/directFoss) le task KSP diventano otto,
// e la regola vale fra tutte: ognuna aspetta quelle che la precedono in questa lista.
val kspInOrdine = listOf(
    "kspPlayDebugKotlin",
    "kspFossDebugKotlin",
    "kspDirectPlayDebugKotlin",
    "kspDirectFossDebugKotlin",
    "kspPlayReleaseKotlin",
    "kspFossReleaseKotlin",
    "kspDirectPlayReleaseKotlin",
    "kspDirectFossReleaseKotlin",
)
kspInOrdine.forEachIndexed { i, nome ->
    tasks.matching { it.name == nome }.configureEach { mustRunAfter(kspInOrdine.take(i)) }
}

// Stesso genere di guasto, comparso con AGP 9: le analisi di lint di una variante
// leggono anche `build/kspCaches/<altra variante>/backups`, una cartella che esiste
// solo MENTRE quella KSP gira (inclusi i task `ksp*UnitTestKotlin`). In parallelo,
// un lint falliva con FileNotFoundException o errore Kotlin FIR.
// Anche qui solo ordine: se ci sono entrambe, lint aspetta che ogni KSP abbia finito.
val kspTutte = tasks.matching { it.name.startsWith("ksp") && it.name.endsWith("Kotlin") }
tasks.matching { it.name.startsWith("lintAnalyze") || it.name.startsWith("lintVitalAnalyze") }.configureEach { mustRunAfter(kspTutte) }

// F-Droid: nei build puramente `foss` il plugin Google Services non viene
// applicato affatto (zero task Google). Nei build multi-variante o `play`
// resta applicato con strategia IGNORE per i flavor senza google-services.json.
val isFossOnlyBuild = gradle.startParameter.taskNames.isNotEmpty() &&
    gradle.startParameter.taskNames.all { it.contains("Foss", ignoreCase = true) }

if (!isFossOnlyBuild) {
    apply(plugin = "com.google.gms.google-services")
    extensions.configure<com.google.gms.googleservices.GoogleServicesPlugin.GoogleServicesPluginConfig> {
        missingGoogleServicesStrategy =
            com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy.IGNORE
    }
}

// AGP 9: Kotlin e' integrato nel plugin Android (niente piu' `kotlin-android`), e
// `kotlinOptions` dentro `android {}` non esiste piu'.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Guardrail: qualsiasi warning Kotlin (API deprecate, `?.`/`?:`/`!!`
        // ridondanti, variabili inutilizzate) fallisce subito la compilazione.
        allWarningsAsErrors.set(true)
    }
}
