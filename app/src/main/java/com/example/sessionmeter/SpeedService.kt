package com.example.sessionmeter

import android.app.*
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.TrafficStats
import android.os.*

class SpeedService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager

    private var current: Network? = null
    private var sessionStart = 0L
    private var baseMobRx = 0L; private var baseMobTx = 0L
    private var baseTotRx = 0L; private var baseTotTx = 0L
    private var lastRx = 0L; private var lastTx = 0L; private var lastT = 0L

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            // نشست جدید فقط وقتی شروع می‌شود که قبلاً هیچ اتصالی نبوده
            if (current == null) resetSession()
            current = network
        }
        override fun onLost(network: Network) {
            if (network == current) current = null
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
        current = cm.activeNetwork
        resetSession()
        val n = build("...", "...", "...", "")
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ID, n)
        cm.registerDefaultNetworkCallback(callback)
        handler.post(tick)
    }

    override fun onStartCommand(i: android.content.Intent?, f: Int, id: Int) = START_STICKY
    override fun onBind(i: android.content.Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        runCatching { cm.unregisterNetworkCallback(callback) }
        super.onDestroy()
    }

    private fun resetSession() {
        baseMobRx = TrafficStats.getMobileRxBytes(); baseMobTx = TrafficStats.getMobileTxBytes()
        baseTotRx = TrafficStats.getTotalRxBytes(); baseTotTx = TrafficStats.getTotalTxBytes()
        lastRx = baseTotRx; lastTx = baseTotTx
        lastT = SystemClock.elapsedRealtime()
        sessionStart = lastT
    }

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        val tr = TrafficStats.getTotalRxBytes(); val tt = TrafficStats.getTotalTxBytes()
        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        val down = ((tr - lastRx) / dt).toLong().coerceAtLeast(0)
        val up = ((tt - lastTx) / dt).toLong().coerceAtLeast(0)
        lastRx = tr; lastTx = tt; lastT = now

        val mobRx = (TrafficStats.getMobileRxBytes() - baseMobRx).coerceAtLeast(0)
        val mobTx = (TrafficStats.getMobileTxBytes() - baseMobTx).coerceAtLeast(0)
        val wifiRx = ((tr - baseTotRx) - mobRx).coerceAtLeast(0)
        val wifiTx = ((tt - baseTotTx) - mobTx).coerceAtLeast(0)

        val title: String
        val text: String
        val big: String
        if (current == null) {
            title = "Disconnected"; text = "Waiting for connection"; big = text
        } else {
            title = "↓ ${speed(down)}   ↑ ${speed(up)}"
            text = "Session ${dur(now - sessionStart)}: ↓${size(mobRx + wifiRx)} ↑${size(mobTx + wifiTx)}"
            big = "$text\nMobile: ↓${size(mobRx)} ↑${size(mobTx)}\nWi-Fi: ↓${size(wifiRx)} ↑${size(wifiTx)}"
        }
        nm.notify(ID, build(title, text, big, if (current == null) "" else iconText(down)))
    }

    private fun build(title: String, text: String, big: String, icon: String): Notification {
        val parts = if (icon.isEmpty()) listOf("--", "") else icon.split("|")
        return Notification.Builder(this, CH)
            .setSmallIcon(iconOf(parts[0], parts[1]))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(big))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .build()
    }

    // متن آیکن نوار وضعیت: عدد سرعت + واحد
    private fun iconText(bps: Long): String = when {
        bps >= 1_000_000 -> "%.1f|MB".format(bps / 1_000_000.0)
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
        b >= 1L shl 30 -> "%.2f GB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        b >= 1L shl 10 -> "%.0f KB".format(b / 1024.0)
        else -> "$b B"
    }
    private fun dur(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60)
    }

    companion object { const val CH = "session_meter"; const val ID = 1 }
}
