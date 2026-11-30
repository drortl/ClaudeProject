package com.dror.wifianalyzer

import android.net.wifi.ScanResult
import android.os.Build
import androidx.core.graphics.ColorUtils
import kotlin.math.log10
import kotlin.math.pow

enum class Band(val label: String) {
    GHZ_2_4("2.4 GHz"),
    GHZ_5("5 GHz"),
    GHZ_6("6 GHz"),
}

/** One access point (BSSID) from a scan. Frequencies in MHz, level in dBm. */
data class WifiNet(
    val ssid: String,
    val bssid: String,
    val level: Int,
    val primaryFreq: Int,
    /** Center of the whole (possibly bonded) channel. */
    val centerFreq: Int,
    val widthMhz: Int,
    val band: Band,
    val primaryChannel: Int,
    val security: String,
    val standard: String,
) {
    val lowFreq: Int get() = centerFreq - widthMhz / 2
    val highFreq: Int get() = centerFreq + widthMhz / 2
    val displayName: String get() = ssid.ifEmpty { "(hidden)" }
}

object WifiMath {
    fun bandOf(freq: Int): Band? = when (freq) {
        in 2400..2500 -> Band.GHZ_2_4
        in 4900..5899 -> Band.GHZ_5
        in 5925..7125 -> Band.GHZ_6
        else -> null
    }

    fun channelOf(freq: Int): Int = when {
        freq == 2484 -> 14
        freq in 2400..2483 -> (freq - 2407) / 5
        freq in 4900..5899 -> (freq - 5000) / 5
        freq == 5935 -> 2
        freq in 5950..7125 -> (freq - 5950) / 5
        else -> 0
    }

    fun freqOf(band: Band, channel: Int): Int = when (band) {
        Band.GHZ_2_4 -> if (channel == 14) 2484 else 2407 + 5 * channel
        Band.GHZ_5 -> 5000 + 5 * channel
        Band.GHZ_6 -> if (channel == 2) 5935 else 5950 + 5 * channel
    }

    fun dbmToMw(dbm: Double): Double = 10.0.pow(dbm / 10.0)
    fun mwToDbm(mw: Double): Double = 10.0 * log10(mw)

    fun securityOf(caps: String): String = when {
        caps.contains("SAE") && caps.contains("PSK") -> "WPA2/WPA3"
        caps.contains("SAE") -> "WPA3"
        caps.contains("EAP") -> "Enterprise"
        caps.contains("PSK") -> "WPA2"
        caps.contains("OWE") -> "OWE"
        caps.contains("WEP") -> "WEP"
        else -> "Open"
    }

    @Suppress("DEPRECATION")
    fun toNet(sr: ScanResult): WifiNet? {
        val freq = sr.frequency
        val band = bandOf(freq) ?: return null
        val width = when (sr.channelWidth) {
            1 -> 40
            2 -> 80
            3 -> 160
            4 -> 80 // 80+80: show the primary 80 MHz segment
            5 -> 320
            else -> 20
        }
        val center = if (width > 20 && sr.centerFreq0 > 0) sr.centerFreq0 else freq
        val standard = if (Build.VERSION.SDK_INT >= 30) {
            when (sr.wifiStandard) {
                4 -> "Wi-Fi 4"
                5 -> "Wi-Fi 5"
                6 -> if (band == Band.GHZ_6) "Wi-Fi 6E" else "Wi-Fi 6"
                8 -> "Wi-Fi 7"
                else -> ""
            }
        } else {
            ""
        }
        return WifiNet(
            ssid = sr.SSID ?: "",
            bssid = sr.BSSID ?: "",
            level = sr.level,
            primaryFreq = freq,
            centerFreq = center,
            widthMhz = width,
            band = band,
            primaryChannel = channelOf(freq),
            security = securityOf(sr.capabilities ?: ""),
            standard = standard,
        )
    }
}

/** Green (strong) to red (weak) scale used by the heat map and the lists. */
object SignalColors {
    private val stops = arrayOf(
        -45.0 to 0xFF1B5E20.toInt(),
        -55.0 to 0xFF43A047.toInt(),
        -65.0 to 0xFFC0CA33.toInt(),
        -70.0 to 0xFFFDD835.toInt(),
        -75.0 to 0xFFFB8C00.toInt(),
        -85.0 to 0xFFE53935.toInt(),
    )

    fun color(dbm: Double): Int {
        if (dbm >= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val (d1, c1) = stops[i - 1]
            val (d2, c2) = stops[i]
            if (dbm >= d2) {
                val t = ((d1 - dbm) / (d1 - d2)).toFloat()
                return ColorUtils.blendARGB(c1, c2, t)
            }
        }
        return stops.last().second
    }

    fun quality(dbm: Double): String = when {
        dbm >= -55 -> "excellent"
        dbm >= -65 -> "good"
        dbm >= -72 -> "fair"
        dbm >= -80 -> "weak"
        else -> "very weak"
    }
}
