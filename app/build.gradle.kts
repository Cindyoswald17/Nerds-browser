plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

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
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-gecko"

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

    buildTypes {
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
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:162.0.20261218144139")
}
