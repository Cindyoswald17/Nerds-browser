# Kompatibilitas ekstensi GeckoView (.xpi) — Nerds Browser Gecko

## Dua jalur pasang, beda aturan

| Jalur | API | Tanda tangan | Contoh |
|---|---|---|---|
| Built-in (dibundel di APK) | `installBuiltIn("resource://android/assets/…")` | Tidak perlu, privileged, boleh native messaging ke app | Nerds Bridge (C++) di proyek ini |
| Pihak ketiga (.xpi) | `install(url)` / `install("file://…")` | **Wajib bertanda tangan Mozilla** (AMO), persisten sesudah restart | uBlock Origin, MetaMask versi Firefox |

Ekstensi .xpi tidak bertanda tangan akan ditolak `install()`. Itu aturan
Gecko, bukan batasan template ini.

## Yang sudah ditangani template

- **Katalog AMO sekali ketuk**: ⋮ → Ekstensi → Cari & pasang dari katalog
  Firefox (AMO) memakai API publik AMO v5; hasil pencarian menampilkan
  nama + penerbit, ketuk langsung `install(file.url)` bertanda tangan.
  Nama wallet tanpa versi Firefox resmi (OKX/Rabby/Bitget/Phantom/Trust/
  Coinbase) diblokir dari pencarian agar klon palsu tidak terpasang.
- **Chrome Web Store**: di halaman detail Web Store, ⋮ → Ekstensi →
  "Pasang ekstensi ini" mengunduh .crx resmi dari layanan update Google,
  mengonversinya, lalu mencoba memasang; penolakan tanda tangan dijelaskan
  di dialog + tombol cari versi Firefox di AMO. Tautan .xpi/.crx di halaman
  mana pun juga diintersepsi delegate navigasi.
- **Loader .xpi**: pasang dari URL HTTPS atau file picker (Storage Access
  Framework). Prompt izin instalasi digambar aplikasi
  (`PromptDelegate.onInstallPromptRequest`) — pengguna menyetujui/menolak
  izin persisnya, update/izin opsional ditolak secara bawaan.
- **Popup browserAction**: UI ekstensi tidak digambar GeckoView.
  `ActionDelegate` didaftarkan untuk tiap ekstensi terpasang; tombol
  Ekstensi → daftar terpasang → klik membuka popup lewat sesi popup
  (`onTogglePopup`/`onOpenPopup`). Template menampilkan popup di sesi
  terpisah; versi produksi sebaiknya panel khusus.
- **Konversi .crx**: tombol Ekstensi → konversi dari URL/berkas.
  `CrxConverter` membuang header CRX2/CRX3, mengubah
  `background.service_worker` → `background.scripts`,
  `side_panel` → `sidebar_action`, membuang kunci/izin Chrome-only,
  menambahkan `browser_specific_settings.gecko.id`, lalu menyimpan paket
  `.xpi` hasil + laporan peringatan/penghambat.
  **Hasil konversi tidak bertanda tangan Mozilla** — tidak bisa langsung
  dipasang; harus ditandatangani lewat AMO atau dibundel built-in.
- **Anti-bot**: engine Gecko asli (bukan WebView, tidak ada sinyal
  `wv`/WebView UA), tombol Desktop (UA + viewport desktop), tracking
  protection menyala. Mengurangi challenge Cloudflare khas WebView,
  bukan jaminan lolos semua bot-check.
- **Konektor custom Muse tetap prioritas**: pairing relay yang sama
  dengan Nerds Browser WebView, foreground service polling di background,
  notifikasi permanen + tombol Putuskan. Perintah tersedia di Gecko:
  `open_url`, `navigate`, `search`, `list_tabs`, `back`, `forward`,
  `reload`, `screenshot` (capturePixels). Baca halaman/klik/isi formulir
  belum ada di Gecko (butuh content script bridge) dan dilaporkan sebagai
  error jelas, bukan diam.

## Wallet: yang realistis

- **MetaMask** punya versi Firefox resmi bertanda tangan di AMO —
  kandidat pertama untuk dites .xpi-nya di perangkat.
- **Rabby tidak punya versi Firefox**; ekstensi Rabby apa pun di AMO
  adalah palsu/berbahaya. **OKX Wallet** juga tidak ada versi Firefox
  resmi yang terverifikasi; klon OKX/Rabby di AMO pernah dipakai mencuri
  seed phrase. Jangan pasang wallet .xpi selain dari penerbit resmi
  terverifikasi, dan tes selalu dengan wallet burner dulu.
- Ekstensi Chrome .crx wallet (OKX/Rabby/Bitget) hasil konversi tetap
  mentok tanda tangan + API Chrome-only — Titanium (Chromium) tetap
  jalur wallet utama sampai ada .xpi resmi.

## Batasan API yang perlu diketahui

- `browserAction`/`pageAction` butuh UI embedder (sudah ditangani dasar).
- API privat Chrome (`chrome.debugger`, `desktopCapture`, dll.) tidak ada.
- MV3 Firefox: background event page, bukan service worker persisten;
  `host_permissions` didukung.
- Native messaging ke app hanya untuk built-in extension.
