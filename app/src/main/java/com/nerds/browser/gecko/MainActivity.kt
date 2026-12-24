package com.nerds.browser.gecko

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.os.Environment
import android.provider.MediaStore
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
import android.widget.ScrollView
import android.widget.TextView
import android.widget.PopupMenu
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
import org.mozilla.geckoview.GeckoRuntimeSettings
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
    private var desktopMode = true // HP terlihat laptop: desktop sejak awal
    private var canGoBack = false
    private lateinit var progressBar: ProgressBar
    private lateinit var geckoViewRef: GeckoView
    private var extensionCount = 0
    private var privateTab = false
    private var showingPopup = false
    // Tab sungguhan: tiap tab sesi Gecko sendiri, hitungan di toolbar
    // dan daftar Tab mengikuti jumlah ini (bukan selalu 1).
    private class TabInfo(
        val session: GeckoSession,
        var url: String,
        val privateMode: Boolean,
        var title: String = ""
    )
    private val tabs = mutableListOf<TabInfo>()
    private var activeTabIndex = 0
    private lateinit var tabCountView: TextView
    private lateinit var installBar: Button

    private val museExecutor = object : MuseBridgeService.CommandExecutor {
        override fun execute(cmd: JSONObject): JSONObject = executeMuseCommand(cmd)
    }

    external fun handleExtensionMessage(message: String): String

    companion object {
        private const val REQ_PICK_XPI = 4101
        private const val REQ_PICK_CRX = 4102
        // UA laptop Windows Chrome: situs & sistem membaca HP ini
        // sebagai laptop desktop, bukan HP Android.
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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
        tabCountView = TextView(this).apply {
            text = "1"
            textSize = 14f
            setTextColor(Color.parseColor("#F4F6FF"))
            gravity = Gravity.CENTER
            background = rounded("#212B47", 8)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setOnClickListener { showTabDialog() }
        }
        val menuButton = iconBtn("⋮").apply {
            setOnClickListener { showMainMenu(it) }
        }
        toolbar.addView(backButton)
        toolbar.addView(fwdButton)
        toolbar.addView(reloadButton)
        toolbar.addView(addressBar)
        toolbar.addView(goButton)
        toolbar.addView(tabCountView)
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
                        else -> showMainMenu(it)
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

        // Bilah pasang ekstensi: muncul sendiri di halaman Chrome Web
        // Store / AMO, jadi tidak perlu berburu menu Ekstensi.
        installBar = Button(this).apply {
            text = "⬇ Pasang ekstensi ini"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.parseColor("#0B0F1A"))
            background = rounded("#2DD4BF", 14)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            ).apply { setMargins(dp(10), dp(4), dp(10), dp(4)) }
            setOnClickListener { installCurrentPageExtension() }
        }
        root.addView(toolbar)
        root.addView(progressBar)
        root.addView(statusBar)
        root.addView(geckoView)
        root.addView(installBar)
        root.addView(bottomBar)
        setContentView(root)

        geckoViewRef = geckoView
        runtime = sharedRuntime ?: createRuntime().also { sharedRuntime = it }
        session = GeckoSession()
        tabs += TabInfo(session, "nerds://home.html", false)
        activeTabIndex = 0
        attachDelegates(session)
        applyDesktopIdentity(session)
        session.open(runtime)
        geckoView.setSession(session)
        updateTabCount()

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

    /**
     * Semua ekstensi bisa dipasang: pref xpinstall.signatures.required
     * dimatikan lewat config YAML GeckoView (embedder bukan Firefox
     * rilis, pref ini dihormati), jadi .xpi hasil konversi .crx Chrome
     * dan .xpi tanpa tanda tangan Mozilla tetap bisa dipasang.
     * Identitas laptop: UA Chrome Windows desktop sejak awal.
     */
    private fun createRuntime(): GeckoRuntime {
        val config = File(filesDir, "geckoview-config.yaml")
        try {
            config.writeText(
                "prefs:\n" +
                    "  xpinstall.signatures.required: false\n" +
                    "  extensions.install.requireBuiltInCerts: false\n" +
                    "  extensions.autoDisableScopes: 0\n" +
                    "  extensions.enabledScopes: 15\n" +
                    "  general.useragent.override: \"" + DESKTOP_UA + "\"\n"
            )
        } catch (ignored: Exception) {
        }
        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(config.absolutePath)
            .aboutConfigEnabled(true)
            .build()
        return GeckoRuntime.create(this, settings)
    }

    private fun applyDesktopIdentity(s: GeckoSession) {
        if (desktopMode) {
            s.settings.userAgentMode =
                org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
            s.settings.viewportMode =
                org.mozilla.geckoview.GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
            s.settings.userAgentOverride = DESKTOP_UA
        } else {
            s.settings.userAgentMode =
                org.mozilla.geckoview.GeckoSessionSettings.USER_AGENT_MODE_MOBILE
            s.settings.viewportMode =
                org.mozilla.geckoview.GeckoSessionSettings.VIEWPORT_MODE_MOBILE
            s.settings.userAgentOverride = null
        }
    }

    private fun attachDelegates(s: GeckoSession) {
        s.settings.useTrackingProtection = false
        s.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny> {
                // Tautan berkas ekstensi tidak bisa dibuka sebagai halaman:
                // .xpi langsung dipasang, .crx dikonversi + dicoba pasang.
                val uri = request.uri
                val lower = uri.lowercase().substringBefore('?')
                if (lower.endsWith(".xpi")) {
                    runOnUiThread { installXpiFromUrl(uri) }
                    return GeckoResult.deny()
                }
                if (lower.endsWith(".crx")) {
                    runOnUiThread { convertCrxFromUrl(uri, tryInstall = true) }
                    return GeckoResult.deny()
                }
                return GeckoResult.allow()
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                if (!url.isNullOrEmpty()) {
                    tabs.firstOrNull { it.session === session }?.url =
                        if (url.startsWith("data:text/html")) {
                            tabs.firstOrNull { it.session === session }?.url
                                ?: "nerds://home.html"
                        } else {
                            url
                        }
                    if (session !== this@MainActivity.session) return
                    // Halaman aset (Beranda/Tools) dimuat sebagai data URI:
                    // jangan biarkan data:text/html bocor ke judul tab,
                    // bilah alamat, salin tautan, atau daftar Muse.
                    currentUrl = if (url.startsWith("data:text/html")) {
                        tabs.getOrNull(activeTabIndex)?.url
                            ?.takeIf { it.startsWith("nerds://") }
                            ?: "nerds://home.html"
                    } else {
                        url
                    }
                    updateInstallBar(currentUrl)
                    if (!addressBar.hasFocus()) {
                        addressBar.setText(
                            when {
                                url.startsWith("resource://android/assets/") ||
                                    url.startsWith("data:text/html") -> ""
                                url == "about:blank" -> ""
                                else -> url
                            }
                        )
                    }
                    if (!privateTab &&
                        (url.startsWith("http://") || url.startsWith("https://"))
                    ) {
                        recordHistory(url)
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
        s.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    tabs.firstOrNull { it.session === session }?.title =
                        title.trim().take(80)
                }
            }
        }
        s.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                progressBar.progress = progress
                progressBar.visibility =
                    if (progress in 1..99) View.VISIBLE else View.GONE
            }
        }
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
            tabs.getOrNull(activeTabIndex)?.let {
                it.url = currentUrl
                it.title = if (name == "tools.html") "Tools" else "Beranda"
            }
            updateInstallBar(currentUrl)
            if (!addressBar.hasFocus()) addressBar.setText("")
        } catch (e: Exception) {
            session.loadUri("https://www.google.com/")
        }
    }

    private fun loadFromAddressBar() {
        val input = addressBar.text.toString().trim()
        if (input.isEmpty()) return
        val url = when {
            input.startsWith("http://") || input.startsWith("https://") -> input
            input.contains(".") && !input.contains(" ") -> "https://$input"
            else -> "https://www.google.com/search?q=" +
                java.net.URLEncoder.encode(input, "UTF-8")
        }
        session.loadUri(url)
        addressBar.clearFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager
        imm?.hideSoftInputFromWindow(addressBar.windowToken, 0)
    }


    // Menu titik tiga (⋮) persis Nerds Browser WebView (screenshot Geral
    // 25 Des 2026): Pusat Airdrop, Tools, Tab, Ekstensi, Muse, dst.
    private fun showMainMenu(anchor: View) {
        refreshExtensionCount()
        val dark = prefs.getBoolean("dark_page", false)
        val options = arrayOf(
            "🪂 Pusat Airdrop",
            "🧰 Tools",
            "Tab baru",
            "Tab privat baru",
            "Ekstensi ($extensionCount)",
            "Konektor Muse",
            "Chrome Web Store",
            "Tandai halaman ini",
            "Penanda",
            "Riwayat",
            "Unduhan",
            "Cari di halaman",
            "Mode baca",
            "Terjemahkan halaman",
            if (dark) "Mode gelap halaman: aktif" else "Mode gelap halaman",
            "Screenshot halaman",
            "Salin tautan",
            "Lihat sumber halaman",
            "Bagikan halaman",
            if (desktopMode) "Mode desktop (laptop): aktif" else "Mode desktop (laptop)",
            "⟳ Muat ulang"
        )
        // PopupMenu menempel di tombol ⋮ kanan atas / Menu kanan bawah,
        // rata kanan, tidak menutup tengah layar seperti AlertDialog.
        val popup = PopupMenu(this, anchor, Gravity.END)
        // Pembatas antar kelompok ala menu Chrome: grup berbeda
        // digambar garis pemisah oleh Android (API 28+).
        val groups = intArrayOf(
            0, 0,          // Airdrop, Tools
            1, 1, 1, 1, 1, // Tab, Ekstensi, Muse, Web Store
            2, 2, 2, 2,    // Tandai, Penanda, Riwayat, Unduhan
            3, 3, 3, 3, 3, 3, 3, 3, // Cari..Bagikan
            4, 4           // Desktop, Muat ulang
        )
        options.forEachIndexed { index, title ->
            popup.menu.add(groups[index], index, index, title)
        }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            popup.menu.setGroupDividerEnabled(true)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                0 -> showAirdropDialog()
                1 -> loadAssetPage("tools.html")
                2 -> newTab(privateMode = false)
                3 -> newTab(privateMode = true)
                4 -> showExtensionDialog()
                5 -> showMuseDialog()
                6 -> session.loadUri("https://chromewebstore.google.com")
                7 -> addBookmark()
                8 -> showUrlList("Penanda", "bookmarks")
                9 -> showUrlList("Riwayat", "history")
                10 -> showDownloads()
                11 -> findInPage()
                12 -> readerMode()
                13 -> translatePage()
                14 -> toggleDarkPage()
                15 -> screenshotPage()
                16 -> copyLink()
                17 -> viewSource()
                18 -> sharePage()
                19 -> toggleDesktopMode()
                else -> session.reload()
            }
            true
        }
        popup.show()
    }

    private fun updateTabCount() {
        if (::tabCountView.isInitialized) {
            tabCountView.text = tabs.size.coerceAtLeast(1).toString()
        }
    }

    private fun switchTab(index: Int) {
        val tab = tabs.getOrNull(index) ?: return
        activeTabIndex = index
        session = tab.session
        privateTab = tab.privateMode
        showingPopup = false
        currentUrl = tab.url
        geckoViewRef.setSession(tab.session)
        if (!addressBar.hasFocus()) {
            addressBar.setText(
                if (tab.url.startsWith("http")) tab.url else ""
            )
        }
        updateInstallBar(tab.url)
        updateTabCount()
    }

    private fun newTab(privateMode: Boolean) {
        val settings = org.mozilla.geckoview.GeckoSessionSettings.Builder()
            .usePrivateMode(privateMode)
            .build()
        val fresh = GeckoSession(settings)
        attachDelegates(fresh)
        applyDesktopIdentity(fresh)
        fresh.open(runtime)
        tabs += TabInfo(fresh, "nerds://home.html", privateMode)
        switchTab(tabs.lastIndex)
        loadAssetPage("home.html")
        toast(
            if (privateMode) "Tab privat baru (${tabs.size} tab)"
            else "Tab baru (${tabs.size} tab)"
        )
    }

    private fun closeActiveTab() {
        val removed = tabs.getOrNull(activeTabIndex) ?: return
        tabs.removeAt(activeTabIndex)
        try {
            removed.session.close()
        } catch (ignored: Exception) {
        }
        if (tabs.isEmpty()) {
            newTab(privateMode = false)
            return
        }
        switchTab(activeTabIndex.coerceAtMost(tabs.lastIndex))
        toast("Tab ditutup (${tabs.size} tab)")
    }

    private fun loadStringList(key: String): MutableList<String> {
        val raw = prefs.getString(key, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        return MutableList(arr.length()) { arr.optString(it) }
            .filter { it.isNotEmpty() }.toMutableList()
    }

    private fun saveStringList(key: String, list: List<String>) {
        prefs.edit().putString(key, JSONArray(list).toString()).apply()
    }

    private fun recordHistory(url: String) {
        val list = loadStringList("history")
        if (list.firstOrNull() == url) return
        list.remove(url)
        list.add(0, url)
        saveStringList("history", list.take(200))
    }

    private fun addBookmark() {
        if (!currentUrl.startsWith("http")) {
            toast("Halaman ini tidak bisa ditandai")
            return
        }
        val list = loadStringList("bookmarks")
        if (currentUrl in list) {
            toast("Sudah ada di Penanda")
            return
        }
        list.add(0, currentUrl)
        saveStringList("bookmarks", list.take(200))
        toast("Ditandai ✓")
    }

    private fun showUrlList(title: String, key: String) {
        val list = loadStringList(key)
        if (list.isEmpty()) {
            toast("$title kosong")
            return
        }
        showDividedListDialog(
            title,
            list + "🗑 Hapus semua",
            list.map { url -> { session.loadUri(url) } } + listOf({
                saveStringList(key, emptyList())
                toast("$title dihapus")
            })
        )
    }

    private fun showDownloads() {
        val dir = getExternalFilesDir(null)
        val files = dir?.listFiles()?.sortedByDescending { it.lastModified() }
            ?: emptyList()
        val names = files.map { it.name }.toMutableList()
        names.add("Buka aplikasi Unduhan")
        showDividedListDialog(
            "Unduhan",
            names,
            names.indices.map { which -> {
                if (which == names.lastIndex) {
                    try {
                        startActivity(
                            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS)
                        )
                    } catch (e: Exception) {
                        toast("Aplikasi Unduhan tidak tersedia")
                    }
                } else {
                    toast(files[which].absolutePath)
                }
            } }
        )
    }

    private fun findInPage() {
        val input = EditText(this).apply {
            hint = "Kata yang dicari"
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle("Cari di halaman")
            .setView(input)
            .setPositiveButton("Cari") { _, _ ->
                val query = input.text.toString().trim()
                if (query.isEmpty()) return@setPositiveButton
                session.finder.find(query, 0).accept(
                    { result ->
                        runOnUiThread {
                            statusBar.text = if (result != null && result.found) {
                                "Ketemu ${result.current} dari ${result.total}"
                            } else {
                                "Tidak ketemu: $query"
                            }
                        }
                    },
                    { error ->
                        runOnUiThread {
                            toast("Cari gagal: ${errorText(error)}")
                        }
                    }
                )
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun readerMode() {
        if (!currentUrl.startsWith("http")) {
            toast("Mode baca hanya untuk halaman web")
            return
        }
        session.loadUri(
            "about:reader?url=" + java.net.URLEncoder.encode(currentUrl, "UTF-8")
        )
    }

    private fun translatePage() {
        if (!currentUrl.startsWith("http")) {
            toast("Terjemahkan hanya untuk halaman web")
            return
        }
        session.loadUri(
            "https://translate.google.com/translate?sl=auto&tl=id&u=" +
                java.net.URLEncoder.encode(currentUrl, "UTF-8")
        )
    }

    private fun toggleDarkPage() {
        val dark = !prefs.getBoolean("dark_page", false)
        prefs.edit().putBoolean("dark_page", dark).apply()
        // Gecko mengikuti prefers-color-scheme dari tema sistem; tanpa
        // content script tidak ada injeksi CSS paksa, jadi status ini
        // jujur dilaporkan apa adanya.
        statusBar.text = if (dark) {
            "Mode gelap halaman aktif (situs yang mendukung dark mode)"
        } else {
            "Mode gelap halaman nonaktif"
        }
        session.reload()
    }

    private fun screenshotPage() {
        geckoViewRef.capturePixels().accept(
            { bitmap ->
                if (bitmap == null) {
                    runOnUiThread { toast("Screenshot kosong") }
                    return@accept
                }
                Thread {
                    try {
                        val name = "nerds-" + System.currentTimeMillis() + ".jpg"
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                            if (android.os.Build.VERSION.SDK_INT >= 29) {
                                put(
                                    MediaStore.Images.Media.RELATIVE_PATH,
                                    Environment.DIRECTORY_PICTURES + "/NerdsBrowser"
                                )
                            }
                        }
                        val uri = contentResolver.insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                        ) ?: throw Exception("MediaStore menolak")
                        contentResolver.openOutputStream(uri)?.use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                        }
                        runOnUiThread { toast("Screenshot tersimpan: $name") }
                    } catch (e: Exception) {
                        runOnUiThread {
                            toast("Screenshot gagal: ${e.message}")
                        }
                    }
                }.start()
            },
            { error ->
                runOnUiThread { toast("Screenshot gagal: ${errorText(error)}") }
            }
        )
    }

    private fun copyLink() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
            as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("url", currentUrl))
        toast("Tautan disalin")
    }

    private fun viewSource() {
        if (!currentUrl.startsWith("http")) {
            toast("Sumber hanya untuk halaman web")
            return
        }
        session.loadUri("view-source:$currentUrl")
    }

    private fun sharePage() {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, currentUrl)
        }
        try {
            startActivity(Intent.createChooser(intent, "Bagikan halaman"))
        } catch (e: Exception) {
            toast("Tidak ada aplikasi untuk berbagi")
        }
    }

    private fun cleanTabLabel(tab: TabInfo, index: Int): String {
        val where = when {
            tab.title.isNotEmpty() &&
                !tab.url.startsWith("nerds://") -> tab.title
            tab.url == "nerds://home.html" -> "Beranda"
            tab.url == "nerds://tools.html" -> "Tools"
            tab.url.startsWith("data:") -> "Beranda"
            else -> try {
                java.net.URI(tab.url).host ?: tab.url.take(48)
            } catch (e: Exception) {
                tab.url.take(48)
            }
        }
        val mark = if (index == activeTabIndex) "● " else "○ "
        val priv = if (tab.privateMode) " (privat)" else ""
        return "$mark${index + 1}. $where$priv"
    }

    private fun showTabDialog() {
        val labels = tabs.mapIndexed { i, tab -> cleanTabLabel(tab, i) }
        showDividedListDialog(
            "Tab (${tabs.size})",
            labels + listOf("＋ Tab baru", "🕶 Tab privat baru", "✕ Tutup tab ini"),
            labels.indices.map { which -> { switchTab(which) } } + listOf(
                { newTab(false) },
                { newTab(true) },
                { closeActiveTab() }
            )
        )
    }

    private fun showAirdropDialog() {
        val names = arrayOf("Galxe", "Layer3", "Zealy", "QuestN", "Superteam Earn", "TaskOn")
        val urls = arrayOf(
            "https://app.galxe.com", "https://layer3.xyz", "https://zealy.io",
            "https://app.questn.com", "https://superteam.fun/earn",
            "https://taskon.xyz"
        )
        showDividedListDialog(
            "🪂 Pusat Airdrop — wallet burner saja",
            names.toList(),
            urls.map { url -> { session.loadUri(url) } }
        )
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
                    statusBar.text = "Bridge ekstensi error: ${errorText(error)}"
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
        val popup = if (existing != null && existing.isOpen) {
            existing
        } else {
            GeckoSession().also {
                it.open(runtime)
                popupSession = it
            }
        }
        // Popup ekstensi (wallet dll.) benar-benar ditampilkan menggantikan
        // halaman; tombol Back HP kembali ke sesi utama.
        runOnUiThread {
            showingPopup = true
            geckoViewRef.setSession(popup)
            statusBar.text = "Popup ekstensi — Back untuk kembali"
        }
        return GeckoResult.fromValue(popup)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (showingPopup) {
            showingPopup = false
            geckoViewRef.setSession(session)
        } else if (canGoBack) {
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
        tabs.forEach { applyDesktopIdentity(it.session) }
        statusBar.text = if (desktopMode) {
            "Mode laptop aktif: situs membaca HP ini sebagai laptop Windows"
        } else {
            "Mode HP aktif"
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
                JSONObject().put("url", url).put("tab_id", activeTabIndex + 1)
            }
            "search" -> {
                val query = args.optString("query", "")
                val url = "https://www.google.com/search?q=" +
                    java.net.URLEncoder.encode(query, "UTF-8")
                onUi { session.loadUri(url) }
                JSONObject().put("url", url).put("tab_id", activeTabIndex + 1)
            }
            "list_tabs" -> {
                val arr = JSONArray()
                tabs.forEachIndexed { i, tab ->
                    arr.put(
                        JSONObject().put("tab_id", i + 1)
                            .put("url", tab.url)
                            .put("active", i == activeTabIndex)
                    )
                }
                JSONObject().put("tabs", arr)
            }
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

    /**
     * Loader ekstensi. Jalur yang benar-benar bisa memasang di Gecko:
     * 1. Katalog AMO (addons.mozilla.org) — .xpi bertanda tangan Mozilla,
     *    sekali ketuk pasang. Ini jalur utama.
     * 2. Halaman Chrome Web Store yang sedang dibuka — .crx diunduh dari
     *    Google, dikonversi, lalu DICOBA pasang; Gecko menolak paket tanpa
     *    tanda tangan Mozilla, jadi kegagalan dijelaskan + ditawari versi
     *    Firefox di AMO. OKX/Rabby tidak punya versi Firefox resmi.
     * 3. Berkas .xpi/.crx dari file picker dan URL langsung.
     */
    private fun refreshExtensionCount() {
        runtime.webExtensionController.list().accept { extensions ->
            extensionCount = extensions?.count { !it.isBuiltIn } ?: 0
        }
    }

    private fun chromeWebStoreId(url: String): String? {
        if (!url.contains("chromewebstore.google.com") &&
            !url.contains("chrome.google.com/webstore")
        ) {
            return null
        }
        return Regex("/([a-p]{32})(?:[/?#]|$)").find(url)?.groupValues?.get(1)
    }

    private fun chromeWebStoreSlug(url: String): String {
        val parts = url.substringBefore('?').split('/').filter { it.isNotEmpty() }
        val idIndex = parts.indexOfFirst { it.matches(Regex("[a-p]{32}")) }
        return if (idIndex > 0) parts[idIndex - 1].replace('-', ' ') else ""
    }

    private fun amoSlug(url: String): String? {
        if (!url.contains("addons.mozilla.org")) return null
        return Regex("/addon/([^/?#]+)").find(url)?.groupValues?.get(1)
    }


    /**
     * Dialog daftar dengan pembatas antar pilihan. AlertDialog.setItems
     * bawaan Android tidak menggambar garis pemisah di tema gelap ini,
     * jadi pilihan Ekstensi/Tools terlihat menyatu tanpa batas
     * (keluhan Geral 25 Des 2026). Setiap baris di sini dipisah garis
     * 1dp, padding lega, dan efek sentuh (ripple).
     */
    private fun showDividedListDialog(
        title: String,
        labels: List<String>,
        actions: List<() -> Unit>
    ) {
        fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        lateinit var dialog: AlertDialog
        labels.forEachIndexed { index, label ->
            if (index > 0) {
                list.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, dp(1)
                    ).apply { setMargins(dp(20), 0, dp(20), 0) }
                    setBackgroundColor(Color.parseColor("#3A4566"))
                })
            }
            list.addView(TextView(this).apply {
                text = label
                textSize = 15.5f
                minHeight = dp(52)
                gravity = Gravity.CENTER_VERTICAL
                // Baris pasang ekstensi menonjol teal ala tombol Chrome.
                setTextColor(
                    Color.parseColor(
                        if (label.startsWith("⬇")) "#2DD4BF" else "#F4F6FF"
                    )
                )
                setPadding(dp(20), dp(14), dp(20), dp(14))
                isClickable = true
                isFocusable = true
                val ripple = android.util.TypedValue()
                theme.resolveAttribute(
                    android.R.attr.selectableItemBackground, ripple, true
                )
                setBackgroundResource(ripple.resourceId)
                setOnClickListener {
                    dialog.dismiss()
                    actions.getOrNull(index)?.invoke()
                }
            })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(ScrollView(this).apply {
                setBackgroundColor(Color.parseColor("#151B2E"))
                addView(list)
            })
            .setNegativeButton("Tutup", null)
            .create()
        dialog.show()
        // Sudut membulat + garis tepi tema Geral Browser.
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(20).toFloat()
            setColor(Color.parseColor("#151B2E"))
            setStroke(dp(1), Color.parseColor("#3A4566"))
        })
    }

    /** Pesan error Gecko sering null; tampilkan kelas + penyebabnya. */
    private fun errorText(error: Throwable?): String {
        if (error == null) return "Gecko tidak memberi detail error"
        val message = error.message?.takeIf { it.isNotBlank() }
        val cause = error.cause?.message?.takeIf { it.isNotBlank() }
        return when {
            message != null && cause != null -> "$message ($cause)"
            message != null -> message
            cause != null -> cause
            else -> "${error.javaClass.simpleName} tanpa pesan " +
                "(Gecko menolak paketnya, biasanya manifest/API " +
                "Chrome-only yang tidak ada di engine Firefox)"
        }
    }

    private fun showExtensionDialog() {
        refreshExtensionCount()
        val labels = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        val storeId = chromeWebStoreId(currentUrl)
        if (storeId != null) {
            labels += "⬇ Pasang ekstensi ini (Chrome Web Store)"
            actions += { installFromWebStore(storeId) }
        }
        val slug = amoSlug(currentUrl)
        if (slug != null) {
            labels += "⬇ Pasang ekstensi ini (AMO Firefox)"
            actions += { installFromAmoSlug(slug) }
        }
        labels += "🔎 Cari & pasang dari katalog Firefox (AMO)"
        actions += { showAmoSearchDialog() }
        labels += "Ekstensi terpasang ($extensionCount)"
        actions += { showInstalledExtensions() }
        labels += "Pasang .xpi dari berkas"
        actions += { pickExtensionFile(REQ_PICK_XPI) }
        labels += "Pasang .xpi dari URL"
        actions += { showInstallExtensionDialog() }
        labels += "Konversi .crx Chrome dari berkas"
        actions += { pickExtensionFile(REQ_PICK_CRX) }
        labels += "Konversi .crx Chrome dari URL"
        actions += { showConvertCrxDialog() }
        showDividedListDialog("Ekstensi", labels, actions)
    }

    private fun downloadBytes(url: String): ByteArray {
        val connection = URL(url).openConnection() as java.net.HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 20000
        connection.readTimeout = 60000
        connection.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        )
        return connection.inputStream.use { it.readBytes() }
    }

    private fun installFromWebStore(extensionId: String) {
        val nameGuess = chromeWebStoreSlug(currentUrl)
        statusBar.text = "Mengunduh ekstensi dari Chrome Web Store…"
        Thread {
            try {
                val crxUrl = "https://clients2.google.com/service/update2/crx" +
                    "?response=redirect&prodversion=131.0.6778.86" +
                    "&acceptformat=crx2,crx3&x=id%3D" + extensionId +
                    "%26installsource%3Dondemand%26uc"
                val result = CrxConverter.convert(downloadBytes(crxUrl))
                val dir = getExternalFilesDir(null) ?: filesDir
                val safeName = result.name.lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    .ifEmpty { "extension" }
                val outFile = File(dir, "$safeName-converted.xpi")
                outFile.writeBytes(result.xpiBytes)
                runOnUiThread {
                    tryInstallConverted(
                        outFile, result.name, nameGuess,
                        result.blockers + result.warnings
                    )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusBar.text = "Unduh Web Store gagal: ${e.message}"
                    toast("Gagal: ${e.message}")
                }
            }
        }.start()
    }

    /** Coba pasang hasil konversi; bila ditolak tanda tangan, jelaskan. */
    private fun tryInstallConverted(
        xpiFile: File,
        extensionName: String,
        amoQuery: String,
        details: List<String> = emptyList()
    ) {
        statusBar.text = "Memasang $extensionName…"
        runtime.webExtensionController
            .install("file://" + xpiFile.absolutePath)
            .accept(
                { ext ->
                    if (ext != null) registerActionDelegate(ext)
                    refreshExtensionCount()
                    statusBar.text =
                        "Ekstensi terpasang: ${ext?.metaData?.name ?: extensionName}"
                    toast("Ekstensi terpasang ✓")
                },
                { error ->
                    val query = amoQuery.ifEmpty { extensionName }
                    AlertDialog.Builder(this)
                        .setTitle("Belum bisa dipasang di Gecko")
                        .setMessage(
                            "Penyebabnya: $extensionName adalah ekstensi " +
                                "Chrome (Manifest V3), sedangkan browser " +
                                "ini memakai engine Gecko/Firefox. Paketnya " +
                                "sudah diunduh dari Chrome Web Store dan " +
                                "dikonversi (${xpiFile.name}), tapi Gecko " +
                                "menolak memasangnya.\n\n" +
                                "Detail penolakan: ${errorText(error)}\n\n" +
                                (if (details.isNotEmpty()) {
                                    "Catatan konversi:\n" +
                                        details.take(6).joinToString("\n") {
                                            "• $it"
                                        } + "\n\n"
                                } else {
                                    ""
                                }) +
                                "Ini bukan soal tanda tangan — ekstensi " +
                                "tanpa tanda tangan Mozilla sudah " +
                                "diizinkan di sini. Yang mentok adalah " +
                                "API Chrome-only di dalam ekstensinya " +
                                "yang tidak ada di Gecko. Wallet Chrome " +
                                "seperti OKX/Rabby tidak menerbitkan " +
                                "versi Firefox resmi, dan klonnya di AMO " +
                                "berbahaya (bisa mencuri seed) — jangan " +
                                "dipasang. Untuk Rabby/OKX pakai Titanium " +
                                "(engine Chromium); di browser ini pakai " +
                                "MetaMask versi Firefox resmi dari " +
                                "katalog AMO."
                        )
                        .setPositiveButton("Cari di katalog AMO") { _, _ ->
                            searchAmo(query)
                        }
                        .setNegativeButton("Tutup", null)
                        .show()
                }
            )
    }

    private fun showAmoSearchDialog() {
        val quick = arrayOf(
            "🔎 Cari nama ekstensi…",
            "uBlock Origin",
            "MetaMask (wallet resmi Firefox)",
            "Dark Reader",
            "Tampermonkey"
        )
        // Slug resmi langsung: pencarian "MetaMask" di AMO Android
        // hanya memunculkan klon palsu, slug resmi ether-metamask aman.
        val slugs = arrayOf(
            "", "ublock-origin", "ether-metamask", "darkreader", "tampermonkey"
        )
        showDividedListDialog(
            "Katalog Firefox (AMO) — sekali ketuk pasang",
            quick.toList(),
            quick.indices.map { which -> {
                if (which == 0) {
                    val input = EditText(this).apply {
                        hint = "Nama ekstensi, mis. uBlock"
                        isSingleLine = true
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Cari di AMO")
                        .setView(input)
                        .setPositiveButton("Cari") { _, _ ->
                            val q = input.text.toString().trim()
                            if (q.isNotEmpty()) searchAmo(q)
                        }
                        .setNegativeButton("Batal", null)
                        .show()
                } else {
                    installFromAmoSlug(slugs[which])
                }
            } }
        )
    }

    /** Bilah hijau pasang ekstensi di halaman Web Store / AMO. */
    private fun updateInstallBar(url: String) {
        if (!::installBar.isInitialized) return
        val storeId = chromeWebStoreId(url)
        val slug = amoSlug(url)
        when {
            storeId != null -> {
                val name = chromeWebStoreSlug(url)
                    .replaceFirstChar { it.uppercase() }
                installBar.text =
                    "⬇ Pasang ekstensi ini" +
                        if (name.isNotEmpty()) ": $name" else ""
                installBar.visibility = View.VISIBLE
            }
            slug != null -> {
                installBar.text = "⬇ Pasang ekstensi ini (AMO)"
                installBar.visibility = View.VISIBLE
            }
            else -> installBar.visibility = View.GONE
        }
    }

    private fun installCurrentPageExtension() {
        val storeId = chromeWebStoreId(currentUrl)
        val slug = amoSlug(currentUrl)
        val name = chromeWebStoreSlug(currentUrl).lowercase()
        when {
            // MetaMask ada versi Firefox resmi: pasang itu, bukan .crx.
            storeId != null && name.contains("metamask") ->
                installFromAmoSlug("ether-metamask")
            storeId != null -> installFromWebStore(storeId)
            slug != null -> installFromAmoSlug(slug)
            else -> showExtensionDialog()
        }
    }

    private val dangerousWalletNames = listOf(
        "okx", "rabby", "bitget", "phantom", "trust wallet", "coinbase wallet"
    )

    private fun searchAmo(query: String) {
        if (dangerousWalletNames.any { query.lowercase().contains(it) }) {
            AlertDialog.Builder(this)
                .setTitle("⚠️ Wallet ini tidak ada versi Firefox resmi")
                .setMessage(
                    "\"$query\" tidak menerbitkan ekstensi Firefox resmi. " +
                        "Hasil pencarian AMO untuk nama ini adalah klon " +
                        "palsu yang bisa mencuri seed phrase — tidak " +
                        "ditampilkan. Pakai Titanium untuk wallet Chrome, " +
                        "atau MetaMask versi Firefox resmi di katalog AMO."
                )
                .setPositiveButton("Cari MetaMask resmi") { _, _ ->
                    searchAmo("MetaMask")
                }
                .setNegativeButton("Tutup", null)
                .show()
            return
        }
        statusBar.text = "Mencari di katalog AMO: $query…"
        Thread {
            try {
                val api = "https://addons.mozilla.org/api/v5/addons/search/" +
                    "?q=" + java.net.URLEncoder.encode(query, "UTF-8") +
                    "&app=android&type=extension&page_size=10"
                val json = JSONObject(String(downloadBytes(api), Charsets.UTF_8))
                val results = json.optJSONArray("results") ?: JSONArray()
                val items = mutableListOf<Pair<String, String>>()
                for (i in 0 until results.length()) {
                    val addon = results.optJSONObject(i) ?: continue
                    val nameObj = addon.opt("name")
                    val name = when (nameObj) {
                        is JSONObject -> nameObj.optString(
                            "en-US", nameObj.optString("id", "Ekstensi")
                        )
                        else -> nameObj?.toString() ?: "Ekstensi"
                    }
                    val author = addon.optJSONArray("authors")
                        ?.optJSONObject(0)?.optString("name", "") ?: ""
                    val fileUrl = addon.optJSONObject("current_version")
                        ?.optJSONObject("file")?.optString("url", "") ?: ""
                    if (fileUrl.isNotEmpty()) {
                        items += (name + if (author.isNotEmpty()) {
                            " — $author"
                        } else {
                            ""
                        }) to fileUrl
                    }
                }
                runOnUiThread {
                    if (items.isEmpty()) {
                        toast("Tidak ketemu di AMO: $query")
                        return@runOnUiThread
                    }
                    showDividedListDialog(
                        "Hasil AMO: $query",
                        items.map { it.first },
                        items.map { item -> { installXpiFromUrl(item.second) } }
                    )
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusBar.text = "Cari AMO gagal: ${e.message}"
                    toast("Cari AMO gagal: ${e.message}")
                }
            }
        }.start()
    }

    private fun installFromAmoSlug(slug: String) {
        statusBar.text = "Mengambil ekstensi dari AMO…"
        Thread {
            try {
                val api = "https://addons.mozilla.org/api/v5/addons/addon/" +
                    java.net.URLEncoder.encode(slug, "UTF-8") + "/"
                val json = JSONObject(String(downloadBytes(api), Charsets.UTF_8))
                val fileUrl = json.optJSONObject("current_version")
                    ?.optJSONObject("file")?.optString("url", "") ?: ""
                runOnUiThread {
                    if (fileUrl.isEmpty()) {
                        toast("Berkas .xpi tidak ditemukan di AMO")
                    } else {
                        installXpiFromUrl(fileUrl)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast("AMO gagal: ${e.message}") }
            }
        }.start()
    }

    private fun installXpiFromUrl(url: String) {
        statusBar.text = "Memasang ekstensi…"
        runtime.webExtensionController.install(url).accept(
            { ext ->
                if (ext != null) registerActionDelegate(ext)
                refreshExtensionCount()
                statusBar.text =
                    "Ekstensi terpasang: ${ext?.metaData?.name ?: url} ✓"
                toast("Ekstensi terpasang ✓")
            },
            { error ->
                statusBar.text = "Gagal pasang ekstensi: ${errorText(error)}"
                AlertDialog.Builder(this)
                    .setTitle("Gagal pasang ekstensi")
                    .setMessage(
                        "${errorText(error)}\n\nSemua ekstensi diizinkan " +
                            "di browser ini (tanpa tanda tangan Mozilla). " +
                            "Kalau tetap gagal, ekstensinya memakai API " +
                            "Chrome-only yang tidak ada di Gecko."
                    )
                    .setPositiveButton("Buka katalog AMO") { _, _ ->
                        showAmoSearchDialog()
                    }
                    .setNegativeButton("Tutup", null)
                    .show()
            }
        )
    }

    private fun showInstalledExtensions() {
        runtime.webExtensionController.list().accept(
            { extensions ->
                val list = (extensions ?: emptyList()).filter { !it.isBuiltIn }
                extensionCount = list.size
                runOnUiThread {
                    if (list.isEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle("Ekstensi terpasang (0)")
                            .setMessage(
                                "Belum ada. Pasang dari katalog Firefox " +
                                    "(AMO) — sekali ketuk, bertanda tangan " +
                                    "Mozilla."
                            )
                            .setPositiveButton("Buka katalog AMO") { _, _ ->
                                showAmoSearchDialog()
                            }
                            .setNegativeButton("Tutup", null)
                            .show()
                        return@runOnUiThread
                    }
                    showDividedListDialog(
                        "Ekstensi terpasang (${list.size})",
                        list.map { it.metaData?.name ?: it.id },
                        list.map { ext -> { showExtensionActions(ext) } }
                    )
                }
            },
            { error ->
                runOnUiThread {
                    toast("Gagal daftar ekstensi: ${errorText(error)}")
                }
            }
        )
    }

    private fun showExtensionActions(ext: WebExtension) {
        val name = ext.metaData?.name ?: ext.id
        showDividedListDialog(
            name,
            listOf("Buka popup", "Hapus ekstensi"),
            listOf(
                {
                    val action = extensionActions[ext.id]
                    if (action != null) {
                        action.click()
                    } else {
                        statusBar.text =
                            "$name tidak punya tombol popup (browserAction)"
                    }
                },
                {
                    runtime.webExtensionController.uninstall(ext).accept(
                        {
                            extensionActions.remove(ext.id)
                            refreshExtensionCount()
                            runOnUiThread { toast("Ekstensi dihapus: $name") }
                        },
                        { error ->
                            runOnUiThread {
                                toast("Hapus gagal: ${errorText(error)}")
                            }
                        }
                    )
                }
            )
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
                "Paket dikonversi lalu dicoba pasang. Gecko menolak paket " +
                    "tanpa tanda tangan Mozilla; hasil konversi tetap " +
                    "disimpan untuk ditandatangani via AMO atau dibundel."
            )
            .setView(input)
            .setPositiveButton("Konversi") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) convertCrxFromUrl(url, tryInstall = true)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun convertCrxFromUrl(url: String, tryInstall: Boolean = false) {
        statusBar.text = "Mengunduh & mengonversi .crx…"
        Thread {
            try {
                val result = CrxConverter.convert(downloadBytes(url))
                val dir = getExternalFilesDir(null) ?: filesDir
                val safeName = result.name.lowercase()
                    .replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    .ifEmpty { "extension" }
                val outFile = File(dir, "$safeName-converted.xpi")
                outFile.writeBytes(result.xpiBytes)
                runOnUiThread {
                    if (tryInstall) {
                        tryInstallConverted(
                            outFile, result.name, result.name,
                            result.blockers + result.warnings
                        )
                    } else {
                        statusBar.text = "Konversi .crx selesai: ${outFile.name}"
                    }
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
                val file = File(cacheDir, "picked-extension.xpi")
                file.writeBytes(readUriBytes(uri))
                runOnUiThread {
                    runtime.webExtensionController
                        .install("file://" + file.absolutePath)
                        .accept(
                            { ext ->
                                if (ext != null) registerActionDelegate(ext)
                                refreshExtensionCount()
                                statusBar.text =
                                    "Ekstensi terpasang: ${ext?.metaData?.name ?: uri}"
                                toast("Ekstensi terpasang ✓")
                            },
                            { error ->
                                statusBar.text =
                                    "Gagal pasang .xpi: ${errorText(error)}"
                                AlertDialog.Builder(this@MainActivity)
                                    .setTitle("Gagal pasang .xpi")
                                    .setMessage(
                                        "${errorText(error)}\n\nSemua ekstensi diizinkan " +
                                            "di browser ini. Kalau tetap " +
                                            "gagal, paketnya rusak atau API " +
                                            "Chrome-only."
                                    )
                                    .setPositiveButton("Buka katalog AMO") { _, _ ->
                                        showAmoSearchDialog()
                                    }
                                    .setNegativeButton("Tutup", null)
                                    .show()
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
                val outFile = File(dir, "$safeName-converted.xpi")
                outFile.writeBytes(result.xpiBytes)
                runOnUiThread {
                    tryInstallConverted(
                            outFile, result.name, result.name,
                            result.blockers + result.warnings
                        )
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
                "Tempel URL HTTPS berkas .xpi bertanda tangan Mozilla. " +
                    "Lebih gampang: katalog AMO di menu Ekstensi."
            )
            .setView(input)
            .setPositiveButton("Pasang") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) installXpiFromUrl(url)
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
