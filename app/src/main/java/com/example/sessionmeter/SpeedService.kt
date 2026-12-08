package com.example.sessionmeter

import android.app.*
import android.app.usage.NetworkStatsManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.*
import java.util.Locale

class SpeedService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager
    private lateinit var nsm: NetworkStatsManager

    private var isFg = false
    private var fgFailed = false

    private var wasOnline = false
    private var sessionStartEpoch = 0L
    private var sessionStartElapsed = 0L
    private var baseTotalRx = 0L
    private var baseTotalTx = 0L
    private var lastRx = 0L
    private var lastTx = 0L
    private var lastT = 0L
    private var useNsm = true

    private val tick = object : Runnable {
        override fun run() { update(); handler.postDelayed(this, 1000) }
    }

    override fun onCreate() {
        super.onCreate()
        nm = getSystemService(NotificationManager::class.java)
        cm = getSystemService(ConnectivityManager::class.java)
        nsm = getSystemService(NetworkStatsManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH, "Session meter", NotificationManager.IMPORTANCE_LOW)
        )
        show("Session Meter", "Starting…", "")
        handler.postDelayed(tick, 1000)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int = START_STICKY
    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        nm.cancel(ID)
        super.onDestroy()
    }

    private fun isOnline(): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isVpnActive(): Boolean {
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun canUseNsm(): Boolean = try {
        nsm.querySummaryForDevice(
            ConnectivityManager.TYPE_WIFI, null,
            System.currentTimeMillis() - 60_000, System.currentTimeMillis()
        )
        true
    } catch (_: Exception) { false }

    private fun querySession(): Pair<Long, Long> {
        if (useNsm) {
            val start = sessionStartEpoch
            val end = System.currentTimeMillis()
            if (start > 0L && end > start) {
                var rx = 0L; var tx = 0L
                try {
                    val wifi = nsm.querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, start, end)
                    rx += wifi.rxBytes; tx += wifi.txBytes
                } catch (_: Exception) { }
                try {
                    val mob = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, start, end)
                    rx += mob.rxBytes; tx += mob.txBytes
                } catch (_: Exception) { }
                return Pair(rx, tx)
            }
        }
        val tr = TrafficStats.getTotalRxBytes()
        val tt = TrafficStats.getTotalTxBytes()
        if (tr == TrafficStats.UNSUPPORTED.toLong() || tt == TrafficStats.UNSUPPORTED.toLong())
            return Pair(0L, 0L)
        var drx = (tr - baseTotalRx).coerceAtLeast(0)
        var dtx = (tt - baseTotalTx).coerceAtLeast(0)
        if (isVpnActive()) { drx /= 2; dtx /= 2 }
        return Pair(drx, dtx)
    }

    private fun update() {
        val online = isOnline()
        if (online && !wasOnline) {
            wasOnline = true
            sessionStartEpoch = System.currentTimeMillis()
            sessionStartElapsed = SystemClock.elapsedRealtime()
            baseTotalRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0)
            baseTotalTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0)
            lastRx = 0L; lastTx = 0L; lastT = 0L
            useNsm = canUseNsm()
        }
        if (!online) {
            if (wasOnline) {
                wasOnline = false
                if (isFg) {
                    stopForeground(Service.STOP_FOREGROUND_REMOVE)
                    isFg = false
                    fgFailed = false
                }
                nm.cancel(ID)
            }
            return
        }

        val now = SystemClock.elapsedRealtime()
        val (rx, tx) = querySession()

        if (lastT == 0L) {
            lastRx = rx; lastTx = tx; lastT = now
            show("↓ 0 B/s   ↑ 0 B/s", "Session: 0 B · 0:00:00", "0|B")
            return
        }

        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        val dRx = if (rx >= lastRx) rx - lastRx else rx
        val dTx = if (tx >= lastTx) tx - lastTx else tx
        lastRx = rx; lastTx = tx; lastT = now

        val down = (dRx / dt).toLong().coerceAtLeast(0)
        val up = (dTx / dt).toLong().coerceAtLeast(0)
        val session = rx + tx

        show(
            "↓ ${speed(down)}   ↑ ${speed(up)}",
            "Session: ${size(session)} · ${dur(now - sessionStartElapsed)}",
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
            } catch (_: Exception) { fgFailed = true }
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
