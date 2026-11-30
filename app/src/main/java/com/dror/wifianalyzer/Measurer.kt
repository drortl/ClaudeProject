package com.dror.wifianalyzer

import android.os.Handler
import android.os.Looper

/**
 * Takes one heat-map reading of the user's network at the current spot.
 *
 * Connected to one of the user's networks: samples the link RSSI every 0.5 s for 5 s (not limited
 * by Android's scan throttling, and it is the signal the phone actually uses).
 * Not connected: averages up to 3 scans (up to 20 s), taking the strongest of the user's networks.
 */
class Measurer(private val scanner: WifiScanner) {

    data class Result(
        val avg: Double, val min: Int, val max: Int, val samples: Int,
        val method: String, val bssid: String, val freq: Int, val ssid: String = "",
    )

    private val handler = Handler(Looper.getMainLooper())
    private var cleanup: (() -> Unit)? = null

    var running = false
        private set

    /** onDone(result, errorMessage, notFound) */
    fun measure(
        ssids: Set<String>,
        onProgress: (String) -> Unit,
        onDone: (Result?, String?, Boolean) -> Unit,
    ) {
        if (running) return
        running = true
        val link = scanner.currentLink()
        if (link != null && link.ssid in ssids) sampleLink(link.ssid, onProgress, onDone)
        else sampleScans(ssids, onProgress, onDone)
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
                    finish(onDone, Result(samples.average(), samples.min(), samples.max(), samples.size, "connected", bssid, freq, ssid), null, false)
                }
            }
        }
        cleanup = { handler.removeCallbacks(step) }
        handler.post(step)
    }

    private fun sampleScans(ssids: Set<String>, onProgress: (String) -> Unit, onDone: (Result?, String?, Boolean) -> Unit) {
        val wanted = 3
        val samples = ArrayList<Int>()
        var bssid = ""
        var freq = 0
        var scans = 0
        var ssid = ""
        lateinit var listener: (Boolean) -> Unit
        val timeout = Runnable { done(ssids, samples, scans, bssid, freq, ssid, onDone) }

        listener = { fresh ->
            if (fresh && running) {
                scans++
                scanner.networks.filter { it.ssid in ssids }.maxByOrNull { it.level }?.let {
                    samples += it.level
                    bssid = it.bssid
                    freq = it.primaryFreq
                    ssid = it.ssid
                }
                onProgress("Scanning… ($scans/$wanted)")
                if (scans >= wanted) done(ssids, samples, scans, bssid, freq, ssid, onDone)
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
                scanner.networks.filter { it.ssid in ssids }.maxByOrNull { it.level }?.let {
                    samples += it.level
                    bssid = it.bssid
                    freq = it.primaryFreq
                    ssid = it.ssid
                }
                scans++
            }
            onProgress("Android limited the scan. Waiting for results…")
        }
    }

    private fun done(
        ssids: Set<String>, samples: List<Int>, scans: Int, bssid: String, freq: Int, ssid: String,
        onDone: (Result?, String?, Boolean) -> Unit,
    ) {
        if (!running) return
        when {
            samples.isNotEmpty() ->
                finish(onDone, Result(samples.average(), samples.min(), samples.max(), samples.size, "scan", bssid, freq, ssid), null, false)
            scans > 0 -> finish(onDone, null, null, true)
            else -> finish(
                onDone, null,
                "Android did not allow a Wi-Fi scan right now. Connect the phone to one of your networks " +
                    "(then readings are instant), or turn off \"Wi-Fi scan throttling\" in Developer options.",
                false,
            )
        }
    }
}
