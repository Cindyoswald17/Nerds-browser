# Nerds Browser Gecko — template GeckoView + WebExtension + C++ NDK

Jalur ekstensi terbuka tanpa compile Chromium: engine GeckoView prebuilt
resmi Mozilla (WebExtension API bawaan) + shell Kotlin + core C++ NDK
(`libnerds_core.so`) yang berkomunikasi dengan ekstensi lewat Native Messaging.

## Kenapa applicationId beda

`com.nerds.browser.gecko` — sengaja terpisah dari Nerds Browser WebView
(`com.nerds.browser`) supaya bisa dipasang berdampingan untuk tes, tanpa
bentrok tanda tangan dan tanpa menimpa pairing konektor yang sudah jalan.

## Struktur

```
nerds-browser-geckoview/
├── .github/workflows/build.yml   # build APK di GitHub Actions (ubuntu-latest)
├── settings.gradle.kts           # repo google + mavenCentral + maven.mozilla.org
├── build.gradle.kts              # AGP 8.6.0 + Kotlin 2.2.10
├── gradle/wrapper/               # Gradle 8.7
└── app/
    ├── build.gradle.kts          # GeckoView 143 arm64, NDK 26.3, CMake 3.22.1
    └── src/main/
        ├── AndroidManifest.xml
        ├── java/com/nerds/browser/gecko/
        │   ├── MainActivity.kt       # UI, loader .xpi, prompt izin, popup
        │   ├── MuseBridgeService.kt  # konektor custom Muse (prioritas)
        │   └── CrxConverter.kt       # konversi .crx -> paket .xpi + laporan
        ├── cpp/                  # CMakeLists.txt + nerds_core.cpp (JNI)
        └── assets/extensions/nerds_bridge/   # built-in WebExtension
            ├── manifest.json
            └── background.js
```

## Cara kerja bridge

1. `MainActivity` membuat `GeckoRuntime` (sekali per proses) + `GeckoSession`.
2. `webExtensionController.installBuiltIn("resource://android/assets/extensions/nerds_bridge/")`
   memasang ekstensi bawaan.
3. Ekstensi memanggil `browser.runtime.sendNativeMessage("nerds_core", …)`.
4. `setMessageDelegate(…, "nerds_core")` meneruskan pesan ke
   `handleExtensionMessage()` di C++ lewat JNI; balasan JSON C++ dikembalikan
   ke ekstensi dan ditampilkan di status bar aplikasi.

## Pasang ekstensi pihak ketiga

Menu titik tiga (⋮) persis Nerds Browser WebView: Pusat Airdrop, Tools,
Tab baru/privat, Ekstensi (n), Konektor Muse, Chrome Web Store, Tandai
halaman, Penanda, Riwayat, Unduhan, Cari di halaman, Mode baca,
Terjemahkan, Mode gelap halaman, Screenshot, Salin tautan, Lihat sumber,
Bagikan, Mode desktop, Muat ulang.

Pasang ekstensi (⋮ → Ekstensi): jalur utama katalog Firefox AMO
(sekali ketuk, .xpi bertanda tangan Mozilla). Di halaman Chrome Web Store
muncul "Pasang ekstensi ini": .crx diunduh dari Google, dikonversi, lalu
dicoba pasang — Gecko menolak paket tanpa tanda tangan Mozilla, jadi
kegagalan dijelaskan dan ditawari versi Firefox di AMO. Tautan .xpi/.crx
yang diketuk di halaman juga ditangani. Detail di
[KOMPATIBILITAS-EKSTENSI.md](KOMPATIBILITAS-EKSTENSI.md).

Batasan jujur:

- Ekstensi Chrome `.crx` / Chrome Web Store **tidak** didukung engine Gecko.
- Ekstensi yang bergantung pada API privat Chrome bisa gagal; mayoritas
  WebExtensions standar (uBlock Origin, script otomasi, sebagian wallet)
  berpeluang jalan, tapi wallet berat wajib dites satu-satu di perangkat.
- APK besar: GeckoView arm64 membawa engine Firefox penuh, ukuran APK
  ratusan MB kelas Titanium, bukan 105 KB seperti versi WebView.

## Build

Lokal (butuh JDK 17, Android SDK platform 35, NDK 26.3.11579264,
CMake 3.22.1):

```
./gradlew assembleDebug --no-daemon
```

Atau push ke GitHub — workflow `.github/workflows/build.yml` membangun
APK debug di runner gratis dan mengunggahnya sebagai artifact
`nerds-browser-gecko-arm64-debug`.

## Catatan versi

Template awal menyebut GeckoView `130.0.20240903112500` — versi itu
tidak ada di maven.mozilla.org (yang tersedia untuk 130 adalah
`130.0.20240829075237` dan `130.0.20240913135723`).

Proyek ini memakai GeckoView `143.0.20251003115653`, bukan yang
terbaru. Alasan: GeckoView 162 menarik androidx.core 1.19.1 yang
mewajibkan compileSdk 37 + AGP 9.1, sehingga `checkDebugAarMetadata`
gagal di CI (run 51632126017, 25 Des 2026). GeckoView 143 adalah
rilis terbaru yang transitifnya (androidx.core 1.16.0,
minCompileSdk 35, min AGP 8.6.0) masih cocok dengan compileSdk 35 +
AGP 8.6.0 + Gradle 8.7 di workflow CI. Naik ke GeckoView lebih baru
berarti migrasi toolchain: AGP 9.1.1+, Gradle 9.3.1+, compileSdk 37,
dan platform android-37 di workflow.
