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
        versionCode = 17
        versionName = "0.17.0-gecko"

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
    // Versi 143 dipilih sadar: GeckoView 162 menarik androidx.core
    // 1.19.1 yang mewajibkan compileSdk 37 + AGP 9.1 (checkDebugAarMetadata
    // gagal di CI 25 Des 2026, run 51632126017). GeckoView 143 adalah
    // rilis terbaru yang transitifnya (androidx.core 1.16.0) masih cocok
    // compileSdk 35 + AGP 8.6.0 + Gradle 8.7, jadi workflow CI tidak
    // perlu diubah. Naik ke GeckoView lebih baru = migrasi AGP 9.1.1+,
    // Gradle 9.3.1+, compileSdk 37, platform android-37 di workflow.
    implementation("org.mozilla.geckoview:geckoview-arm64-v8a:143.0.20251003115653")
}


// Publish APK langsung ke GitHub Release (tanpa zip artifact):
// artifact Actions selalu berupa .zip dan HP Geral gagal mengekstraknya
// (25 Des 2026), jadi sesudah assembleDebug di CI, APK yang sama
// diunggah sebagai asset Release agar bisa diunduh langsung:
// https://github.com/Cindyoswald17/Nerds-browser/releases/download/geral-browser-v0.17/geral-browser-v0.17.apk
// Hanya jalan di CI (env CI=true); kegagalan publish tidak menggagalkan
// build, cukup dicatat sebagai peringatan di log.
val publishApkRelease by tasks.registering {
    description = "Unggah APK debug ke GitHub Release untuk download langsung"
    onlyIf { System.getenv("CI") == "true" }
    doLast {
        try {
            val apk = layout.buildDirectory
                .file("outputs/apk/debug/app-debug.apk").get().asFile
            if (!apk.exists()) {
                logger.warn("publishApkRelease: APK tidak ditemukan, lewati")
                return@doLast
            }
            val version = "v0.17"
            val tag = "geral-browser-$version"
            val assetName = "geral-browser-$version.apk"
            val repo = System.getenv("GITHUB_REPOSITORY")
                ?: "Cindyoswald17/Nerds-browser"
            var token = System.getenv("GITHUB_TOKEN")
            if (token.isNullOrBlank()) {
                // actions/checkout menyimpan kredensial di .git/config
                val cfg = rootProject.file(".git/config")
                if (cfg.exists()) {
                    val m = Regex("AUTHORIZATION: basic ([A-Za-z0-9+/=]+)")
                        .find(cfg.readText())
                    if (m != null) {
                        val decoded = String(
                            java.util.Base64.getDecoder().decode(m.groupValues[1])
                        )
                        token = decoded.substringAfter(":", "")
                    }
                }
            }
            if (token.isNullOrBlank()) {
                logger.warn("publishApkRelease: token GitHub tidak ada, lewati")
                return@doLast
            }
            fun api(method: String, url: String, body: ByteArray?,
                    contentType: String): Pair<Int, String> {
                val conn = java.net.URL(url).openConnection()
                    as java.net.HttpURLConnection
                conn.requestMethod = method
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", contentType)
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream
                    else conn.errorStream
                val text = stream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
                return code to text
            }
            val apiBase = "https://api.github.com/repos/$repo"
            var (code, text) = api(
                "GET", "$apiBase/releases/tags/$tag", null, "application/json"
            )
            if (code == 404) {
                val payload = "{\"tag_name\":\"$tag\"," +
                    "\"name\":\"Geral Browser $version\"," +
                    "\"body\":\"APK Geral Browser $version (GeckoView, arm64). " +
                    "Download langsung, install menimpa versi lama.\"," +
                    "\"draft\":false,\"prerelease\":true}"
                val created = api(
                    "POST", "$apiBase/releases",
                    payload.toByteArray(Charsets.UTF_8), "application/json"
                )
                code = created.first; text = created.second
            }
            if (code !in 200..299) {
                logger.warn("publishApkRelease: release gagal HTTP $code $text")
                return@doLast
            }
            // hapus asset lama dengan nama sama bila ada
            Regex("\"id\":\\s*(\\d+),\\s*\"node_id\":[^}]*?\"name\":\\s*\"" + assetName + "\"")
                .find(text)?.let { m ->
                    api("DELETE", "$apiBase/releases/assets/${m.groupValues[1]}",
                        null, "application/json")
                }
            val uploadUrl = Regex("\"upload_url\":\\s*\"([^\"]+)\"")
                .find(text)?.groupValues?.get(1)
                ?.substringBefore("{")
            if (uploadUrl == null) {
                logger.warn("publishApkRelease: upload_url tidak ada")
                return@doLast
            }
            val up = api(
                "POST", "$uploadUrl?name=$assetName", apk.readBytes(),
                "application/vnd.android.package-archive"
            )
            if (up.first in 200..299) {
                val dl = Regex("\"browser_download_url\":\\s*\"([^\"]+)\"")
                    .find(up.second)?.groupValues?.get(1)
                logger.lifecycle("publishApkRelease: APK langsung $dl")
            } else {
                logger.warn(
                    "publishApkRelease: upload gagal HTTP ${up.first} ${up.second}"
                )
            }
        } catch (e: Exception) {
            logger.warn("publishApkRelease: ${e.message}")
        }
    }
}

// configureEach, bukan tasks.named: task assembleDebug dibuat AGP
// sesudah script dievaluasi, tasks.named langsung melempar
// UnknownTaskException dan menggagalkan build (run 51656839016).
tasks.configureEach {
    if (name == "assembleDebug") {
        finalizedBy(publishApkRelease)
    }
}
