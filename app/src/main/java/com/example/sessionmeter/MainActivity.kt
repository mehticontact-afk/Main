package com.example.sessionmeter

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.usage.NetworkStatsManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Locale

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tvToday: TextView
    private lateinit var tv7: TextView
    private lateinit var tv30: TextView
    private lateinit var tvNote: TextView
    private lateinit var btnUsage: Button

    private val refresher = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 5000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val svc = Intent(this, SpeedService::class.java)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(48, 96, 48, 48)
        }

        root.addView(TextView(this).apply {
            text = "Session Meter"
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 48)
        })

        tvToday = valueView(); tv7 = valueView(); tv30 = valueView()
        root.addView(row("امروز", tvToday))
        root.addView(row("۷ روز اخیر", tv7))
        root.addView(row("۳۰ روز اخیر", tv30))

        tvNote = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 24) }
        root.addView(tvNote)

        btnUsage = Button(this).apply {
            text = "فعال کردن Usage access"
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                }
            }
        }
        root.addView(btnUsage)

        root.addView(Button(this).apply {
            text = "Start"
            setOnClickListener { startForegroundService(svc) }
        })
        root.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { stopService(svc) }
        })
        root.addView(Button(this).apply {
            text = "تنظیم باتری (Unrestricted)"
            setOnClickListener {
                try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                catch (e: Exception) { }
            }
        })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); handler.post(refresher) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(refresher) }

    private fun valueView() = TextView(this).apply { textSize = 18f; text = "—" }

    private fun row(label: String, value: TextView): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, 16, 0, 16)
        addView(
            TextView(this@MainActivity).apply { text = label; textSize = 18f },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(value)
    }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow("android:get_usage_stats", Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun refresh() {
        val ok = hasUsageAccess()
        btnUsage.visibility = if (ok) View.GONE else View.VISIBLE
        if (!ok) {
            tvNote.text = "برای نمایش مصرف روزانه/هفتگی/ماهانه، Usage access رو برای برنامه فعال کن."
            return
        }
        tvNote.text = ""
        Thread {
            val now = System.currentTimeMillis()
            val d = total(startOfDay(0), now)
            val w = total(startOfDay(6), now)
            val m = total(startOfDay(29), now)
            runOnUiThread {
                tvToday.text = size(d); tv7.text = size(w); tv30.text = size(m)
            }
        }.start()
    }

    private fun startOfDay(daysBack: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, -daysBack)
    }.timeInMillis

    @Suppress("DEPRECATION")
    private fun total(start: Long, end: Long): Long {
        val nsm = getSystemService(NetworkStatsManager::class.java)
        var sum = 0L
        for (type in intArrayOf(ConnectivityManager.TYPE_WIFI, ConnectivityManager.TYPE_MOBILE)) {
            try {
                val b = nsm.querySummaryForDevice(type, null, start, end)
                sum += b.rxBytes + b.txBytes
            } catch (e: Exception) { }
        }
        return sum
    }

    private fun size(b: Long): String = when {
        b >= 1L shl 30 -> String.format(Locale.US, "%.2f GB", b / 1073741824.0)
        b >= 1L shl 20 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1L shl 10 -> String.format(Locale.US, "%.0f KB", b / 1024.0)
        else -> "$b B"
    }
}
