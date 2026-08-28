import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

// Legge local.properties per le credenziali keystore (mai nel repo)
val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) load(f.inputStream())
}

android {
    namespace = "com.flectos"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.flectos.app"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        create("release") {
            storeFile = localProperties.getProperty("KEYSTORE_PATH")
                ?.let { rootProject.file(it) }
            storePassword = localProperties.getProperty("KEYSTORE_PASSWORD")
            keyAlias = localProperties.getProperty("KEY_ALIAS")
            keyPassword = localProperties.getProperty("KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // debug usa il debug keystore automatico di Android Studio
            applicationIdSuffix = ".debug"
        }
    }

    lint {
        // Bug del detector lifecycle-lint 2.9.0 con Kotlin Analysis API 2.1.x:
        // KaCallableMemberCall è diventata interfaccia in 2.1.0 ma il detector
        // la cerca come classe → IncompatibleClassChangeError al lint check.
        // Disabilitato fino a fix upstream in lifecycle-lint.
        disable += "NullSafeMutableLiveData"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Room schema export: genera un JSON della struttura DB ad ogni versione.
    // Utile per audit delle migrazioni e debugging.
    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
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
    implementation(libs.retrofit)
    implementation(libs.retrofit.gson)

    implementation(libs.bouncycastle)
    implementation(libs.coroutines.android)

    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.ktx)

    implementation(libs.coil.compose)
    // Coil 3 esternalizza il network fetcher: senza questo modulo AsyncImage
    // non scarica HTTPS — l'avatar resta vuoto anche con flag attivo.
    implementation(libs.coil.network.okhttp)
    implementation(libs.security.crypto)
    implementation(libs.gson)
    implementation(libs.datastore.preferences)
    // SECURITY (C-1): database SQLite cifrato at rest. La passphrase è derivata
    // da una chiave random in EncryptedSharedPreferences (Android Keystore).
    implementation(libs.sqlcipher)
    implementation(libs.sqlite)

    // QR Code (S49)
    implementation("com.google.zxing:core:3.5.3")

    implementation(libs.biometric)
    implementation(libs.appcompat)

    // Test harness JVM-only (no instrumented). Per i moduli puri (logica di trust,
    // anti-rollback) — l'integrazione con Room/Hilt/Compose richiede Robolectric,
    // non aggiunto qui per non allargare lo scope del task membership-trust.
    testImplementation("junit:junit:4.13.2")
}
