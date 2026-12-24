package com.nerds.browser.gecko

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Konektor custom Muse untuk Nerds Browser Gecko — PRIORITAS tetap ada.
 * Protokol sama persis dengan Nerds Browser WebView: polling keluar HTTPS
 * ke relay pribadi, pairing kode sekali pakai, perintah allowlist saja,
 * notifikasi permanen dengan tombol Putuskan. Tidak membuka port masuk.
 */
class MuseBridgeService : Service() {

    interface CommandExecutor {
        @Throws(Exception::class)
        fun execute(cmd: JSONObject): JSONObject
    }

    private lateinit var prefs: SharedPreferences
    private var loopThread: Thread? = null
    @Volatile private var loopAlive = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        createChannel()
        startForegroundWithNotification()
        acquireWakeLock()
        running = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && ACTION_STOP == intent.action) {
            prefs.edit().putBoolean("muse_enabled", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        if (!prefs.getBoolean("muse_enabled", false) ||
            prefs.getString("muse_device_token", "").isNullOrEmpty()
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!loopAlive) {
            loopAlive = true
            loopThread = Thread({ pollLoop() }, "muse-bridge-gecko").apply {
                isDaemon = true
                start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        loopAlive = false
        running = false
        loopThread?.interrupt()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swipe task tidak mematikan konektor; tombol Putuskan di notifikasi
        // adalah saklar matinya.
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID, "Konektor Muse", NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "Menjaga Nerds Browser Gecko terhubung ke Muse di background"
        channel.setShowBadge(false)
        nm.createNotificationChannel(channel)
    }

    private fun startForegroundWithNotification() {
        val open = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(
            this, 1, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = Intent(this, MuseBridgeService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 2, stop,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        val notification = builder
            .setContentTitle("Konektor Muse aktif")
            .setContentText("Nerds Browser Gecko terhubung di background — Muse bisa mengontrol tab")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(openPi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Putuskan", stopPi)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        try {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return
            wakeLock = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "nerds-browser-gecko:muse-bridge"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (ignored: Exception) {
        }
    }

    private fun pollLoop() {
        while (loopAlive && prefs.getBoolean("muse_enabled", false)) {
            try {
                val relay = prefs.getString("muse_relay", "") ?: ""
                val token = prefs.getString("muse_device_token", "") ?: ""
                if (relay.isEmpty() || token.isEmpty()) break
                val res = http(relay, "GET", "/v1/device/commands", null, token)
                prefs.edit().putString("muse_last_error", "")
                    .putLong("muse_last_poll", System.currentTimeMillis()).apply()
                val commands: JSONArray? = res.optJSONArray("commands")
                if (commands != null) {
                    for (i in 0 until commands.length()) {
                        val cmd = commands.getJSONObject(i)
                        val payload = JSONObject()
                        try {
                            payload.put("ok", true)
                            payload.put("result", executeWithActivity(cmd))
                        } catch (e: Exception) {
                            payload.put("ok", false)
                            payload.put("error", e.message ?: e.toString())
                        }
                        http(
                            relay, "POST",
                            "/v1/device/commands/" + cmd.getString("command_id") + "/result",
                            payload, token
                        )
                    }
                }
                Thread.sleep(4000)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                prefs.edit().putString("muse_last_error", e.message ?: e.toString()).apply()
                try {
                    Thread.sleep(8000)
                } catch (ie: InterruptedException) {
                    break
                }
            }
        }
        loopAlive = false
        stopSelf()
    }

    @Throws(Exception::class)
    private fun executeWithActivity(cmd: JSONObject): JSONObject {
        var current = executor
        if (current == null) {
            val open = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("muse_wake", true)
            try {
                startActivity(open)
            } catch (ignored: Exception) {
            }
            val deadline = System.currentTimeMillis() + 20000
            while (executor == null && System.currentTimeMillis() < deadline) {
                Thread.sleep(500)
            }
            current = executor ?: throw Exception(
                "Nerds Browser Gecko belum terbuka di HP — buka aplikasinya sekali, lalu coba lagi"
            )
        }
        return current.execute(cmd)
    }

    companion object {
        const val PREFS = "nerds_browser_gecko"
        const val ACTION_START = "com.nerds.browser.gecko.MUSE_START"
        const val ACTION_STOP = "com.nerds.browser.gecko.MUSE_STOP"
        private const val CHANNEL_ID = "muse_bridge"
        private const val NOTIF_ID = 7102

        @Volatile private var executor: CommandExecutor? = null
        @Volatile var running = false
            private set

        fun registerExecutor(e: CommandExecutor) {
            executor = e
        }

        fun unregisterExecutor(e: CommandExecutor) {
            if (executor === e) executor = null
        }

        fun startIfNeeded(ctx: Context) {
            val prefs = ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
            if (!prefs.getBoolean("muse_enabled", false)) return
            if (prefs.getString("muse_device_token", "").isNullOrEmpty()) return
            val intent = Intent(ctx, MuseBridgeService::class.java).setAction(ACTION_START)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
                else ctx.startService(intent)
            } catch (e: Exception) {
                prefs.edit().putString(
                    "muse_last_error", "background start ditolak: ${e.message}"
                ).apply()
            }
        }

        fun stop(ctx: Context) {
            try {
                ctx.stopService(Intent(ctx, MuseBridgeService::class.java))
            } catch (ignored: Exception) {
            }
        }

        @Throws(Exception::class)
        fun http(
            relay: String,
            method: String,
            path: String,
            body: JSONObject?,
            token: String?
        ): JSONObject {
            val connection = URL(relay + path).openConnection() as HttpURLConnection
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            if (body != null && method != "GET") {
                val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { out: OutputStream -> out.write(bytes) }
            }
            val code = connection.responseCode
            val input: InputStream? =
                if (code in 200..299) connection.inputStream else connection.errorStream
            var text = ""
            if (input != null) {
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                var read: Int
                while (input.read(chunk).also { read = it } > 0) {
                    buffer.write(chunk, 0, read)
                }
                text = String(buffer.toByteArray(), StandardCharsets.UTF_8)
            }
            val json = if (text.isEmpty()) JSONObject() else JSONObject(text)
            if (code !in 200..299) {
                throw Exception(json.optString("error", "HTTP $code"))
            }
            return json
        }
    }
}
