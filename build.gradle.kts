plugins {
    // AGP 8.6.0: minimum untuk compileSdk 35 dan untuk
    // androidx.core 1.16.0 (transitif GeckoView 143); masih cocok
    // Gradle 8.7 yang dipakai workflow CI.
    id("com.android.application") version "8.6.0" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
}
