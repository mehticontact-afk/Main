package com.example.sessionmeter

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.*
import java.io.File
import java.util.Locale

class SpeedService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager

    // فقط شبکه‌های واقعی (بدون VPN) که اینترنت دارن
    private val nets = HashMap<Network, String?>()
    private var isFg = false
    private var fgFailed = false

    private var sessionStart = 0L
    private var sessionBytes = 0L
    private var last: Map<String, LongArray> = emptyMap()
    private var lastT = 0L

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = nets.isEmpty()
            if (!nets.containsKey(network)) nets[network] = null
            if (wasOffline) goOnline()
        }
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            if (nets.containsKey(network)) nets[network] = linkProperties.interfaceName
        }
        override fun onLost(network: Network) {
            nets.remove(network)
            if (nets.isEmpty()) goOffline()
        }
    }

    private val tick = object : Runnable {
        override fun run() { update(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "Session meter", NotificationManager.IMPORTANCE_LOW)
        )
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(req, callback, handler)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (!isFg) {
            // اندروید اجبار می‌کنه بعد از startForegroundService نوتیف نشون بدیم
            show("Session Meter", "Starting…", "")
            handler.postDelayed({ if (nets.isEmpty()) goOffline() }, 1500)
        }
        return START_STICKY
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { cm.unregisterNetworkCallback(callback) }
        nm.cancel(ID)
        super.onDestroy()
    }

    private fun goOnline() {
        sessionStart = SystemClock.elapsedRealtime()
        sessionBytes = 0L
        last = emptyMap()
        lastT = sessionStart
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        show("↓ 0 B/s   ↑ 0 B/s", "Session: 0 B · 0:00:00", "0|B")
    }

    private fun goOffline() {
        handler.removeCallbacks(tick)
        if (isFg) {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            isFg = false
        }
        fgFailed = false
        nm.cancel(ID)
    }

    // اگه VPN روشن باشه، TrafficStats هر بایت رو دو بار می‌شماره
    private fun isVpnOn(): Boolean =
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    // مصرف واقعی فقط از اینترفیس‌های فیزیکی (Wi-Fi / سیم‌کارت)؛ VPN دوبار شمرده نمی‌شه
    private fun readCounters(): Map<String, LongArray> {
        val m = HashMap<String, LongArray>()
        for (n in nets.values.filterNotNull().toSet()) {
            val r = readIface(n, "rx_bytes")
            val t = readIface(n, "tx_bytes")
            if (r != null && t != null) m[n] = longArrayOf(r, t)
        }
        if (m.isEmpty()) {
            m["total"] = longArrayOf(
                TrafficStats.getTotalRxBytes().coerceAtLeast(0),
                TrafficStats.getTotalTxBytes().coerceAtLeast(0)
            )
        }
        return m
    }

    private fun readIface(name: String, file: String): Long? = try {
        File("/sys/class/net/$name/statistics/$file").readText().trim().toLong()
    } catch (e: Exception) { null }

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        lastT = now

        val cur = readCounters()
        var dRx = 0L; var dTx = 0L
        for ((k, v) in cur) {
            val p = last[k] ?: continue
            dRx += if (v[0] >= p[0]) v[0] - p[0] else v[0]
            dTx += if (v[1] >= p[1]) v[1] - p[1] else v[1]
        }
        if (cur.containsKey("total") && isVpnOn()) { dRx /= 2; dTx /= 2 }
        last = cur
        sessionBytes += dRx + dTx

        val down = (dRx / dt).toLong()
        val up = (dTx / dt).toLong()
        show(
            "↓ ${speed(down)}   ↑ ${speed(up)}",
            "Session: ${size(sessionBytes)} · ${dur(now - sessionStart)}",
            iconText(down)
        )
    }

    private fun show(title: String, text: String, icon: String) {
        val n = build(title, text, icon)
        if (!isFg && !fgFailed) {
            try {
                if (Build.VERSION.SDK_INT >= 34)
                    startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                else startForeground(ID, n)
                isFg = true
                return
            } catch (e: Exception) {
                fgFailed = true
            }
        }
        nm.notify(ID, n)
    }

    private fun build(title: String, text: String, icon: String): Notification {
        val parts = if (icon.isEmpty()) listOf("--", "") else icon.split("|")
        return Notification.Builder(this, CH)
            .setSmallIcon(iconOf(parts[0], parts[1]))
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .build()
    }

    private fun iconText(bps: Long): String = when {
        bps >= 1_000_000 -> String.format(Locale.US, "%.1f|MB", bps / 1_000_000.0)
        bps >= 1_000 -> "${bps / 1000}|KB"
        else -> "$bps|B"
    }

    private fun iconOf(num: String, unit: String): Icon {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        p.textSize = 54f; c.drawText(num, 48f, 52f, p)
        p.textSize = 34f; c.drawText(unit, 48f, 90f, p)
        return Icon.createWithBitmap(bmp)
    }

    private fun speed(b: Long) = "${size(b)}/s"
    private fun size(b: Long): String = when {
        b >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
    private fun dur(ms: Long): String {
        val s = ms / 1000
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60)
    }

    companion object { const val CH = "session_meter"; const val ID = 1 }
}
