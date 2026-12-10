package com.example.sessionmeter

import android.app.*
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.Icon
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.*
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import java.util.Locale
import java.util.TimeZone

class SpeedService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var nm: NotificationManager
    private lateinit var cm: ConnectivityManager
    private lateinit var prefs: SharedPreferences

    // فقط شبکه‌های واقعی (بدون VPN) که اینترنت دارن
    private val nets = HashSet<Network>()
    private var isFg = false
    private var fgFailed = false

    private var sessionStart = 0L
    private var sessionBytes = 0L
    private var lastT = 0L
    // [mobileRx, mobileTx, totalRx, totalTx]
    private var lastC = LongArray(4)

    // مصرف روزانه
    private var dayKey = 0L
    private var todayWifi = 0L
    private var todayMob = 0L
    private var ticks = 0

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = nets.isEmpty()
            nets.add(network)
            if (wasOffline) goOnline()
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
        prefs = getSharedPreferences("usage", MODE_PRIVATE)
        pruneOld()
        loadToday()
        if (AutoStart.isEnabled(this)) AutoStart.registerNetworkTrigger(this)
        // کانال قدیمی عدد ۱ روی آیکون نشون می‌داد
        runCatching { nm.deleteNotificationChannel("session_meter") }
        nm.createNotificationChannel(
            NotificationChannel(CH, "Session meter", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(req, callback, handler)
    }

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        if (!isFg) {
            show("Session Meter", "Starting...", "", "")
            handler.postDelayed({ if (nets.isEmpty()) goOffline() }, 1500)
        }
        return START_STICKY
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        runCatching { cm.unregisterNetworkCallback(callback) }
        saveToday()
        nm.cancel(ID)
        super.onDestroy()
    }

    // ---------- مصرف روزانه ----------
    private fun currentDay(): Long {
        val now = System.currentTimeMillis()
        return (now + TimeZone.getDefault().getOffset(now)) / 86_400_000L
    }

    private fun loadToday() {
        dayKey = currentDay()
        todayWifi = prefs.getLong("w_$dayKey", 0L)
        todayMob = prefs.getLong("m_$dayKey", 0L)
        publishLive()
    }

    // مقدار زنده برای صفحه‌ی برنامه (بدون تأخیر ذخیره روی دیسک)
    private fun publishLive() {
        liveDay = dayKey
        liveWifi = todayWifi
        liveMob = todayMob
    }

    private fun saveToday() {
        prefs.edit()
            .putLong("w_$dayKey", todayWifi)
            .putLong("m_$dayKey", todayMob)
            .apply()
    }

    private fun todayTotal() = todayWifi + todayMob

    private fun pruneOld() {
        val cut = currentDay() - 45
        val e = prefs.edit()
        for (k in prefs.all.keys) {
            if (k.length > 2 && k[1] == '_') {
                if (k[0] == 'd') { e.remove(k); continue }   // کلیدهای نسخه‌ی قبلی
                val d = k.substring(2).toLongOrNull() ?: continue
                if (d < cut) e.remove(k)
            }
        }
        e.apply()
    }

    // ---------- شروع / پایان نشست ----------
    private fun goOnline() {
        sessionStart = SystemClock.elapsedRealtime()
        sessionBytes = 0L
        lastT = sessionStart
        lastC = readNow()
        loadToday()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 1000)
        show(
            "↓ 0 KB/s   ↑ 0 KB/s",
            "Session: 0 B · Today: ${size(todayTotal())}",
            "0|KB",
            "Session: 0 B · 0:00:00\nToday: ${size(todayTotal())}"
        )
    }

    private fun goOffline() {
        handler.removeCallbacks(tick)
        saveToday()
        if (isFg) {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
            isFg = false
        }
        fgFailed = false
        nm.cancel(ID)
    }

    private fun isVpnOn(): Boolean =
        cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true

    private fun readNow() = longArrayOf(
        TrafficStats.getMobileRxBytes().coerceAtLeast(0),
        TrafficStats.getMobileTxBytes().coerceAtLeast(0),
        TrafficStats.getTotalRxBytes().coerceAtLeast(0),
        TrafficStats.getTotalTxBytes().coerceAtLeast(0)
    )

    // اگه شمارنده صفر یا کم شده باشه، اون لحظه حساب نمی‌شه
    private fun diff(now: Long, before: Long): Long = if (before > 0 && now >= before) now - before else 0L

    private fun update() {
        val now = SystemClock.elapsedRealtime()
        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        lastT = now

        val c = readNow()
        val p = lastC
        lastC = c
        val dMobRx = diff(c[0], p[0]); val dMobTx = diff(c[1], p[1])
        val dTotRx = diff(c[2], p[2]); val dTotTx = diff(c[3], p[3])

        var cellular = false
        var wifi = false
        for (n in nets) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cellular = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) wifi = true
        }
        val vpn = isVpnOn()

        var dRx = 0L; var dTx = 0L
        var mobBytes = 0L; var wifiBytes = 0L
        // سیم‌کارت: شمارنده‌ی موبایل خود سیستم (دقیق)
        if (cellular) { dRx += dMobRx; dTx += dMobTx; mobBytes = dMobRx + dMobTx }
        // وای‌فای: کل منهای موبایل؛ با VPN روی این گوشی حدود ۴ برابر شمرده می‌شه
        if (wifi || !cellular) {
            var r = (dTotRx - dMobRx).coerceAtLeast(0)
            var t = (dTotTx - dMobTx).coerceAtLeast(0)
            if (vpn) { r /= 4; t /= 4 }
            dRx += r; dTx += t
            wifiBytes = r + t
        }
        val delta = dRx + dTx
        sessionBytes += delta

        // روزانه (با عوض شدن روز، خودکار از صفر شروع می‌شه)
        val dk = currentDay()
        if (dk != dayKey) { saveToday(); loadToday() }
        todayMob += mobBytes
        todayWifi += wifiBytes
        publishLive()
        ticks++
        if (ticks % 5 == 0) saveToday()

        val down = (dRx / dt).toLong()
        val up = (dTx / dt).toLong()
        val mode = if (wifi && cellular) "wifi+mobile" else if (cellular) "mobile" else if (wifi) "wifi" else "other"
        show(
            "↓ ${speed(down)}   ↑ ${speed(up)}",
            "Session: ${size(sessionBytes)} · Today: ${size(todayTotal())}",
            iconText(down),
            "Session: ${size(sessionBytes)} · ${dur(now - sessionStart)}\nToday: ${size(todayTotal())}\nmode=$mode vpn=$vpn"
        )
    }

    private fun show(title: String, text: String, icon: String, big: String) {
        val n = build(title, text, icon, big)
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

    private fun build(title: String, text: String, icon: String, big: String): Notification {
        val parts = if (icon.isEmpty()) listOf("--", "") else icon.split("|")
        val b = Notification.Builder(this, CH)
            .setSmallIcon(iconOf(parts[0], parts[1]))
            .setContentTitle(bold(title))
            .setContentText(bold(text))
            .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        if (big.isNotEmpty()) b.setStyle(Notification.BigTextStyle().bigText(bold(big)))
        return b.build()
    }

    private fun bold(t: String): CharSequence {
        if (t.isEmpty()) return t
        val sp = SpannableString(t)
        sp.setSpan(StyleSpan(Typeface.BOLD), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sp
    }

    private fun iconText(bps: Long): String = when {
        bps >= 1_000_000 -> String.format(Locale.US, "%.1f|MB", bps / 1_000_000.0)
        else -> "${bps / 1000}|KB"
    }

    private fun iconOf(num: String, unit: String): Icon {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            isFakeBoldText = true
        }
        // عدد سرعت: بزرگ و بولد؛ اگه جا نشد خودش جمع می‌شه
        p.textSize = 66f
        val width = p.measureText(num)
        if (width > 94f) p.textScaleX = 94f / width
        c.drawText(num, 48f, 50f, p)
        // واحد (KB / MB): بولد ملایم‌تر از عدد، وسط و پایین
        p.textScaleX = 1f
        p.isFakeBoldText = false
        p.textSize = 44f
        c.drawText(unit, 48f, 95f, p)
        // نقطه‌ی روشن بودن VPN
        if (isVpnOn()) c.drawCircle(87f, 83f, 8f, p)
        return Icon.createWithBitmap(bmp)
    }

    // سرعت از KB شروع می‌شه
    private fun speed(b: Long): String =
        if (b >= 1L shl 20) "${size(b)}/s"
        else String.format(Locale.US, "%.0f KB/s", b / 1024.0)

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

    companion object {
        const val CH = "session_meter_v2"
        const val ID = 1
        @Volatile var liveDay = -1L
        @Volatile var liveWifi = 0L
        @Volatile var liveMob = 0L
    }
}
