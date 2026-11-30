package com.dror.wifianalyzer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Floor plan (or blank grid) with the measured points and an interpolated
 * green-to-red coverage layer. Areas far from any point fade out, so the map
 * does not pretend to know places that were never measured.
 */
class HeatmapView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val d = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private var plan: Bitmap? = null
    private var gridW = 10f
    private var gridH = 12f
    private var points: List<SurveyPoint> = emptyList()
    private var heat: Bitmap? = null
    private val content = RectF()

    var pending: PointF? = null
        set(v) {
            field = v
            invalidate()
        }
    var onTapPlan: ((Float, Float) -> Unit)? = null
    var onPointTap: ((Int) -> Unit)? = null
    var onPointLongPress: ((Int) -> Unit)? = null

    private val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, Color.BLUE)
    private val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
    private val gridBg = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant, Color.LTGRAY)

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint().apply { color = gridBg }
    private val gridPaint = Paint().apply { color = ColorUtils.setAlphaComponent(onSurfaceVar, 0x30); strokeWidth = d }
    private val gridBold = Paint().apply { color = ColorUtils.setAlphaComponent(onSurfaceVar, 0x70); strokeWidth = 1.5f * d }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = ColorUtils.setAlphaComponent(onSurfaceVar, 0x90); strokeWidth = d
    }
    private val smallText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = onSurfaceVar; textSize = sp(11f) }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeWidth = 2f * d
    }
    private val dotText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = sp(10f); textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
    }
    private val pendingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = primary; strokeWidth = 3f * d
    }

    fun setSurvey(plan: Bitmap?, gridW: Float, gridH: Float, pts: List<SurveyPoint>) {
        this.plan = plan
        this.gridW = gridW.coerceAtLeast(1f)
        this.gridH = gridH.coerceAtLeast(1f)
        setPoints(pts)
    }

    fun setPoints(pts: List<SurveyPoint>) {
        points = pts.toList()
        heat = null
        invalidate()
    }

    private fun aspect(): Float = plan?.let { it.width.toFloat() / it.height } ?: (gridW / gridH)

    private fun layoutContent() {
        val pad = 6 * d
        val aw = width - 2 * pad
        val ah = height - 2 * pad
        if (aw <= 0 || ah <= 0) {
            content.setEmpty()
            return
        }
        val a = aspect()
        var w = aw
        var h = w / a
        if (h > ah) {
            h = ah
            w = h * a
        }
        val l = (width - w) / 2
        val t = (height - h) / 2
        content.set(l, t, l + w, t + h)
    }

    override fun onDraw(c: Canvas) {
        layoutContent()
        if (content.isEmpty) return
        val p = plan
        if (p != null) c.drawBitmap(p, null, content, bmpPaint) else drawGrid(c)
        if (points.isNotEmpty()) {
            val h = heat ?: buildHeat().also { heat = it }
            c.drawBitmap(h, null, content, bmpPaint)
        }
        c.drawRect(content, borderPaint)

        val r = 13 * d
        for (pt in points) {
            val cx = content.left + pt.x * content.width()
            val cy = content.top + pt.y * content.height()
            dotPaint.color = SignalColors.color(pt.avg)
            c.drawCircle(cx, cy, r, dotPaint)
            c.drawCircle(cx, cy, r, dotStroke)
            c.drawText(pt.avg.roundToInt().toString(), cx, cy + dotText.textSize / 3, dotText)
        }

        pending?.let {
            val cx = content.left + it.x * content.width()
            val cy = content.top + it.y * content.height()
            c.drawCircle(cx, cy, 16 * d, pendingPaint)
            c.drawLine(cx - 24 * d, cy, cx - 8 * d, cy, pendingPaint)
            c.drawLine(cx + 8 * d, cy, cx + 24 * d, cy, pendingPaint)
            c.drawLine(cx, cy - 24 * d, cx, cy - 8 * d, pendingPaint)
            c.drawLine(cx, cy + 8 * d, cx, cy + 24 * d, pendingPaint)
        }
    }

    private fun drawGrid(c: Canvas) {
        c.drawRect(content, bgPaint)
        val mx = content.width() / gridW
        val my = content.height() / gridH
        var i = 1
        while (i < gridW) {
            val x = content.left + i * mx
            c.drawLine(x, content.top, x, content.bottom, if (i % 5 == 0) gridBold else gridPaint)
            i++
        }
        i = 1
        while (i < gridH) {
            val y = content.top + i * my
            c.drawLine(content.left, y, content.right, y, if (i % 5 == 0) gridBold else gridPaint)
            i++
        }
        val label = "%s × %s m · 1 square = 1 m".format(fmt(gridW), fmt(gridH))
        c.drawText(label, content.left + 6 * d, content.bottom - 6 * d, smallText)
    }

    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(v)

    private fun buildHeat(): Bitmap {
        val a = aspect()
        val gw: Int
        val gh: Int
        if (a >= 1f) {
            gw = 160
            gh = (160 / a).roundToInt().coerceIn(8, 400)
        } else {
            gh = 160
            gw = (160 * a).roundToInt().coerceIn(8, 400)
        }
        val n = points.size
        val xs = FloatArray(n) { points[it].x * a } // same physical scale on both axes
        val ys = FloatArray(n) { points[it].y }
        val vs = DoubleArray(n) { points[it].avg }
        val diag = hypot(a, 1f)
        val px = IntArray(gw * gh)
        for (j in 0 until gh) {
            val yy = (j + 0.5f) / gh
            for (i in 0 until gw) {
                val xx = (i + 0.5f) / gw * a
                var wSum = 0.0
                var vSum = 0.0
                var nearest = Float.MAX_VALUE
                for (k in 0 until n) {
                    val dx = xx - xs[k]
                    val dy = yy - ys[k]
                    val d2 = dx * dx + dy * dy
                    val dist = sqrt(d2)
                    if (dist < nearest) nearest = dist
                    val w = 1.0 / (d2 + 1e-4) // inverse distance squared
                    wSum += w
                    vSum += w * vs[k]
                }
                val fade = (1f - (nearest / diag - 0.12f) / 0.30f).coerceIn(0.2f, 1f)
                px[j * gw + i] = ColorUtils.setAlphaComponent(SignalColors.color(vSum / wSum), (165 * fade).toInt())
            }
        }
        return Bitmap.createBitmap(px, gw, gh, Bitmap.Config.ARGB_8888)
    }

    private fun hit(x: Float, y: Float): Int {
        var bestI = -1
        var bestD = 24 * d
        points.forEachIndexed { i, pt ->
            val cx = content.left + pt.x * content.width()
            val cy = content.top + pt.y * content.height()
            val dist = hypot(x - cx, y - cy)
            if (dist < bestD) {
                bestD = dist
                bestI = i
            }
        }
        return bestI
    }

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val i = hit(e.x, e.y)
            if (i >= 0) {
                onPointTap?.invoke(i)
            } else if (content.contains(e.x, e.y)) {
                onTapPlan?.invoke((e.x - content.left) / content.width(), (e.y - content.top) / content.height())
            }
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val i = hit(e.x, e.y)
            if (i >= 0) onPointLongPress?.invoke(i)
        }
    })

    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestures.onTouchEvent(event)
        if (event.action == MotionEvent.ACTION_UP) performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}

/** Color scale under the heat map. */
class SignalLegendView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val d = resources.displayMetrics.density
    private val bar = Paint()
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@SignalLegendView, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
    }

    override fun onDraw(c: Canvas) {
        val barTop = 2 * d
        val barBottom = 10 * d
        val w = width.toFloat()
        var x = 0f
        while (x < w) {
            bar.color = SignalColors.color(-90.0 + 50.0 * x / w)
            c.drawRect(x, barTop, x + 2 * d, barBottom, bar)
            x += 2 * d
        }
        val y = barBottom + text.textSize + 2 * d
        text.textAlign = Paint.Align.LEFT
        c.drawText("-90 dBm weak", 0f, y, text)
        text.textAlign = Paint.Align.CENTER
        c.drawText("-65", w / 2, y, text)
        text.textAlign = Paint.Align.RIGHT
        c.drawText("strong -40 dBm", w, y, text)
    }
}
