package com.dror.wifianalyzer

import android.text.TextUtils
import android.view.View
import android.widget.TextView
import androidx.core.text.HtmlCompat
import com.google.android.material.button.MaterialButtonToggleGroup

class ChannelsPage(private val act: MainActivity, root: View) {
    private val group: MaterialButtonToggleGroup = root.findViewById(R.id.bandGroup)
    private val graph: ChannelGraphView = root.findViewById(R.id.graph)
    private val adviceText: TextView = root.findViewById(R.id.adviceText)

    private var band: Band = Band.entries[act.prefs.band.coerceIn(0, 2)]

    init {
        group.check(idFor(band))
        group.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                band = when (id) {
                    R.id.band5 -> Band.GHZ_5
                    R.id.band6 -> Band.GHZ_6
                    else -> Band.GHZ_2_4
                }
                act.prefs.band = band.ordinal
                refresh()
            }
        }
    }

    private fun idFor(b: Band) = when (b) {
        Band.GHZ_2_4 -> R.id.band24
        Band.GHZ_5 -> R.id.band5
        Band.GHZ_6 -> R.id.band6
    }

    fun refresh() {
        val nets = act.scanner.networks
        val my = act.prefs.mySsids
        val us = act.prefs.usChannels
        val supported = act.scanner.bandSupported(band)
        val advice = ChannelAdvisor.advise(nets, my, band, us)
        val inBand = nets.count { it.band == band }
        val empty = when {
            !supported -> "This phone cannot receive ${band.label}"
            act.scanner.resultsTimeMs == 0L -> "Scanning…"
            else -> "No networks seen on ${band.label}"
        }
        graph.setData(band, nets, my, if (supported) advice.best else null, us, empty)
        adviceText.text = HtmlCompat.fromHtml(build(advice, my, supported, inBand, us), HtmlCompat.FROM_HTML_MODE_COMPACT)
    }

    private fun name(c: Candidate, width: Int): String =
        if (band == Band.GHZ_2_4 || width <= 20) c.label
        else "${c.firstChannel} ($width MHz: ${c.label})"

    private fun build(a: Advice, my: Set<String>, supported: Boolean, inBand: Int, us: Boolean): String {
        if (!supported) {
            return "This phone cannot receive ${band.label}, so it cannot see networks or recommend a channel there."
        }
        val e = { s: String -> TextUtils.htmlEncode(s) }
        val sb = StringBuilder()
        val best = a.best ?: return "No channel data yet."
        val w = a.width

        if (my.isEmpty()) {
            sb.append("Choose your networks (menu ⋮ → My networks) to compare them with the best channel.<br><br>")
        }
        sb.append("<b>Recommended on ${band.label}: channel ${name(best, w)}</b><br>")
        sb.append("Interference there: ${best.interferenceText()}.<br>")

        if (my.isNotEmpty()) {
            if (a.mine.isEmpty() && band != Band.GHZ_2_4) {
                sb.append("<br>None of your networks was seen on ${band.label} from here. The advice assumes $w MHz width.<br>")
            }
            for ((m, cur) in a.mine) {
                sb.append("<br><b>★ ${e(m.ssid)}</b> now: channel ${m.primaryChannel} (${m.widthMhz} MHz), ${m.level} dBm here.<br>")
                sb.append("Interference on it: ${cur.interferenceText()}.<br>")
                val good = cur.sameSpan(best) || cur.interferenceMw <= maxOf(best.interferenceMw * 2.0, 1e-9)
                if (good) {
                    sb.append("✅ Already on one of the best channels. No change needed.<br>")
                } else {
                    val widthNote = if (band != Band.GHZ_2_4 && w > 20) " ($w MHz)" else ""
                    sb.append("➡️ Changing to channel ${best.firstChannel}$widthNote should reduce interference.<br>")
                }
                if (band == Band.GHZ_2_4 && m.widthMhz > 20) {
                    sb.append("It uses ${m.widthMhz} MHz on 2.4 GHz. With neighbours around, 20 MHz usually works better.<br>")
                }
                if (band == Band.GHZ_2_4 && m.primaryChannel !in listOf(1, 6, 11)) {
                    sb.append("Channel ${m.primaryChannel} partly overlaps the standard channels 1, 6 and 11, so it gets interference from both sides.<br>")
                }
            }
            // Two of my networks from different routers overlapping each other on this band.
            val routers = a.mine.map { it.first }.distinctBy { it.lowFreq to it.highFreq }
            val clashes = a.mine.map { it.first }.let { l ->
                l.flatMapIndexed { i, x -> l.drop(i + 1).map { y -> x to y } }
                    .filter { (x, y) -> x.bssid.take(14) != y.bssid.take(14) && x.lowFreq < y.highFreq && y.lowFreq < x.highFreq }
            }
            if (routers.size > 1 && clashes.isNotEmpty()) {
                val (x, y) = clashes.first()
                sb.append("<br>Note: ${e(x.ssid)} and ${e(y.ssid)} overlap on this band. If they are separate routers (not one router or one mesh), put them on different channels.<br>")
            }
            val missing = my.filter { s -> a.mine.none { it.first.ssid == s } }
            if (missing.isNotEmpty() && a.mine.isNotEmpty()) {
                sb.append("<br>Not seen on ${band.label}: ${missing.joinToString(", ") { e(it) }}.<br>")
            }
        }

        if (best.dfs) {
            sb.append("<br>Channels 52–144 are DFS: the router listens for radar for about a minute before using them, and moves away if it detects radar.")
            a.bestNonDfs?.let { sb.append(" Best non-DFS choice: ${name(it, w)} (${it.interferenceText()}).") }
            sb.append("<br>")
        }

        val more = a.ranked.drop(1).take(3)
        if (more.isNotEmpty()) {
            sb.append("<br>Next best: ")
            sb.append(more.joinToString("; ") { "${name(it, w)} (${it.interferenceText()})" })
            sb.append("<br>")
        }

        if (band == Band.GHZ_2_4) sb.append("<br>On 2.4 GHz only channels 1, 6 and 11 do not overlap each other.<br>")
        if (!us && band == Band.GHZ_5) sb.append("<br>Channels shown: 36–64 and 100–140 (Israel/Europe). Turn on US channels in the menu for 144–165.<br>")
        if (!us && band == Band.GHZ_6) sb.append("<br>Channels shown: 1–93 (5925–6425 MHz, Israel/Europe). Turn on US channels in the menu for the full band.<br>")
        sb.append("<br><small>$inBand access points on this band. Readings are from where you stand now; check from the rooms where you use Wi-Fi most.</small>")
        return sb.toString()
    }
}
