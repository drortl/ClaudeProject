package com.dror.wifianalyzer

import android.os.Handler
import android.os.Looper

/**
 * Takes one heat-map reading of the user's network at the current spot.
 *
 * Connected to that network: samples the link RSSI every 0.5 s for 5 s (not limited
 * by Android's scan throttling, and it is the signal the phone actually uses).
 * Not connected: averages up to 3 scans (up to 20 s).
 */
class Measurer(private val scanner: WifiScanner) {

    data class Result(
        val avg: Double, val min: Int, val max: Int, val samples: Int,
        val method: String, val bssid: String, val freq: Int,
    )

    private val handler = Handler(Looper.getMainLooper())
    private var cleanup: (() -> Unit)? = null

    var running = false
        private set

    /** onDone(result, errorMessage, notFound) */
    fun measure(
        ssid: String,
        onProgress: (String) -> Unit,
        onDone: (Result?, String?, Boolean) -> Unit,
    ) {
        if (running) return
        running = true
        val link = scanner.currentLink()
        if (link != null && link.ssid == ssid) sampleLink(ssid, onProgress, onDone)
        else sampleScans(ssid, onProgress, onDone)
    }

    fun cancel() {
        cleanup?.invoke()
        cleanup = null
        running = false
    }

    private fun finish(onDone: (Result?, String?, Boolean) -> Unit, r: Result?, err: String?, notFound: Boolean) {
        cleanup?.invoke()
        cleanup = null
        running = false
        onDone(r, err, notFound)
    }

    private fun sampleLink(ssid: String, onProgress: (String) -> Unit, onDone: (Result?, String?, Boolean) -> Unit) {
        val total = 10
        val samples = ArrayList<Int>()
        var bssid = ""
        var freq = 0
        var ticks = 0
        val step = object : Runnable {
            override fun run() {
                val l = scanner.currentLink()
                if (l != null && l.ssid == ssid) {
                    samples += l.rssi
                    bssid = l.bssid
                    freq = l.freq
                }
                ticks++
                onProgress("Measuring… hold still ($ticks/$total)")
                if (ticks < total) {
                    handler.postDelayed(this, 500)
                } else if (samples.isEmpty()) {
                    finish(onDone, null, "Lost the connection to \"$ssid\" while measuring. Try again.", false)
                } else {
                    finish(onDone, Result(samples.average(), samples.min(), samples.max(), samples.size, "connected", bssid, freq), null, false)
                }
            }
        }
        cleanup = { handler.removeCallbacks(step) }
        handler.post(step)
    }

    private fun sampleScans(ssid: String, onProgress: (String) -> Unit, onDone: (Result?, String?, Boolean) -> Unit) {
        val wanted = 3
        val samples = ArrayList<Int>()
        var bssid = ""
        var freq = 0
        var scans = 0
        lateinit var listener: (Boolean) -> Unit
        val timeout = Runnable { done(ssid, samples, scans, bssid, freq, onDone) }

        listener = { fresh ->
            if (fresh && running) {
                scans++
                scanner.networks.filter { it.ssid == ssid }.maxByOrNull { it.level }?.let {
                    samples += it.level
                    bssid = it.bssid
                    freq = it.primaryFreq
                }
                onProgress("Scanning… ($scans/$wanted)")
                if (scans >= wanted) done(ssid, samples, scans, bssid, freq, onDone)
                else handler.postDelayed({ if (running) scanner.requestScan() }, 300)
            }
        }
        cleanup = {
            scanner.removeListener(listener)
            handler.removeCallbacks(timeout)
        }
        scanner.addListener(listener)
        handler.postDelayed(timeout, 20_000)
        onProgress("Scanning…")
        if (!scanner.requestScan()) {
            // Throttled: use the system's cached results if they are recent.
            if (System.currentTimeMillis() - scanner.resultsTimeMs < 30_000) {
                scanner.networks.filter { it.ssid == ssid }.maxByOrNull { it.level }?.let {
                    samples += it.level
                    bssid = it.bssid
                    freq = it.primaryFreq
                }
                scans++
            }
            onProgress("Android limited the scan. Waiting for results…")
        }
    }

    private fun done(
        ssid: String, samples: List<Int>, scans: Int, bssid: String, freq: Int,
        onDone: (Result?, String?, Boolean) -> Unit,
    ) {
        if (!running) return
        when {
            samples.isNotEmpty() ->
                finish(onDone, Result(samples.average(), samples.min(), samples.max(), samples.size, "scan", bssid, freq), null, false)
            scans > 0 -> finish(onDone, null, null, true)
            else -> finish(
                onDone, null,
                "Android did not allow a Wi-Fi scan right now. Connect the phone to \"$ssid\" " +
                    "(then readings are instant), or turn off \"Wi-Fi scan throttling\" in Developer options.",
                false,
            )
        }
    }
}
