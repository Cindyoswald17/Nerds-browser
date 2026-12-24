plugins {
    // AGP 8.6.0: minimum untuk compileSdk 35 dan untuk
    // androidx.core 1.16.0 (transitif GeckoView 143); masih cocok
    // Gradle 8.7 yang dipakai workflow CI.
    id("com.android.application") version "8.6.0" apply false
    // Kotlin 2.2.10 menyamai kotlin-stdlib transitif GeckoView 143;
    // compiler 2.0.20 menolak metadata stdlib 2.2 ("incompatible
    // version of Kotlin"). KGP 2.2.10 cocok Gradle 8.7 + AGP 8.6.
    id("org.jetbrains.kotlin.android") version "2.2.10" apply false
}
