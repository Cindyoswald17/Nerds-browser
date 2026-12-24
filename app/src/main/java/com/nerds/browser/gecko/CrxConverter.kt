package com.nerds.browser.gecko

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Konversi .crx (Chrome) -> paket WebExtension gaya .xpi (Firefox/Gecko).
 *
 * Jujur soal batasnya: hasil konversi TIDAK bertanda tangan Mozilla, jadi
 * WebExtensionController.install() akan menolaknya. Paket hasil hanya bisa
 * dipakai bila (a) ditandatangani lewat AMO, atau (b) dibundel sebagai
 * built-in extension di APK (installBuiltIn, tanpa tanda tangan).
 * Konverter ini berguna untuk audit kompatibilitas + menyiapkan paketnya.
 */
object CrxConverter {

    data class Result(
        val xpiBytes: ByteArray,
        val name: String,
        val warnings: List<String>,
        val blockers: List<String>
    )

    private val CHROME_ONLY_PERMISSIONS = setOf(
        "debugger", "desktopCapture", "system.cpu", "system.memory",
        "system.storage", "enterprise.deviceAttributes", "fileSystemProvider",
        "gcm", "identity.email", "platformKeys", "ttsEngine", "vpnProvider",
        "wallpaper", "certificateProvider", "documentScan", "hid", "serial",
        "usb", "socket", "bluetooth", "mdns", "networking.config"
    )

    private val CHROME_ONLY_MANIFEST_KEYS = listOf(
        "update_url", "key", "oauth2", "sandbox", "storage",
        "externally_connectable", "nacl_modules", "platforms",
        "requirements", "system_indicator", "tts_engine", "file_handlers",
        "file_system_provider_capabilities", "bluetooth", "usb_printers"
    )

    fun convert(crxBytes: ByteArray): Result {
        val zipBytes = stripCrxHeader(crxBytes)
        val entries = linkedMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            var entry: ZipEntry? = zip.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entries[entry.name] = zip.readBytes()
                }
                entry = zip.nextEntry
            }
        }
        val manifestBytes = entries["manifest.json"]
            ?: throw IllegalArgumentException("manifest.json tidak ditemukan di paket")
        val manifest = JSONObject(String(manifestBytes, Charsets.UTF_8))
        val warnings = mutableListOf<String>()
        val blockers = mutableListOf<String>()

        val name = manifest.optString("name", "extension")
        val manifestVersion = manifest.optInt("manifest_version", 2)
        if (manifestVersion == 3) {
            warnings += "Manifest V3: Firefox mendukung MV3 dengan perbedaan " +
                "(background event page, bukan service worker persisten)."
        }

        for (key in CHROME_ONLY_MANIFEST_KEYS) {
            if (manifest.has(key)) {
                manifest.remove(key)
                warnings += "Kunci manifest Chrome-only dibuang: $key"
            }
        }

        // background.service_worker (Chrome MV3) -> background.scripts (Firefox)
        val background = manifest.optJSONObject("background")
        if (background != null && background.has("service_worker")) {
            val worker = background.optString("service_worker")
            background.remove("service_worker")
            background.put("scripts", JSONArray().put(worker))
            warnings += "background.service_worker diubah ke background.scripts: $worker"
        }
        if (background != null && background.optBoolean("persistent", false)) {
            background.remove("persistent")
            warnings += "background.persistent dibuang (Firefox event page)."
        }

        // chrome.sidePanel / action perbedaan kecil: action tetap didukung Firefox.
        if (manifest.has("side_panel")) {
            val sidePanel = manifest.optJSONObject("side_panel")
            val path = sidePanel?.optString("default_path", "") ?: ""
            manifest.remove("side_panel")
            if (path.isNotEmpty() && !manifest.has("sidebar_action")) {
                manifest.put(
                    "sidebar_action",
                    JSONObject().put("default_panel", path)
                )
                warnings += "side_panel diubah ke sidebar_action: $path"
            }
        }

        val permissions = manifest.optJSONArray("permissions")
        if (permissions != null) {
            val kept = JSONArray()
            for (i in 0 until permissions.length()) {
                val permission = permissions.optString(i)
                when {
                    permission in CHROME_ONLY_PERMISSIONS ->
                        blockers += "Izin Chrome-only tidak ada di Firefox: $permission"
                    permission == "sidePanel" ->
                        warnings += "Izin sidePanel dibuang (pakai sidebar_action)."
                    else -> kept.put(permission)
                }
            }
            manifest.put("permissions", kept)
        }
        val hostPermissions = manifest.optJSONArray("host_permissions")
        if (hostPermissions != null && manifestVersion == 3) {
            // Firefox MV3 memakai host_permissions juga; biarkan apa adanya.
            warnings += "host_permissions dipertahankan (Firefox MV3 mendukungnya)."
        }

        // ID Gecko wajib untuk .xpi.
        val slug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-").trim('-')
            .ifEmpty { "extension" }
        val settings = manifest.optJSONObject("browser_specific_settings")
            ?: JSONObject().also { manifest.put("browser_specific_settings", it) }
        val gecko = settings.optJSONObject("gecko")
            ?: JSONObject().also { settings.put("gecko", it) }
        if (!gecko.has("id")) {
            gecko.put("id", "$slug@nerds.browser.converted")
            warnings += "browser_specific_settings.gecko.id ditambahkan: " +
                "$slug@nerds.browser.converted"
        }
        if (!gecko.has("strict_min_version")) {
            gecko.put("strict_min_version", "115.0")
        }

        // Buang metadata Chrome Web Store yang tidak relevan.
        entries.keys.removeAll {
            it.startsWith("_metadata/") || it == "manifest.fingerprint"
        }
        entries["manifest.json"] =
            manifest.toString(2).toByteArray(Charsets.UTF_8)

        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        blockers += "Paket hasil konversi tidak bertanda tangan Mozilla: " +
            "install() GeckoView akan menolak. Tandatangani lewat AMO atau " +
            "bundel sebagai built-in extension di APK."
        return Result(out.toByteArray(), name, warnings, blockers)
    }

    /** CRX2/CRX3: header "Cr24" + versi + panjang header, sisanya ZIP. */
    fun stripCrxHeader(bytes: ByteArray): ByteArray {
        if (bytes.size < 16 ||
            bytes[0] != 'C'.code.toByte() || bytes[1] != 'r'.code.toByte() ||
            bytes[2] != '2'.code.toByte() || bytes[3] != '4'.code.toByte()
        ) {
            // Bukan CRX: anggap sudah ZIP/.xpi polos.
            return bytes
        }
        val version = readLe32(bytes, 4)
        val headerLength = when (version) {
            2 -> 16 + readLe32(bytes, 8) + readLe32(bytes, 12)
            3 -> 12 + readLe32(bytes, 8)
            else -> throw IllegalArgumentException("Versi CRX tidak dikenal: $version")
        }
        if (headerLength < 0 || headerLength >= bytes.size) {
            throw IllegalArgumentException("Header CRX rusak")
        }
        return bytes.copyOfRange(headerLength, bytes.size)
    }

    private fun readLe32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
