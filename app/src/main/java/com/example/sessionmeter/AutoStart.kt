package com.example.sessionmeter

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network

object AutoStart {
    private const val PREFS = "autostart"
    private const val KEY = "enabled"
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun isEnabled(c: Context): Boolean =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun setEnabled(c: Context, enabled: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY, enabled).apply()
    }

    fun startService(c: Context) {
        try {
            c.applicationContext.startForegroundService(
                Intent(c.applicationContext, SpeedService::class.java)
            )
        } catch (e: Exception) {
            // اندروید ۱۲+ ممکن است شروع از پس‌زمینه را رد کند
        }
    }

    @Synchronized
    fun registerNetworkTrigger(c: Context) {
        if (callback != null) return
        val app = c.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (isEnabled(app)) startService(app)
            }
        }
        try {
            cm.registerDefaultNetworkCallback(cb)
            callback = cb
        } catch (e: Exception) {
        }
    }

    @Synchronized
    fun unregisterNetworkTrigger(c: Context) {
        val cb = callback ?: return
        val cm = c.applicationContext.getSystemService(ConnectivityManager::class.java)
        try { cm?.unregisterNetworkCallback(cb) } catch (e: Exception) { }
        callback = null
    }
}
