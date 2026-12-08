package com.example.sessionmeter

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.*
import java.io.File
import java.util.Locale

class SpeedService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager

    private var isFg = false
    private var fgFailed = false

    private var wasOnline = false
    private var sessionStart = 0L
    private var sessionBytes = 0L
    private var lastPhysRx = 0L
    private var lastPhysTx = 0L
    private var lastT = 0L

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
        handler.postDelayed(tick, 1000)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (!isFg) show("Session Meter", "Starting…", "")
        return START_STICKY
    }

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

    // فقط رابط‌های فیزیکی: فایل device زیر /sys/class/net وجود دارد
    // lo و tun0 و ppp0 و tap0 این فایل را ندارند
    private fun physicalInterfaces(): List<String> {
        val dir = File("/sys/class/net")
        val files = dir.listFiles() ?: return emptyList()
        return files.map { it.name }.filter { name ->
            name != "lo" && File("/sys/class/net/$name/device").exists()
        }
    }

    private fun readIface(name: String, file: String): Long? = try {
        File("/sys/class/net/$name/statistics/$file").readText().trim().toLong()
    } catch (_: Exception) { null }

    private fun readPhysCounters(): Pair<Long, Long> {
        var rx = 0L
        var tx = 0L
        for (name in physicalInterfaces()) {
            rx += readIface(name, "rx_bytes") ?: 0L
            tx += readIface(name, "tx_bytes") ?: 0L
        }
        return Pair(rx, tx)
    }

    private fun update() {
        val online = isOnline()
        if (online && !wasOnline) {
            wasOnline = true
            sessionStart = SystemClock.elapsedRealtime()
            sessionBytes = 0L
            lastPhysRx = 0L
            lastPhysTx = 0L
            lastT = 0L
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
        val (physRx, physTx) = readPhysCounters()
        if (lastT == 0L) {
            lastPhysRx = physRx
            lastPhysTx = physTx
            lastT = now
            show("↓ 0 B/s   ↑ 0 B/s", "Session: 0 B · 0:00:00", "0|B")
            return
        }

        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        // اگر شمارنده ریست شد (مثلاً ری‌استارت درایور)، از صفر بشمار
        val dRx = if (physRx >= lastPhysRx) physRx - lastPhysRx else physRx
        val dTx = if (physTx >= lastPhysTx) physTx - lastPhysTx else physTx
        lastPhysRx = physRx
        lastPhysTx = physTx
        lastT = now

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
            } catch (_: Exception) {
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
