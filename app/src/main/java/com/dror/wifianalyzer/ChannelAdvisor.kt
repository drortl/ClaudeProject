package com.dror.wifianalyzer

import kotlin.math.max
import kotlin.math.min

/** One possible channel (or bonded block of 20 MHz channels) for the user's network. */
data class Candidate(
    val label: String,
    val firstChannel: Int,
    val lastChannel: Int,
    val lowFreq: Int,
    val highFreq: Int,
    val dfs: Boolean,
    /** Sum of the other networks' power that falls inside this block, in mW. */
    val interferenceMw: Double,
    val networks: Int,
) {
    fun interferenceText(): String =
        if (networks == 0) "no other networks"
        else "%.0f dBm from %d network%s".format(
            WifiMath.mwToDbm(interferenceMw), networks, if (networks == 1) "" else "s",
        )

    fun sameSpan(o: Candidate?): Boolean = o != null && o.lowFreq == lowFreq && o.highFreq == highFreq
}

data class Advice(
    val band: Band,
    val width: Int,
    /** Strongest access point of each of the user's SSIDs seen on this band, with its current channel score. */
    val mine: List<Pair<WifiNet, Candidate>>,
    val ranked: List<Candidate>,
) {
    val best: Candidate? get() = ranked.firstOrNull()
    val bestNonDfs: Candidate? get() = ranked.firstOrNull { !it.dfs }
}

/**
 * Scores each allowed channel block by how much of the other networks' signal
 * overlaps it (linear power, so one strong neighbour counts more than several
 * faint ones). The user's own SSID is left out (mesh nodes, other bands).
 */
object ChannelAdvisor {

    fun advise(all: List<WifiNet>, mySsids: Set<String>, band: Band, us: Boolean): Advice {
        val inBand = all.filter { it.band == band }
        val mineList = inBand.filter { it.ssid in mySsids }
        val others = inBand.filter { it.ssid !in mySsids }
        // Strongest access point of each of my SSIDs.
        val mine = mineList.groupBy { it.ssid }.values.map { l -> l.maxBy { it.level } }.sortedByDescending { it.level }
        val maxWidth = mine.maxOfOrNull { it.widthMhz }

        val width = when (band) {
            Band.GHZ_2_4 -> 20
            Band.GHZ_5 -> maxWidth?.coerceAtMost(160) ?: 80
            Band.GHZ_6 -> maxWidth ?: 160
        }

        val ranked = blocks(band, width, us).map { r ->
            val low = WifiMath.freqOf(band, r.first) - 10
            val high = WifiMath.freqOf(band, r.last) + 10
            val label = if (r.first == r.last) "${r.first}" else "${r.first}–${r.last}"
            score(label, r.first, r.last, r.first, low, high, band, others)
        }.sortedWith(compareBy<Candidate>({ it.interferenceMw }, { it.networks }))

        val current = mine.map { m ->
            val first = WifiMath.channelOf(m.lowFreq + 10)
            val last = WifiMath.channelOf(m.highFreq - 10)
            val label = when {
                band == Band.GHZ_2_4 -> "${m.primaryChannel}"
                first == last -> "$first"
                else -> "$first–$last"
            }
            m to score(label, first, last, m.primaryChannel, m.lowFreq, m.highFreq, band, others)
        }
        return Advice(band, width, current, ranked)
    }

    private fun score(
        label: String, first: Int, last: Int, primary: Int,
        low: Int, high: Int, band: Band, others: List<WifiNet>,
    ): Candidate {
        var sum = 0.0
        var count = 0
        for (o in others) {
            val overlap = min(high, o.highFreq) - max(low, o.lowFreq)
            if (overlap <= 0) continue
            var p = WifiMath.dbmToMw(o.level.toDouble()) * overlap / o.widthMhz
            // 2.4 GHz: a network on a partly overlapping channel cannot share airtime
            // politely (it does not decode our frames), so it hurts more than one on the same channel.
            if (band == Band.GHZ_2_4 && o.primaryChannel != primary) p *= 2.0
            sum += p
            count++
        }
        val dfs = band == Band.GHZ_5 && (first..last).any { it in 52..144 }
        return Candidate(label, first, last, low, high, dfs, sum, count)
    }

    /** Allowed blocks of 20 MHz channels for this width, as first..last channel. */
    private fun blocks(band: Band, width: Int, us: Boolean): List<IntRange> {
        val n = (width / 20).coerceAtLeast(1)
        return when (band) {
            Band.GHZ_2_4 -> listOf(1, 6, 11).map { it..it }
            Band.GHZ_5 -> {
                val chans = (36..64 step 4).toList() +
                    (100..(if (us) 144 else 140) step 4).toList() +
                    (if (us) (149..165 step 4).toList() else emptyList())
                groups(chans, n, band)
            }
            Band.GHZ_6 -> groups((1..(if (us) 233 else 93) step 4).toList(), n, band)
        }
    }

    private fun groups(chans: List<Int>, n: Int, band: Band): List<IntRange> {
        val set = chans.toSet()
        // 320 MHz has two overlapping channel plans (320-1 and 320-2), offset by 160 MHz.
        val step = if (n >= 16) 32 else 4 * n
        return chans.filter { start ->
            val base = when {
                band == Band.GHZ_6 -> 1
                start >= 149 -> 149
                else -> 36
            }
            (start - base) % step == 0 && (0 until n).all { set.contains(start + 4 * it) }
        }.map { it..(it + 4 * (n - 1)) }
    }
}
