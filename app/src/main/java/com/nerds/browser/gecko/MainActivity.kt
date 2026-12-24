package com.nerds.browser.gecko

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Base64
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.content.Context
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.app.Activity
import android.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebExtension

class MainActivity : Activity() {

    private lateinit var runtime: GeckoRuntime
    private lateinit var session: GeckoSession
    private lateinit var addressBar: EditText
    private lateinit var statusBar: TextView
    // Aksi toolbar (browserAction) tiap ekstensi terpasang, untuk popup wallet dll.
    private val extensionActions = mutableMapOf<String, WebExtension.Action>()
    private var popupSession: GeckoSession? = null
    private lateinit var prefs: SharedPreferences
    @Volatile private var currentUrl: String = "https://example.com"
    private var desktopMode = false
    private var canGoBack = false
    private lateinit var progressBar: ProgressBar

    private val museExecutor = object : MuseBridgeService.CommandExecutor {
        override fun execute(cmd: JSONObject): JSONObject = executeMuseCommand(cmd)
    }

    external fun handleExtensionMessage(message: String): String

    companion object {
        private const val REQ_PICK_XPI = 4101
        private const val REQ_PICK_CRX = 4102

        // Runtime Gecko hanya boleh dibuat sekali per proses.
        private var sharedRuntime: GeckoRuntime? = null

        init {
            System.loadLibrary("nerds_core")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Paksa konten di antara status bar & navigation bar (anti
        // bentrok tombol back HP): targetSdk 34 + decorFits=true,
        // padding insets di root jadi cadangan bila edge-to-edge.
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(true)
        }
        prefs = getSharedPreferences(MuseBridgeService.PREFS, MODE_PRIVATE)

        // Tampilan seperti Nerds Browser v1.8/2.0 (WebView):
        // BG #0B0F1A, SURFACE #151B2E, SURFACE2 #212B47,
        // TEXT #F4F6FF, MUTED #A7B0C6, ACCENT #7C5CFF, TEAL #2DD4BF.
        // Bar atas: ‹ › ⟳ + omnibox pill lebar + hitungan tab + ⋮
        // (dulu 5 tombol sebaris menyusutkan EditText ke ~0, tidak
        // bisa diketik). Bilah bawah: Beranda·Airdrop·Tools·Tab·Menu.
        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
        fun rounded(fill: String, radiusDp: Int = 22): GradientDrawable =
            GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(radiusDp).toFloat()
                setColor(Color.parseColor(fill))
            }
        fun iconBtn(label: String): Button = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 17f
            setTextColor(Color.parseColor("#F4F6FF"))
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = dp(34)
            minimumWidth = dp(34)
            minHeight = dp(44)
            minimumHeight = dp(44)
            setPadding(dp(2), 0, dp(2), 0)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(44))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B0F1A"))
            // targetSdk 35+ memaksa edge-to-edge: tanpa padding insets
            // toolbar tertutup status bar dan bilah bawah tertutup
            // navigation bar (screenshot Vivo Y18 25 Des 2026).
            setOnApplyWindowInsetsListener { v, insets ->
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    val bars = insets.getInsets(
                        WindowInsets.Type.statusBars() or
                            WindowInsets.Type.navigationBars()
                    )
                    v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(
                        insets.systemWindowInsetLeft,
                        insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight,
                        insets.systemWindowInsetBottom
                    )
                }
                insets
            }
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(4))
            setBackgroundColor(Color.parseColor("#0B0F1A"))
        }
        val backButton = iconBtn("‹").apply {
            setOnClickListener { session.goBack() }
        }
        val fwdButton = iconBtn("›").apply {
            setOnClickListener { session.goForward() }
        }
        val reloadButton = iconBtn("⟳").apply {
            textSize = 15f
            setOnClickListener { session.reload() }
        }
        addressBar = EditText(this).apply {
            hint = "Cari atau ketik alamat situs"
            setHintTextColor(Color.parseColor("#A7B0C6"))
            setTextColor(Color.parseColor("#F4F6FF"))
            textSize = 14f
            isSingleLine = true
            isFocusable = true
            isFocusableInTouchMode = true
            setSelectAllOnFocus(true)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = rounded("#151B2E", 22)
            setPadding(dp(16), dp(9), dp(16), dp(9))
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
                .apply { setMargins(dp(2), 0, dp(2), 0) }
            gravity = Gravity.CENTER_VERTICAL
            // Keyboard HP tidak selalu mengirim IME_ACTION_GO (bisa
            // DONE/SEARCH/UNSPECIFIED) — terima semua + tombol Enter.
            setOnEditorActionListener { _, _, _ ->
                loadFromAddressBar()
                true
            }
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_ENTER &&
                    event.action == KeyEvent.ACTION_DOWN
                ) {
                    loadFromAddressBar()
                    true
                } else {
                    false
                }
            }
        }
        val goButton = iconBtn("➜").apply {
            setOnClickListener { loadFromAddressBar() }
        }
        val tabCount = TextView(this).apply {
            text = "1"
            textSize = 14f
            setTextColor(Color.parseColor("#F4F6FF"))
            gravity = Gravity.CENTER
            background = rounded("#212B47", 8)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setOnClickListener { showTabDialog() }
        }
        val menuButton = iconBtn("⋮").apply {
            setOnClickListener { showMainMenu() }
        }
        toolbar.addView(backButton)
        toolbar.addView(fwdButton)
        toolbar.addView(reloadButton)
        toolbar.addView(addressBar)
        toolbar.addView(goButton)
        toolbar.addView(tabCount)
        toolbar.addView(menuButton)

        // Bilah bawah persis v1.8: Beranda · Airdrop · Tools · Tab · Menu
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#151B2E"))
            setPadding(dp(2), dp(2), dp(2), dp(2))
        }
        val bottomLabels = listOf(
            "🏠\nBeranda", "🪂\nAirdrop", "🧰\nTools", "▦\nTab", "⋮\nMenu"
        )
        bottomLabels.forEachIndexed { idx, label ->
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 10.5f
                includeFontPadding = false
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.05f)
                setTextColor(Color.parseColor("#F4F6FF"))
                setBackgroundColor(Color.TRANSPARENT)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setPadding(dp(2), dp(4), dp(2), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f)
                setOnClickListener {
                    when (idx) {
                        0 -> loadAssetPage("home.html")
                        1 -> showAirdropDialog()
                        2 -> loadAssetPage("tools.html")
                        3 -> showTabDialog()
                        else -> showMainMenu()
                    }
                }
            }
            bottomBar.addView(b)
        }

        // Status hanya tampil sesaat lalu hilang, tidak memakan layar
        // permanen seperti keterangan bridge C++ sebelumnya.
        statusBar = object : TextView(this) {
            override fun setText(text: CharSequence?, type: BufferType?) {
                super.setText(text, type)
                if (!text.isNullOrEmpty()) {
                    visibility = View.VISIBLE
                    removeCallbacks(hideRunnable)
                    postDelayed(hideRunnable, 3500)
                }
            }
            private val hideRunnable = Runnable { visibility = View.GONE }
        }.apply {
            setTextColor(Color.parseColor("#A7B0C6"))
            setPadding(dp(14), dp(2), dp(14), dp(4))
            textSize = 11f
            visibility = View.GONE
        }
        progressBar = ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        ).apply {
            max = 100
            progress = 0
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2)
            )
        }

        val geckoView = GeckoView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        root.addView(toolbar)
        root.addView(progressBar)
        root.addView(statusBar)
        root.addView(geckoView)
        root.addView(bottomBar)
        setContentView(root)

        runtime = sharedRuntime ?: GeckoRuntime.create(this).also { sharedRuntime = it }
        session = GeckoSession()
        session.settings.useTrackingProtection = false
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            // Eksplisit izinkan semua load: tidak ada delegate/bridge
            // yang boleh memblokir navigasi browsing.
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> = GeckoResult.allow()

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrEmpty()) {
                    currentUrl = url
                    if (!addressBar.hasFocus()) {
                        addressBar.setText(
                            when {
                                url.startsWith("resource://android/assets/") || url.startsWith("data:text/html") -> ""
                                url == "about:blank" -> ""
                                else -> url
                            }
                        )
                    }
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                this@MainActivity.canGoBack = canGoBack
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: org.mozilla.geckoview.WebRequestError
            ): GeckoResult<String>? {
                statusBar.text =
                    "Gagal memuat ${uri ?: ""} (kode ${error.code}). " +
                        "Cek koneksi lalu ketuk ⟳."
                return null
            }
        }
        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                progressBar.progress = progress
                progressBar.visibility =
                    if (progress in 1..99) View.VISIBLE else View.GONE
            }
        }
        session.open(runtime)
        geckoView.setSession(session)

        setupExtensionDelegates()
        installBridgeExtension()
        // Konektor custom Muse tetap prioritas: executor terdaftar dan
        // foreground service jalan lagi bila sudah pairing sebelumnya.
        MuseBridgeService.registerExecutor(museExecutor)
        MuseBridgeService.startIfNeeded(this)

        val startUrl = intent?.dataString
        if (!startUrl.isNullOrEmpty()) session.loadUri(startUrl)
        else loadAssetPage("home.html")
    }

    // Beranda/Tools dari aset sebagai data URI: resource://android/
    // assets/ untuk halaman top-level menghasilkan about:blank di
    // GeckoView (screenshot Vivo Y18 25 Des 2026), data URI pasti tampil.
    private fun loadAssetPage(name: String) {
        try {
            val html = assets.open(name).bufferedReader().use { it.readText() }
            session.loadUri(
                "data:text/html;charset=utf-8," + Uri.encode(html)
            )
            currentUrl = "nerds://$name"
            if (!addressBar.hasFocus()) addressBar.setText("")
        } catch (e: Exception) {
            session.loadUri("https://duckduckgo.com/")
        }
    }

    private fun loadFromAddressBar() {
        val input = addressBar.text.toString().trim()
        if (input.isEmpty()) return
        val url = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            input.contains(".") && !input.contains(" ") -> "https://$input"
            else -> "https://duckduckgo.com/?q=" +
                java.net.URLEncoder.encode(input, "UTF-8")
        }
        session.loadUri(url)
        addressBar.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager
        imm?.hideSoftInputFromWindow(addressBar.windowToken, 0)
    }


    private fun showMainMenu() {
        val options = arrayOf(
            "🏠 Beranda", "🧰 Tools", "🧩 Ekstensi",
            "✦ Konektor Muse", "🖥 Mode desktop", "⟳ Muat ulang"
        )
        AlertDialog.Builder(this)
            .setTitle("Menu")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> loadAssetPage("home.html")
                    1 -> loadAssetPage("tools.html")
                    2 -> showExtensionDialog()
                    3 -> showMuseDialog()
                    4 -> toggleDesktopMode()
                    else -> session.reload()
                }
            }
            .show()
    }

    private fun showTabDialog() {
        AlertDialog.Builder(this)
            .setTitle("Tab (1)")
            .setMessage(currentUrl)
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun showAirdropDialog() {
        val names = arrayOf("Galxe", "Layer3", "Zealy", "QuestN", "Superteam Earn", "TaskOn")
        val urls = arrayOf(
            "https://app.galxe.com", "https://layer3.xyz", "https://zealy.io",
            "https://app.questn.com", "https://superteam.fun/earn",
            "https://taskon.xyz"
        )
        AlertDialog.Builder(this)
            .setTitle("🪂 Pusat Airdrop — wallet burner saja")
            .setItems(names) { _, which -> session.loadUri(urls[which]) }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun installBridgeExtension() {
        runtime.webExtensionController
            .installBuiltIn("resource://android/assets/extensions/nerds_bridge/")
            .accept(
                { ext ->
                    if (ext == null) {
                        statusBar.text = "Bridge ekstensi gagal dimuat"
                        return@accept
                    }
                    ext.setMessageDelegate(
                        object : WebExtension.MessageDelegate {
                            override fun onMessage(
                                nativeApp: String,
                                message: Any,
                                sender: WebExtension.MessageSender
                            ): GeckoResult<Any>? {
                                val cppReply = handleExtensionMessage(message.toString())
                                runOnUiThread {
                                    statusBar.text = "Bridge C++: $cppReply"
                                }
                                return GeckoResult.fromValue(JSONObject(cppReply))
                            }
                        },
                        "nerds_core"
                    )
                    registerActionDelegate(ext)
                    // bridge aktif diam-diam, tanpa keterangan permanen di atas
                },
                { error ->
                    statusBar.text = "Bridge ekstensi error: ${error?.message}"
                }
            )
    }

    /**
     * Kompatibilitas .xpi:
     * - install(url) hanya menerima .xpi bertanda tangan Mozilla (AMO).
     * - Prompt izin wajib ditangani embedder, kalau tidak instalasi menggantung.
     * - UI browserAction/popup tidak digambar GeckoView; embedder yang
     *   menyediakan tombol + sesi popup (lihat registerActionDelegate).
     */
    private fun setupExtensionDelegates() {
        runtime.webExtensionController.setPromptDelegate(
            object : org.mozilla.geckoview.WebExtensionController.PromptDelegate {
                override fun onInstallPromptRequest(
                    extension: WebExtension,
                    permissions: Array<out String>,
                    origins: Array<out String>,
                    dataCollectionPermissions: Array<out String>
                ): GeckoResult<WebExtension.PermissionPromptResponse> {
                    val result =
                        GeckoResult<WebExtension.PermissionPromptResponse>()
                    val detail = buildString {
                        append(extension.metaData?.name ?: extension.id)
                        if (permissions.isNotEmpty()) {
                            append("\n\nIzin: ")
                            append(permissions.joinToString(", "))
                        }
                        if (origins.isNotEmpty()) {
                            append("\n\nAkses situs: ")
                            append(origins.joinToString(", "))
                        }
                    }
                    runOnUiThread {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Pasang ekstensi ini?")
                            .setMessage(detail)
                            .setPositiveButton("Pasang") { _, _ ->
                                result.complete(
                                    WebExtension.PermissionPromptResponse(
                                        true, false, false
                                    )
                                )
                            }
                            .setNegativeButton("Batal") { _, _ ->
                                result.complete(
                                    WebExtension.PermissionPromptResponse(
                                        false, false, false
                                    )
                                )
                            }
                            .setOnCancelListener {
                                result.complete(
                                    WebExtension.PermissionPromptResponse(
                                        false, false, false
                                    )
                                )
                            }
                            .show()
                    }
                    return result
                }

                override fun onUpdatePrompt(
                    extension: WebExtension,
                    permissions: Array<out String>,
                    origins: Array<out String>,
                    dataCollectionPermissions: Array<out String>
                ): GeckoResult<AllowOrDeny> = GeckoResult.deny()

                override fun onOptionalPrompt(
                    extension: WebExtension,
                    permissions: Array<out String>,
                    origins: Array<out String>,
                    dataCollectionPermissions: Array<out String>
                ): GeckoResult<AllowOrDeny> = GeckoResult.deny()
            }
        )
        runtime.webExtensionController.list().accept { extensions ->
            extensions?.forEach { registerActionDelegate(it) }
        }
    }

    private fun registerActionDelegate(ext: WebExtension) {
        ext.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(
                extension: WebExtension,
                session: GeckoSession?,
                action: WebExtension.Action
            ) {
                extensionActions[extension.id] = action
                runOnUiThread {
                    statusBar.text =
                        "Ekstensi siap: ${extension.metaData?.name ?: extension.id}" +
                            " — buka lewat tombol Ekstensi"
                }
            }

            override fun onTogglePopup(
                extension: WebExtension,
                action: WebExtension.Action
            ): GeckoResult<GeckoSession> = popupSessionResult()

            override fun onOpenPopup(
                extension: WebExtension,
                action: WebExtension.Action
            ): GeckoResult<GeckoSession> = popupSessionResult()
        })
    }

    private fun popupSessionResult(): GeckoResult<GeckoSession> {
        val existing = popupSession
        if (existing != null && existing.isOpen) {
            return GeckoResult.fromValue(existing)
        }
        val created = GeckoSession()
        created.open(runtime)
        popupSession = created
        // Tampilkan popup menggantikan halaman saat ini di sesi utama
        // adalah penyederhanaan template; versi produksi pakai panel khusus.
        return GeckoResult.fromValue(created)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (canGoBack) {
            session.goBack()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val url = intent.dataString
        if (!url.isNullOrEmpty()) session.loadUri(url)
    }

    override fun onDestroy() {
        MuseBridgeService.unregisterExecutor(museExecutor)
        super.onDestroy()
    }

    /**
     * Anti-bot jujur: engine Gecko asli (bukan WebView) + mode desktop
     * (UA + viewport desktop) + tracking protection. Ini mengurangi sinyal
     * bot WebView/Cloudflare, bukan jaminan lolos semua challenge.
     */
    private fun toggleDesktopMode() {
        desktopMode = !desktopMode
        session.settings.userAgentMode = if (desktopMode) {
            org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        session.settings.viewportMode = if (desktopMode) {
            org.mozilla.geckoview.GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            org.mozilla.geckoview.GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
        session.settings.useTrackingProtection = true
        statusBar.text = if (desktopMode) {
            "Mode desktop aktif (UA desktop + tracking protection)"
        } else {
            "Mode mobile aktif"
        }
        session.reload()
    }

    private fun showMuseDialog() {
        val relayInput = EditText(this).apply {
            hint = "Relay https://…"
            isSingleLine = true
            setText(
                prefs.getString(
                    "muse_relay", "https://nerds-browser-relay.vercel.app"
                )
            )
        }
        val codeInput = EditText(this).apply {
            hint = "Kode pairing XXXX-XXXX"
            isSingleLine = true
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
            addView(relayInput)
            addView(codeInput)
        }
        val deviceId = prefs.getString("muse_device_id", "") ?: ""
        val status = if (deviceId.isEmpty()) {
            "Belum terhubung. Minta kode pairing ke Muse."
        } else {
            "Terhubung: $deviceId" +
                if (MuseBridgeService.running) " (background aktif)" else ""
        }
        AlertDialog.Builder(this)
            .setTitle("Konektor Muse")
            .setMessage(status)
            .setView(layout)
            .setPositiveButton("Pair & nyalakan") { _, _ ->
                musePair(
                    relayInput.text.toString().trim(),
                    codeInput.text.toString().trim()
                )
            }
            .setNegativeButton("Tutup", null)
            .setNeutralButton("Putuskan") { _, _ -> museDisconnect() }
            .show()
    }

    private fun musePair(relay: String, code: String) {
        val clean = relay.trimEnd('/')
        if (!clean.startsWith("https://") || clean.contains(" ")) {
            toast("Relay wajib URL https://")
            return
        }
        if (code.isEmpty()) {
            toast("Isi kode pairing dari Muse")
            return
        }
        toast("Pairing…")
        Thread {
            try {
                val body = JSONObject()
                    .put("code", code)
                    .put("device_name", "Nerds Browser Gecko (Android)")
                    .put("platform", "android-gecko")
                val res = MuseBridgeService.http(clean, "POST", "/v1/pair", body, null)
                prefs.edit()
                    .putString("muse_relay", clean)
                    .putString("muse_device_id", res.getString("device_id"))
                    .putString("muse_device_token", res.getString("device_token"))
                    .putBoolean("muse_enabled", true)
                    .putBoolean("muse_allow_read", true)
                    .putString("muse_last_error", "")
                    .apply()
                runOnUiThread { toast("Terhubung ke Muse ✓") }
                MuseBridgeService.startIfNeeded(this)
            } catch (e: Exception) {
                runOnUiThread { toast("Pairing gagal: ${e.message}") }
            }
        }.start()
    }

    private fun museDisconnect() {
        val relay = prefs.getString("muse_relay", "") ?: ""
        val token = prefs.getString("muse_device_token", "") ?: ""
        MuseBridgeService.stop(this)
        prefs.edit().remove("muse_device_token").remove("muse_device_id")
            .putBoolean("muse_enabled", false)
            .putBoolean("muse_allow_read", false).apply()
        Thread {
            try {
                if (relay.isNotEmpty() && token.isNotEmpty()) {
                    MuseBridgeService.http(
                        relay, "POST", "/v1/device/revoke", JSONObject(), token
                    )
                }
            } catch (ignored: Exception) {
            }
        }.start()
        toast("Terputus. Token dicabut.")
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    /** Perintah allowlist konektor Muse di engine Gecko. */
    private fun executeMuseCommand(cmd: JSONObject): JSONObject {
        val action = cmd.optString("action", cmd.optString("type", ""))
        val args = cmd.optJSONObject("args") ?: JSONObject()
        fun onUi(block: () -> Unit) {
            val latch = CountDownLatch(1)
            runOnUiThread {
                try {
                    block()
                } finally {
                    latch.countDown()
                }
            }
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw Exception("timeout menjalankan perintah di UI")
            }
        }
        return when (action) {
            "open_url", "navigate" -> {
                val url = args.optString("url", "")
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    throw Exception("url wajib http/https")
                }
                onUi { session.loadUri(url) }
                JSONObject().put("url", url).put("tab_id", 1)
            }
            "search" -> {
                val query = args.optString("query", "")
                val url = "https://duckduckgo.com/?q=" +
                    java.net.URLEncoder.encode(query, "UTF-8")
                onUi { session.loadUri(url) }
                JSONObject().put("url", url).put("tab_id", 1)
            }
            "list_tabs" -> JSONObject().put(
                "tabs",
                JSONArray().put(
                    JSONObject().put("tab_id", 1)
                        .put("url", currentUrl).put("active", true)
                )
            )
            "back" -> {
                onUi { session.goBack() }
                JSONObject().put("ok", true)
            }
            "forward" -> {
                onUi { session.goForward() }
                JSONObject().put("ok", true)
            }
            "reload" -> {
                onUi { session.reload() }
                JSONObject().put("ok", true)
            }
            "screenshot" -> museScreenshot(args)
            else -> throw Exception(
                "Perintah $action belum didukung di Nerds Browser Gecko " +
                    "(tersedia: open_url, navigate, search, list_tabs, " +
                    "back, forward, reload, screenshot)"
            )
        }
    }

    private fun museScreenshot(args: JSONObject): JSONObject {
        if (!prefs.getBoolean("muse_allow_read", false)) {
            throw Exception("Izin baca/screenshot Muse belum dinyalakan")
        }
        val maxWidth = args.optInt("max_width", 720).coerceIn(320, 1080)
        val resultRef = AtomicReference<Bitmap?>()
        val errorRef = AtomicReference<Exception?>()
        val latch = CountDownLatch(1)
        runOnUiThread {
            // capturePixels butuh GeckoView yang sedang tampil.
            val geckoView = findGeckoView()
            if (geckoView == null) {
                errorRef.set(Exception("GeckoView tidak ditemukan"))
                latch.countDown()
                return@runOnUiThread
            }
            geckoView.capturePixels().accept(
                { bitmap ->
                    resultRef.set(bitmap)
                    latch.countDown()
                },
                { error ->
                    errorRef.set(Exception(error?.message ?: "capturePixels gagal"))
                    latch.countDown()
                }
            )
        }
        if (!latch.await(20, TimeUnit.SECONDS)) {
            throw Exception("timeout screenshot Gecko")
        }
        errorRef.get()?.let { throw it }
        var bitmap = resultRef.get()
            ?: throw Exception("screenshot kosong (halaman belum tampil?)")
        if (bitmap.width > maxWidth) {
            val scaled = Bitmap.createScaledBitmap(
                bitmap, maxWidth,
                maxOf(1, bitmap.height * maxWidth / bitmap.width), true
            )
            bitmap.recycle()
            bitmap = scaled
        }
        var encoded = ""
        for (quality in intArrayOf(72, 58, 44, 30)) {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
            encoded = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            if (encoded.length < 900_000) break
        }
        return JSONObject()
            .put("format", "jpeg")
            .put("width", bitmap.width)
            .put("height", bitmap.height)
            .put("data_base64", encoded)
    }

    private fun findGeckoView(): GeckoView? {
        val root = window.decorView
        fun search(view: android.view.View): GeckoView? {
            if (view is GeckoView) return view
            if (view is android.view.ViewGroup) {
                for (i in 0 until view.childCount) {
                    search(view.getChildAt(i))?.let { return it }
                }
            }
            return null
        }
        return search(root)
    }

    /** Loader ekstensi: daftar terpasang, pasang .xpi, konversi .crx. */
    private fun showExtensionDialog() {
        val options = arrayOf(
            "Pasang .xpi dari berkas (file picker)",
            "Pasang .xpi dari URL (bertanda tangan Mozilla)",
            "Konversi .crx Chrome dari berkas (file picker)",
            "Konversi .crx Chrome dari URL",
            "Ekstensi terpasang (buka popup)"
        )
        AlertDialog.Builder(this)
            .setTitle("Ekstensi")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> pickExtensionFile(REQ_PICK_XPI)
                    1 -> showInstallExtensionDialog()
                    2 -> pickExtensionFile(REQ_PICK_CRX)
                    3 -> showConvertCrxDialog()
                    4 -> showInstalledExtensions()
                }
            }
            .show()
    }

    private fun showInstalledExtensions() {
        runtime.webExtensionController.list().accept(
            { extensions ->
                val list = extensions ?: emptyList()
                runOnUiThread {
                    if (list.isEmpty()) {
                        toast("Belum ada ekstensi terpasang")
                        return@runOnUiThread
                    }
                    val names = list.map {
                        (it.metaData?.name ?: it.id) +
                            if (it.isBuiltIn) " (bawaan)" else ""
                    }.toTypedArray()
                    AlertDialog.Builder(this)
                        .setTitle("Ekstensi terpasang")
                        .setItems(names) { _, which ->
                            val ext = list[which]
                            val action = extensionActions[ext.id]
                            if (action != null) {
                                action.click()
                                statusBar.text =
                                    "Popup dibuka: ${ext.metaData?.name ?: ext.id}"
                            } else {
                                statusBar.text =
                                    "Ekstensi ${ext.metaData?.name ?: ext.id} " +
                                        "tidak punya tombol popup (browserAction)"
                            }
                        }
                        .setNegativeButton("Tutup", null)
                        .show()
                }
            },
            { error ->
                runOnUiThread {
                    toast("Gagal daftar ekstensi: ${error?.message}")
                }
            }
        )
    }

    private fun showConvertCrxDialog() {
        val input = EditText(this).apply {
            hint = "https://…/ekstensi.crx"
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("Konversi .crx ke paket .xpi")
            .setMessage(
                "Hasil konversi tidak bertanda tangan Mozilla, jadi tidak " +
                    "bisa langsung dipasang. Paket + laporan kompatibilitas " +
                    "disimpan untuk ditandatangani via AMO atau dibundel."
            )
            .setView(input)
            .setPositiveButton("Konversi") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) convertCrxFromUrl(url)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun convertCrxFromUrl(url: String) {
        statusBar.text = "Mengunduh & mengonversi .crx…"
        Thread {
            try {
                val bytes = URL(url).openStream().use { it.readBytes() }
                val result = CrxConverter.convert(bytes)
                val dir = getExternalFilesDir(null) ?: filesDir
                val safeName = result.name.lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    .ifEmpty { "extension" }
                val outFile = File(dir, "$safeName-converted.xpi")
                outFile.writeBytes(result.xpiBytes)
                val report = buildString {
                    append("Konversi selesai: ${result.name}\n")
                    append("Berkas: ${outFile.absolutePath}\n")
                    if (result.warnings.isNotEmpty()) {
                        append("\nPeringatan:\n")
                        result.warnings.forEach { append("- $it\n") }
                    }
                    if (result.blockers.isNotEmpty()) {
                        append("\nPenghambat:\n")
                        result.blockers.forEach { append("- $it\n") }
                    }
                }
                runOnUiThread {
                    statusBar.text = "Konversi .crx selesai: ${outFile.name}"
                    AlertDialog.Builder(this)
                        .setTitle("Hasil konversi .crx")
                        .setMessage(report)
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusBar.text = "Konversi .crx gagal: ${e.message}"
                    toast("Konversi gagal: ${e.message}")
                }
            }
        }.start()
    }

    /** File picker .xpi/.crx lewat Storage Access Framework. */
    private fun pickExtensionFile(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "application/x-xpinstall",
                    "application/x-chrome-extension",
                    "application/zip",
                    "application/octet-stream"
                )
            )
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, requestCode)
        } catch (e: Exception) {
            toast("File picker tidak tersedia: ${e.message}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            REQ_PICK_XPI -> installXpiFromUri(uri)
            REQ_PICK_CRX -> convertCrxFromUri(uri)
        }
    }

    private fun readUriBytes(uri: Uri): ByteArray =
        contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw Exception("Berkas tidak bisa dibaca")

    private fun installXpiFromUri(uri: Uri) {
        statusBar.text = "Memasang .xpi dari berkas…"
        Thread {
            try {
                val bytes = readUriBytes(uri)
                val file = java.io.File(cacheDir, "picked-extension.xpi")
                file.writeBytes(bytes)
                runOnUiThread {
                    runtime.webExtensionController
                        .install("file://" + file.absolutePath)
                        .accept(
                            { ext ->
                                if (ext != null) registerActionDelegate(ext)
                                statusBar.text =
                                    "Ekstensi terpasang: ${ext?.metaData?.name ?: uri}"
                                toast("Ekstensi terpasang")
                            },
                            { error ->
                                statusBar.text =
                                    "Gagal pasang .xpi: ${error?.message} " +
                                        "(wajib bertanda tangan Mozilla)"
                                toast("Gagal: ${error?.message}")
                            }
                        )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusBar.text = "Gagal baca berkas .xpi: ${e.message}"
                }
            }
        }.start()
    }

    private fun convertCrxFromUri(uri: Uri) {
        statusBar.text = "Mengonversi .crx dari berkas…"
        Thread {
            try {
                val result = CrxConverter.convert(readUriBytes(uri))
                val dir = getExternalFilesDir(null) ?: filesDir
                val safeName = result.name.lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    .ifEmpty { "extension" }
                val outFile = java.io.File(dir, "$safeName-converted.xpi")
                outFile.writeBytes(result.xpiBytes)
                runOnUiThread {
                    statusBar.text = "Konversi .crx selesai: ${outFile.name}"
                    AlertDialog.Builder(this)
                        .setTitle("Hasil konversi .crx")
                        .setMessage(
                            "Berkas: ${outFile.absolutePath}\n\n" +
                                (result.warnings + result.blockers)
                                    .joinToString("\n") { "- $it" }
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusBar.text = "Konversi .crx gagal: ${e.message}"
                }
            }
        }.start()
    }

    private fun showInstallExtensionDialog() {
        val input = EditText(this).apply {
            hint = "https://…/ekstensi.xpi"
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("Pasang ekstensi (.xpi)")
            .setMessage(
                "Tempel URL HTTPS berkas .xpi (ekstensi Firefox/WebExtensions). " +
                    "Ekstensi Chrome .crx tidak didukung engine Gecko."
            )
            .setView(input)
            .setPositiveButton("Pasang") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isEmpty()) return@setPositiveButton
                statusBar.text = "Memasang ekstensi: $url"
                runtime.webExtensionController.install(url).accept(
                    { ext ->
                        if (ext != null) registerActionDelegate(ext)
                        statusBar.text =
                            "Ekstensi terpasang: ${ext?.metaData?.name ?: url}"
                        Toast.makeText(
                            this, "Ekstensi terpasang", Toast.LENGTH_SHORT
                        ).show()
                    },
                    { error ->
                        statusBar.text = "Gagal pasang ekstensi: ${error?.message}"
                        Toast.makeText(
                            this, "Gagal: ${error?.message}", Toast.LENGTH_LONG
                        ).show()
                    }
                )
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}

