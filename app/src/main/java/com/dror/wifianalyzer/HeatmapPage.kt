package com.dror.wifianalyzer

import android.graphics.PointF
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID

class HeatmapPage(private val act: MainActivity, root: View) {
    private val heat: HeatmapView = root.findViewById(R.id.heatmap)
    private val surveyBtn: Button = root.findViewById(R.id.surveyBtn)
    private val menuBtn: ImageButton = root.findViewById(R.id.surveyMenu)
    private val live: TextView = root.findViewById(R.id.liveText)
    private val emptyBox: View = root.findViewById(R.id.emptyBox)
    private val newBtn: Button = root.findViewById(R.id.newSurveyBtn)
    private val hint: TextView = root.findViewById(R.id.heatHint)
    private val measureBtn: Button = root.findViewById(R.id.measureBtn)
    private val undoBtn: Button = root.findViewById(R.id.undoBtn)
    private val summary: TextView = root.findViewById(R.id.heatSummary)

    private val measurer = Measurer(act.scanner)
    private var survey: Survey? = null
    private var pending: PointF? = null
    private var pendingNewName: String? = null

    init {
        surveyBtn.setOnClickListener { openSurveyList() }
        menuBtn.setOnClickListener { showMenu(it) }
        newBtn.setOnClickListener { newSurvey() }
        measureBtn.setOnClickListener { measure() }
        undoBtn.setOnClickListener { undo() }
        heat.onTapPlan = { x, y ->
            if (!measurer.running && survey != null) {
                pending = PointF(x, y)
                heat.pending = pending
                updateUi()
            }
        }
        heat.onPointTap = { showPointInfo(it) }
        heat.onPointLongPress = { confirmDeletePoint(it) }
        val saved = act.prefs.surveyId?.let { act.store.get(it) }
        load(saved ?: act.store.list().firstOrNull())
    }

    fun onPause() {
        if (measurer.running) {
            measurer.cancel()
            updateUi()
        }
    }

    /** Called every second while the app is open. */
    fun tick() {
        val my = act.prefs.mySsids
        if (my.isEmpty()) {
            live.text = ""
            return
        }
        val link = act.scanner.currentLink()
        live.text = if (link != null && link.ssid in my) {
            "Now: ${link.rssi} dBm"
        } else {
            act.scanner.networks.filter { it.ssid in my }.maxByOrNull { it.level }
                ?.let { "Now: ~${it.level} dBm (scan)" } ?: "Your networks not seen"
        }
    }

    private fun load(s: Survey?) {
        if (measurer.running) measurer.cancel()
        survey = s
        pending = null
        act.prefs.surveyId = s?.id
        heat.setSurvey(s?.let { act.store.planBitmap(it) }, s?.gridW ?: 10f, s?.gridH ?: 12f, s?.points ?: emptyList())
        heat.pending = null
        updateUi()
    }

    private fun updateUi() {
        val s = survey
        emptyBox.isVisible = s == null
        heat.isVisible = s != null
        surveyBtn.text = if (s != null) "${s.name} ▾" else "Surveys ▾"
        val busy = measurer.running
        surveyBtn.isEnabled = !busy
        menuBtn.isEnabled = !busy
        undoBtn.isEnabled = s != null && s.points.isNotEmpty() && !busy
        measureBtn.isEnabled = s != null && pending != null && !busy && act.prefs.mySsids.isNotEmpty()
        if (!busy) {
            hint.text = when {
                s == null -> ""
                act.prefs.mySsids.isEmpty() -> "First choose your networks: menu ⋮ at the top → My networks."
                pending == null -> "Stand somewhere, tap that spot on the map, then press Measure here. Tap a point for details, long-press to delete it."
                else -> "Stand still at the marked spot and press Measure here."
            }
        }
        summary.text = s?.summary() ?: ""
    }

    private fun measure() {
        val s = survey ?: return
        val p = pending ?: return
        val my = act.prefs.mySsids
        if (my.isEmpty()) return
        val names = my.joinToString(", ") { "\"$it\"" }
        measurer.measure(my, onProgress = { hint.text = it }) { res, err, notFound ->
            updateUi()
            when {
                res != null -> addPoint(s, p, res)
                notFound -> AlertDialog.Builder(act)
                    .setTitle("Network not found here")
                    .setMessage("$names: not found at this spot. Save it as no signal (-95 dBm)?")
                    .setPositiveButton("Save as no signal") { _, _ ->
                        addPoint(s, p, Measurer.Result(-95.0, -95, -95, 0, "not found", "", 0))
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                else -> AlertDialog.Builder(act).setMessage(err ?: "Measurement failed.")
                    .setPositiveButton("OK", null).show()
            }
        }
        updateUi()
    }

    private fun addPoint(s: Survey, p: PointF, r: Measurer.Result) {
        if (survey !== s) return
        s.points += SurveyPoint(p.x, p.y, r.avg, r.min, r.max, r.samples, System.currentTimeMillis(), r.method, r.bssid, r.freq, r.ssid)
        act.store.save(s)
        pending = null
        heat.pending = null
        heat.setPoints(s.points)
        updateUi()
        hint.text = "Saved %.0f dBm (%s)%s. Move to the next spot and tap it.".format(
            r.avg, SignalColors.quality(r.avg), if (r.ssid.isNotEmpty()) " from ${r.ssid}" else "",
        )
    }

    private fun undo() {
        val s = survey ?: return
        if (s.points.isEmpty()) return
        s.points.removeAt(s.points.lastIndex)
        act.store.save(s)
        heat.setPoints(s.points)
        updateUi()
    }

    private fun showPointInfo(i: Int) {
        val s = survey ?: return
        val pt = s.points.getOrNull(i) ?: return
        val msg = buildString {
            append("Average: %.1f dBm (%s)\n".format(pt.avg, SignalColors.quality(pt.avg)))
            if (pt.samples > 0) append("Range: ${pt.min} to ${pt.max} dBm, ${pt.samples} samples\n")
            append(
                when (pt.method) {
                    "connected" -> "Method: connected link\n"
                    "scan" -> "Method: Wi-Fi scans\n"
                    else -> "Network not found at this spot\n"
                },
            )
            if (pt.ssid.isNotEmpty()) append("Network: ${pt.ssid}\n")
            if (pt.bssid.isNotEmpty()) append("Access point: ${pt.bssid}\n")
            if (pt.freq > 0) {
                val b = WifiMath.bandOf(pt.freq)
                append("Channel ${WifiMath.channelOf(pt.freq)}${b?.let { " (${it.label})" } ?: ""}\n")
            }
            append(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(pt.time)))
        }
        AlertDialog.Builder(act).setTitle("Point ${i + 1}").setMessage(msg)
            .setPositiveButton("OK", null)
            .setNegativeButton("Delete") { _, _ -> deletePoint(i) }
            .show()
    }

    private fun confirmDeletePoint(i: Int) {
        AlertDialog.Builder(act).setMessage("Delete point ${i + 1}?")
            .setPositiveButton("Delete") { _, _ -> deletePoint(i) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun deletePoint(i: Int) {
        val s = survey ?: return
        if (i !in s.points.indices) return
        s.points.removeAt(i)
        act.store.save(s)
        heat.setPoints(s.points)
        updateUi()
    }

    private fun showMenu(anchor: View) {
        val pm = PopupMenu(act, anchor)
        pm.menu.add(0, 1, 0, "New survey")
        pm.menu.add(0, 2, 1, "Open survey")
        if (survey != null) {
            pm.menu.add(0, 3, 2, "Rename")
            pm.menu.add(0, 4, 3, "Clear all points")
            pm.menu.add(0, 5, 4, "Delete survey")
        }
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> newSurvey()
                2 -> openSurveyList()
                3 -> rename()
                4 -> confirm("Clear all points of this survey?") {
                    survey?.let { s ->
                        s.points.clear()
                        act.store.save(s)
                        heat.setPoints(s.points)
                        updateUi()
                    }
                }
                5 -> confirm("Delete this survey?") {
                    survey?.let { s ->
                        act.store.delete(s)
                        load(act.store.list().firstOrNull())
                    }
                }
            }
            true
        }
        pm.show()
    }

    private fun confirm(msg: String, action: () -> Unit) {
        AlertDialog.Builder(act).setMessage(msg)
            .setPositiveButton("Yes") { _, _ -> action() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun openSurveyList() {
        val all = act.store.list()
        if (all.isEmpty()) {
            newSurvey()
            return
        }
        val labels = all.map { "${it.name}\n${it.summary()}" } + "+ New survey"
        AlertDialog.Builder(act).setTitle("Surveys")
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < all.size) load(all[which]) else newSurvey()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun field(hintText: String, value: String, numeric: Boolean = false) = EditText(act).apply {
        setHint(hintText)
        setText(value)
        if (numeric) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        setSelectAllOnFocus(true)
    }

    private fun padded(vararg views: View): View = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        val p = (20 * act.resources.displayMetrics.density).toInt()
        setPadding(p, p / 2, p, 0)
        views.forEach { addView(it) }
    }

    private fun rename() {
        val s = survey ?: return
        val input = field("Name", s.name)
        AlertDialog.Builder(act).setTitle("Rename survey").setView(padded(input))
            .setPositiveButton("Save") { _, _ ->
                s.name = input.text.toString().trim().ifEmpty { s.name }
                act.store.save(s)
                updateUi()
            }
            .setNegativeButton("Cancel", null).show()
    }

    fun newSurvey() {
        val default = "Survey " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date())
        val input = field("Name", default)
        AlertDialog.Builder(act).setTitle("New survey")
            .setMessage("Use a picture of your floor plan, or a blank grid.")
            .setView(padded(input))
            .setPositiveButton("Floor plan image") { _, _ ->
                pendingNewName = input.text.toString().trim().ifEmpty { default }
                try {
                    act.pickPlan.launch(arrayOf("image/*"))
                } catch (_: Exception) {
                    Toast.makeText(act, "No app to pick an image", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("Blank grid") { _, _ ->
                askGridSize(input.text.toString().trim().ifEmpty { default })
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askGridSize(name: String) {
        val w = field("Width (m)", "10", numeric = true)
        val h = field("Length (m)", "12", numeric = true)
        val label = TextView(act).apply { text = "Size of the area in meters (one grid square = 1 m):" }
        AlertDialog.Builder(act).setTitle("Blank grid")
            .setView(padded(label, w, h))
            .setPositiveButton("Create") { _, _ ->
                val gw = w.text.toString().replace(',', '.').toFloatOrNull()?.coerceIn(1f, 200f) ?: 10f
                val gh = h.text.toString().replace(',', '.').toFloatOrNull()?.coerceIn(1f, 200f) ?: 12f
                val s = Survey(UUID.randomUUID().toString(), name, System.currentTimeMillis(), act.prefs.mySsids.joinToString(", "), null, gw, gh)
                act.store.save(s)
                load(s)
            }
            .setNegativeButton("Cancel", null).show()
    }

    fun onPlanPicked(uri: Uri?) {
        val name = pendingNewName ?: "Survey"
        pendingNewName = null
        if (uri == null) return
        val id = UUID.randomUUID().toString()
        val file = File(act.store.planDir, "$id.jpg")
        hint.text = "Loading floor plan…"
        Thread {
            val ok = PlanImport.import(act, uri, file)
            act.runOnUiThread {
                if (act.isFinishing || act.isDestroyed) return@runOnUiThread
                if (!ok) {
                    Toast.makeText(act, "Could not open that image", Toast.LENGTH_LONG).show()
                    updateUi()
                } else {
                    val s = Survey(id, name, System.currentTimeMillis(), act.prefs.mySsids.joinToString(", "), file.name, 10f, 12f)
                    act.store.save(s)
                    load(s)
                }
            }
        }.start()
    }

    fun refresh() = updateUi()
}
