// Tanda tangan debug TETAP: tulis keystore debug yang sama ke
// ~/.android/debug.keystore sebelum proyek dievaluasi, supaya APK
// build CI berikutnya bisa dipasang menimpa APK lama tanpa error
// signature mismatch. Keystore ini publik (debug, bukan produksi).
try {
    val b64 = java.io.File(rootDir, "app/debug.keystore.b64")
    if (b64.exists()) {
        val dest = java.io.File(
            System.getProperty("user.home"), ".android/debug.keystore"
        )
        dest.parentFile.mkdirs()
        dest.writeBytes(
            java.util.Base64.getDecoder().decode(
                b64.readText().replace(Regex("\\s"), "")
            )
        )
    }
} catch (ignored: Exception) {
}

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://maven.mozilla.org/maven2/")
    }
}
rootProject.name = "NerdsBrowserGecko"
include(":app")
