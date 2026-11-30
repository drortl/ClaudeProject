package com.dror.wifianalyzer

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButtonToggleGroup

class NetworksPage(private val act: MainActivity, root: View) {
    private val group: MaterialButtonToggleGroup = root.findViewById(R.id.netFilter)
    private val list: RecyclerView = root.findViewById(R.id.netList)
    private val empty: TextView = root.findViewById(R.id.netEmpty)
    private val adapter = NetAdapter()
    private var filter: Band? = null

    init {
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = adapter
        group.check(R.id.filterAll)
        group.addOnButtonCheckedListener { _, id, checked ->
            if (checked) {
                filter = when (id) {
                    R.id.filter24 -> Band.GHZ_2_4
                    R.id.filter5 -> Band.GHZ_5
                    R.id.filter6 -> Band.GHZ_6
                    else -> null
                }
                refresh()
            }
        }
    }

    fun refresh() {
        val f = filter
        val items = act.scanner.networks.filter { f == null || it.band == f }
        adapter.submit(items, act.prefs.mySsids)
        empty.isVisible = items.isEmpty()
    }

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.netName)
        val details: TextView = v.findViewById(R.id.netDetails)
        val bssid: TextView = v.findViewById(R.id.netBssid)
        val level: TextView = v.findViewById(R.id.netLevel)
    }

    private class NetAdapter : RecyclerView.Adapter<Holder>() {
        private var items: List<WifiNet> = emptyList()
        private var my: Set<String> = emptySet()

        @SuppressLint("NotifyDataSetChanged")
        fun submit(newItems: List<WifiNet>, mySsids: Set<String>) {
            items = newItems
            my = mySsids
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_network, parent, false))

        override fun onBindViewHolder(h: Holder, position: Int) {
            val n = items[position]
            val mine = n.ssid.isNotEmpty() && n.ssid in my
            h.name.text = if (mine) "★ ${n.displayName}" else n.displayName
            h.name.setTypeface(null, if (mine) Typeface.BOLD else Typeface.NORMAL)
            val parts = mutableListOf("Ch ${n.primaryChannel}", n.band.label, "${n.widthMhz} MHz", n.security)
            if (n.standard.isNotEmpty()) parts += n.standard
            h.details.text = parts.joinToString(" · ")
            h.bssid.text = n.bssid
            h.level.text = n.level.toString()
            h.level.setTextColor(SignalColors.color(n.level.toDouble()))
        }
    }
}
