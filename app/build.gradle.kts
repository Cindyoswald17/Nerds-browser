plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Tanda tangan debug TETAP: runner CI membuat debug key acak tiap run,
// APK baru gagal menimpa APK lama di HP (signature mismatch) sehingga
// perbaikan terasa "sama aja". Keystore debug ini publik (bukan rahasia
// produksi) dan dibundel base64 agar ikut snapshot teks.

android {
    namespace = "com.nerds.browser.gecko"
    compileSdk = 35
    ndkVersion = "26.3.11579264"

    defaultConfig {
        // Sengaja beda dari Nerds Browser WebView (com.nerds.browser) supaya
        // versi Gecko bisa dipasang berdampingan untuk tes tanpa bentrok
        // tanda tangan / menimpa pairing yang sudah jalan.
        applicationId = "com.nerds.browser.gecko"
        minSdk = 26
        targetSdk = 34 // 35 memaksa edge-to-edge, bilah bawah bentrok nav bar HP
        versionCode = 5
        versionName = "0.5.0-gecko"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        create("nerdsDebug") {
            storeFile = file("nerds-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("nerdsDebug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // GeckoView prebuilt resmi Mozilla: WebExtension API bawaan,
    // tanpa compile engine dari source.
    // Versi 143 dipilih sadar: GeckoView 162 menarik androidx.core
    // 1.19.1 yang mewajibkan compileSdk 37 + AGP 9.1 (checkDebugAarMetadata
    // gagal di CI 25 Des 2026, run 51632126017). GeckoView 143 adalah
    // rilis terbaru yang transitifnya (androidx.core 1.16.0) masih cocok
    // compileSdk 35 + AGP 8.6.0 + Gradle 8.7, jadi workflow CI tidak
    // perlu diubah. Naik ke GeckoView lebih baru = migrasi AGP 9.1.1+,
    // Gradle 9.3.1+, compileSdk 37, platform android-37 di workflow.
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:143.0.20251003115653")
}

// Decode keystore debug tetap sebelum packaging/validasi signing.
// (Decode di dalam signingConfigs membuat konfigurasi CI gagal.)
val decodeNerdsKeystore = tasks.register("decodeNerdsKeystore") {
    doLast {
        val ks = file("nerds-debug.keystore")
        if (!ks.exists()) {
            ks.writeBytes(
                java.util.Base64.getMimeDecoder().decode(
                    """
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
AicQ
            """.trimIndent()
                )
            )
        }
    }
}
tasks.matching {
    it.name == "packageDebug" || it.name == "validateSigningDebug"
}.configureEach { dependsOn(decodeNerdsKeystore) }
