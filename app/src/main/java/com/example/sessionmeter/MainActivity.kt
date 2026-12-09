package com.example.sessionmeter

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.NetworkStatsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class MainActivity : Activity() {
    private val BG = 0xFF0E1621.toInt()
    private val CARD = 0xFF1A2230.toInt()
    private val ACCENT = 0xFF3DA5F5.toInt()
    private val WHITE = 0xFFFFFFFF.toInt()
    private val GRAY = 0xFF9AA4B2.toInt()
    private val DAYS = 30
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tv7: TextView
    private lateinit var tv30: TextView
    private lateinit var tvMonth: TextView
    private val dayTotals = ArrayList<TextView>()
    private val dayDetails = ArrayList<TextView>()
    private lateinit var usageBox: LinearLayout

    // آمار سیستم اندروید (روز ۰ = امروز) برای روزهایی که سرویس خاموش بوده
    @Volatile private var sysW = LongArray(31)
    @Volatile private var sysM = LongArray(31)

    private val refresher = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    private val sysRunner = object : Runnable {
        override fun run() {
            if (hasUsageAccess()) Thread { loadSystem() }.start()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = BG

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val svc = Intent(this, SpeedService::class.java)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(24), dp(16), dp(24))
        }

        // عنوان
        content.addView(TextView(this).apply {
            text = "ITM"
            textSize = 32f
            setTextColor(WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }, lp(MATCH, WRAP))

        // دکمه‌های Start / Stop
        val ctrl = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ctrl.addView(btn("Start", ACCENT) {
            AutoStart.setEnabled(this, true)
            AutoStart.registerNetworkTrigger(this)
            AutoStart.startService(this)
        }, lp(0, dp(48), 1f, 0, dp(8)))
        ctrl.addView(btn("Stop", CARD) {
            AutoStart.setEnabled(this, false)
            AutoStart.unregisterNetworkTrigger(this)
            stopService(svc)
        }, lp(0, dp(48), 1f))
        content.addView(ctrl, lp(MATCH, WRAP, 0f, dp(16)))

        // دعوت به فعال کردن Usage access (فقط وقتی فعال نیست دیده می‌شه)
        usageBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = round(CARD, 18)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        usageBox.addView(TextView(this).apply {
            text = "Enable Usage access to include data used before install and while the service was off."
            textSize = 13f; setTextColor(GRAY)
        }, lp(MATCH, WRAP))
        usageBox.addView(btn("Enable Usage access", ACCENT) {
            try {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }, lp(MATCH, dp(44), 0f, dp(10)))
        content.addView(usageBox, lp(MATCH, WRAP, 0f, dp(12)))

        // کارت‌های خلاصه
        tv7 = bigValue(); tv30 = bigValue(); tvMonth = bigValue()
        val sum = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sum.addView(summaryCard("Last 7 Days", tv7), lp(0, WRAP, 1f, 0, dp(8)))
        sum.addView(summaryCard("Last 30 Days", tv30), lp(0, WRAP, 1f, 0, dp(8)))
        sum.addView(summaryCard("This Month", tvMonth), lp(0, WRAP, 1f))
        content.addView(sum, lp(MATCH, WRAP, 0f, dp(20)))

        // عنوان بخش
        content.addView(TextView(this).apply {
            text = "Daily Usage History"
            textSize = 20f
            setTextColor(WHITE)
            typeface = Typeface.DEFAULT_BOLD
        }, lp(MATCH, WRAP, 0f, dp(28)))

        // کارت هر روز
        val fmtDate = SimpleDateFormat("MMMM dd, yyyy", Locale.US)
        val fmtDay = SimpleDateFormat("EEEE", Locale.US)
        for (i in 0 until DAYS) {
            val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -i) }
            val title = if (i == 0) "Today" else fmtDate.format(cal.time)
            val weekday = fmtDay.format(cal.time)

            val tTitle = TextView(this).apply {
                text = title; textSize = 17f; setTextColor(WHITE); typeface = Typeface.DEFAULT_BOLD
            }
            val tTotal = TextView(this).apply {
                textSize = 18f; setTextColor(ACCENT); typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.END; text = "0 B"
            }
            val tWeek = TextView(this).apply { text = weekday; textSize = 14f; setTextColor(GRAY) }
            val tDetail = TextView(this).apply {
                textSize = 12f; setTextColor(GRAY); gravity = Gravity.END; text = "Wi-Fi 0 B   Mobile 0 B"
            }
            dayTotals.add(tTotal)
            dayDetails.add(tDetail)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = round(CARD, 18)
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }
            card.addView(pair(tTitle, tTotal), lp(MATCH, WRAP))
            card.addView(pair(tWeek, tDetail), lp(MATCH, WRAP, 0f, dp(4)))
            content.addView(card, lp(MATCH, WRAP, 0f, dp(10)))
        }

        // پایین صفحه
        content.addView(TextView(this).apply {
            text = "Live usage is counted while the service is running (Start)."
            textSize = 12f; setTextColor(GRAY)
        }, lp(MATCH, WRAP, 0f, dp(20)))
        content.addView(btn("Battery settings (Unrestricted)", CARD) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (e: Exception) { }
        }, lp(MATCH, dp(48), 0f, dp(12)))

        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(content)
        })

        // با باز شدن برنامه، اگه Stop نزده باشی سرویس خودکار روشن می‌شه
        if (AutoStart.isEnabled(this)) {
            AutoStart.registerNetworkTrigger(this)
            AutoStart.startService(this)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
        handler.post(sysRunner)
    }
    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refresher)
        handler.removeCallbacks(sysRunner)
    }

    // ---------- داده ----------
    private fun currentDay(): Long {
        val now = System.currentTimeMillis()
        return (now + TimeZone.getDefault().getOffset(now)) / 86_400_000L
    }

    private fun refresh() {
        usageBox.visibility = if (hasUsageAccess()) View.GONE else View.VISIBLE
        val p = getSharedPreferences("usage", MODE_PRIVATE)
        val today = currentDay()
        val dom = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        val sw = sysW; val sm2 = sysM
        var s7 = 0L; var s30 = 0L; var sm = 0L
        for (i in 0 until 31) {
            var w = p.getLong("w_${today - i}", 0L)
            var m = p.getLong("m_${today - i}", 0L)
            // امروز: مقدار زنده‌ی سرویس (بدون تأخیر)
            if (i == 0 && SpeedService.liveDay == today) {
                w = maxOf(w, SpeedService.liveWifi)
                m = maxOf(m, SpeedService.liveMob)
            }
            // آمار سیستم، برای وقتی که سرویس روشن نبوده
            w = maxOf(w, sw[i])
            m = maxOf(m, sm2[i])
            val t = w + m
            if (i < 7) s7 += t
            if (i < 30) s30 += t
            if (i < dom) sm += t
            if (i < DAYS) {
                dayTotals[i].text = size(t)
                dayDetails[i].text = "Wi-Fi ${size(w)}   Mobile ${size(m)}"
            }
        }
        tv7.text = styled(s7)
        tv30.text = styled(s30)
        tvMonth.text = styled(sm)
    }

    // ---------- آمار سیستم (Usage access) ----------
    @Suppress("DEPRECATION")
    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(AppOpsManager::class.java)
        val mode = ops.checkOpNoThrow("android:get_usage_stats", Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun loadSystem() {
        val nsm = getSystemService(NetworkStatsManager::class.java) ?: return
        val w = LongArray(31)
        val m = LongArray(31)
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        var end = System.currentTimeMillis()
        for (i in 0 until 31) {
            val start = cal.timeInMillis
            w[i] = sysBytes(nsm, ConnectivityManager.TYPE_WIFI, start, end)
            m[i] = sysBytes(nsm, ConnectivityManager.TYPE_MOBILE, start, end)
            end = start
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        sysW = w
        sysM = m
    }

    @Suppress("DEPRECATION")
    private fun sysBytes(nsm: NetworkStatsManager, type: Int, start: Long, end: Long): Long = try {
        val b = nsm.querySummaryForDevice(type, null, start, end)
        b.rxBytes + b.txBytes
    } catch (e: Exception) { 0L }

    // ---------- ابزار ظاهر ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0, end: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = top; marginEnd = end }

    private fun round(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(radiusDp).toFloat()
    }

    private fun btn(label: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setTextColor(WHITE)
        textSize = 16f
        background = round(color, 14)
        setOnClickListener { onClick() }
    }

    private fun pair(left: TextView, right: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(left, lp(0, WRAP, 1f))
        addView(right, lp(WRAP, WRAP))
    }

    private fun bigValue() = TextView(this).apply {
        textSize = 18f
        setTextColor(WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        text = "—"
    }

    private fun summaryCard(label: String, value: TextView) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        background = round(CARD, 18)
        setPadding(dp(8), dp(14), dp(8), dp(14))
        addView(TextView(this@MainActivity).apply {
            text = label; textSize = 13f; setTextColor(GRAY); gravity = Gravity.CENTER
        }, lp(MATCH, WRAP))
        addView(value, lp(MATCH, WRAP, 0f, dp(6)))
    }

    // ---------- فرمت اندازه ----------
    private fun styled(b: Long): SpannableStringBuilder {
        val (num, unit) = split(b)
        val sb = SpannableStringBuilder("$num $unit")
        val start = num.length + 1
        sb.setSpan(RelativeSizeSpan(0.65f), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(ACCENT), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private fun split(b: Long): Pair<String, String> = when {
        b >= 1L shl 30 -> Pair(String.format(Locale.US, "%.2f", b / 1073741824.0), "GB")
        b >= 1L shl 20 -> Pair(String.format(Locale.US, "%.1f", b / 1048576.0), "MB")
        b >= 1L shl 10 -> Pair(String.format(Locale.US, "%.0f", b / 1024.0), "KB")
        else -> Pair("$b", "B")
    }

    private fun size(b: Long): String {
        val (n, u) = split(b)
        return "$n $u"
    }
}
