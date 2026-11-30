package com.dror.wifianalyzer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Runs periodic Wi-Fi scans while the screen is open and hands the results to listeners.
 * Android limits apps to 4 scans per 2 minutes unless "Wi-Fi scan throttling" is turned
 * off in Developer options; refused scans fall back to the system's latest cached results.
 */
class WifiScanner(context: Context) {
    private val app = context.applicationContext
    val wifi: WifiManager? = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<(Boolean) -> Unit>()
    private var running = false

    var networks: List<WifiNet> = emptyList()
        private set

    /** Wall-clock time of the newest scan result, 0 when there are none. */
    var resultsTimeMs = 0L
        private set

    /** True when Android refused the last scan request. */
    var lastScanRefused = false
        private set

    var intervalMs = 10_000L

    data class Link(val ssid: String, val bssid: String, val rssi: Int, val freq: Int)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            read(i.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, true))
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            requestScan()
            handler.postDelayed(this, intervalMs)
        }
    }

    fun addListener(l: (Boolean) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (Boolean) -> Unit) {
        listeners.remove(l)
    }

    fun start() {
        if (running) return
        running = true
        ContextCompat.registerReceiver(
            app, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        read(false)
        handler.post(tick)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(tick)
        try {
            app.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    /** Asks Android for a new scan. Returns false if it was refused (throttled, Wi-Fi off). */
    @Suppress("DEPRECATION")
    fun requestScan(): Boolean {
        val ok = try {
            wifi?.startScan() == true
        } catch (_: SecurityException) {
            false
        }
        lastScanRefused = !ok
        if (!ok) read(false)
        return ok
    }

    private fun read(fresh: Boolean) {
        val raw: List<ScanResult> = try {
            wifi?.scanResults
        } catch (_: SecurityException) {
            null
        } ?: emptyList()
        networks = raw.mapNotNull { WifiMath.toNet(it) }.sortedByDescending { it.level }
        val newest = raw.maxOfOrNull { it.timestamp } ?: 0L // microseconds since boot
        resultsTimeMs = if (newest > 0) {
            System.currentTimeMillis() - (SystemClock.elapsedRealtime() - newest / 1000)
        } else {
            0L
        }
        listeners.toList().forEach { it(fresh) }
    }

    val throttled: Boolean
        get() = if (Build.VERSION.SDK_INT >= 30) {
            try {
                wifi?.isScanThrottleEnabled == true
            } catch (_: Exception) {
                false
            }
        } else {
            lastScanRefused
        }

    fun bandSupported(band: Band): Boolean = try {
        when (band) {
            Band.GHZ_2_4 -> true
            Band.GHZ_5 -> wifi?.is5GHzBandSupported == true
            Band.GHZ_6 -> Build.VERSION.SDK_INT >= 30 && wifi?.is6GHzBandSupported == true
        }
    } catch (_: Exception) {
        band != Band.GHZ_6
    }

    /** The network the phone is connected to right now. Its RSSI is not limited by scan throttling. */
    @Suppress("DEPRECATION")
    fun currentLink(): Link? {
        val info = try {
            wifi?.connectionInfo
        } catch (_: SecurityException) {
            null
        } ?: return null
        val bssid = info.bssid ?: return null
        if (bssid == "02:00:00:00:00:00" || info.rssi <= -127) return null
        var ssid = info.ssid ?: ""
        if (ssid == WifiManager.UNKNOWN_SSID) ssid = ""
        ssid = ssid.removeSurrounding("\"")
        return Link(ssid, bssid, info.rssi, info.frequency)
    }
}
