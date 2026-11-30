package com.dror.wifianalyzer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("wifi_analyzer", Context.MODE_PRIVATE)

    /** The user's own networks (several SSIDs allowed). Falls back to the old single-SSID setting. */
    var mySsids: Set<String>
        get() {
            sp.getStringSet("my_ssids", null)?.let { return it.toSet() }
            val old = sp.getString("my_ssid", "") ?: ""
            return if (old.isEmpty()) emptySet() else setOf(old)
        }
        set(v) = sp.edit().putStringSet("my_ssids", v.toSet()).apply()

    var usChannels: Boolean
        get() = sp.getBoolean("us_channels", false)
        set(v) = sp.edit().putBoolean("us_channels", v).apply()

    var surveyId: String?
        get() = sp.getString("survey_id", null)
        set(v) = sp.edit().putString("survey_id", v).apply()

    var askedSsid: Boolean
        get() = sp.getBoolean("asked_ssid", false)
        set(v) = sp.edit().putBoolean("asked_ssid", v).apply()

    var hideThrottleHint: Boolean
        get() = sp.getBoolean("hide_throttle", false)
        set(v) = sp.edit().putBoolean("hide_throttle", v).apply()

    var tab: Int
        get() = sp.getInt("tab", 0)
        set(v) = sp.edit().putInt("tab", v).apply()

    var band: Int
        get() = sp.getInt("band", 0)
        set(v) = sp.edit().putInt("band", v).apply()
}

/** One heat-map reading. x and y are 0..1 across the floor plan (or grid). */
data class SurveyPoint(
    val x: Float, val y: Float,
    val avg: Double, val min: Int, val max: Int, val samples: Int,
    val time: Long, val method: String, val bssid: String, val freq: Int,
    val ssid: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("x", x.toDouble()).put("y", y.toDouble())
        .put("avg", avg).put("min", min).put("max", max).put("samples", samples)
        .put("time", time).put("method", method).put("bssid", bssid).put("freq", freq)
        .put("ssid", ssid)

    companion object {
        fun fromJson(o: JSONObject) = SurveyPoint(
            o.getDouble("x").toFloat(), o.getDouble("y").toFloat(),
            o.getDouble("avg"), o.optInt("min"), o.optInt("max"), o.optInt("samples"),
            o.optLong("time"), o.optString("method"), o.optString("bssid"), o.optInt("freq"),
            o.optString("ssid"),
        )
    }
}

class Survey(
    val id: String,
    var name: String,
    val created: Long,
    var ssid: String,
    /** Floor plan image file name in the plans folder; null = blank grid. */
    val planFile: String?,
    /** Grid size in meters (blank grid only). */
    val gridW: Float,
    val gridH: Float,
    val points: MutableList<SurveyPoint> = mutableListOf(),
) {
    val average: Double? get() = if (points.isEmpty()) null else points.map { it.avg }.average()
    val worst: Double? get() = points.minOfOrNull { it.avg }

    fun summary(): String {
        val a = average ?: return "no points"
        return "%d points · avg %.0f dBm · weakest %.0f dBm".format(points.size, a, worst ?: a)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("created", created).put("ssid", ssid)
        .put("plan", planFile ?: "").put("gridW", gridW.toDouble()).put("gridH", gridH.toDouble())
        .put("points", JSONArray().also { a -> points.forEach { a.put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): Survey {
            val arr = o.optJSONArray("points") ?: JSONArray()
            val pts = MutableList(arr.length()) { SurveyPoint.fromJson(arr.getJSONObject(it)) }
            return Survey(
                o.getString("id"), o.optString("name", "Survey"), o.optLong("created"),
                o.optString("ssid"), o.optString("plan").ifEmpty { null },
                o.optDouble("gridW", 10.0).toFloat(), o.optDouble("gridH", 12.0).toFloat(), pts,
            )
        }
    }
}

class SurveyStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "surveys").apply { mkdirs() }
    val planDir = File(ctx.filesDir, "plans").apply { mkdirs() }

    fun list(): List<Survey> =
        (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray())
            .mapNotNull { load(it) }
            .sortedByDescending { it.created }

    fun get(id: String): Survey? = load(File(dir, "$id.json"))

    private fun load(f: File): Survey? = try {
        if (f.exists()) Survey.fromJson(JSONObject(f.readText())) else null
    } catch (_: Exception) {
        null
    }

    fun save(s: Survey) {
        val tmp = File(dir, "${s.id}.json.tmp")
        tmp.writeText(s.toJson().toString())
        tmp.renameTo(File(dir, "${s.id}.json"))
    }

    fun delete(s: Survey) {
        File(dir, "${s.id}.json").delete()
        s.planFile?.let { File(planDir, it).delete() }
    }

    fun planBitmap(s: Survey): Bitmap? = try {
        s.planFile?.let { BitmapFactory.decodeFile(File(planDir, it).path) }
    } catch (_: Throwable) {
        null
    }
}

object PlanImport {
    /** Copies a picked image into the app (max 2400 px, upright, white behind transparency). */
    fun import(ctx: Context, uri: Uri, out: File): Boolean = try {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            false
        } else {
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (bmp == null) {
                false
            } else {
                val orientation = try {
                    cr.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }
                val deg = when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
                val upright = if (deg != 0f) {
                    Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true)
                } else {
                    bmp
                }
                val flat = Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ARGB_8888)
                Canvas(flat).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(upright, 0f, 0f, null)
                }
                out.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                true
            }
        }
    } catch (_: Throwable) {
        false
    }
}
