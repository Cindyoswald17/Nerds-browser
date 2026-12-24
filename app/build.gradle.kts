plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Tanda tangan debug TETAP: runner CI membuat debug key acak tiap run,
// APK baru gagal menimpa APK lama di HP (signature mismatch) sehingga
// perbaikan terasa "sama aja". Keystore debug ini publik (bukan rahasia
// produksi) dan dibundel base64 agar ikut snapshot teks.

// Decode keystore debug tetap dari base64 (teks, ikut snapshot push).
// Tanpa ini tiap build CI tanda tangannya beda dan APK baru error
// saat dipasang menimpa APK lama di HP.
val nerdsDebugKeystore = file("build/nerds-debug.keystore")
nerdsDebugKeystore.parentFile.mkdirs()
nerdsDebugKeystore.writeBytes(
    java.util.Base64.getDecoder().decode(
        file("debug.keystore.b64").readText().replace(Regex("\\s"), "")
    )
)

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
        versionCode = 13
        versionName = "0.13.0-gecko"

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
            storeFile = nerdsDebugKeystore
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

