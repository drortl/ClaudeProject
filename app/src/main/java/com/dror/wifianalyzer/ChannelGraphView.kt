package com.dror.wifianalyzer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import kotlin.math.ceil
import kotlin.math.max

private fun View.themeColor(attr: Int, fallback: Int) = MaterialColors.getColor(this, attr, fallback)

/** Classic "channel graph": one hump per access point, height = dBm, width = channel width. */
class ChannelGraphView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    companion object {
        const val TOP_DBM = -20f
        const val BOTTOM_DBM = -100f
        fun padTop(density: Float) = 30f * density
        fun padBottom(density: Float) = 26f * density

        private val PALETTE = intArrayOf(
            0xFF42A5F5.toInt(), 0xFFEF5350.toInt(), 0xFF66BB6A.toInt(), 0xFFAB47BC.toInt(),
            0xFF26C6DA.toInt(), 0xFFFF7043.toInt(), 0xFF8D6E63.toInt(), 0xFFEC407A.toInt(),
            0xFF9CCC65.toInt(), 0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFF78909C.toInt(),
        )
        const val MINE_COLOR = 0xFFFFB300.toInt()
        fun colorFor(n: WifiNet): Int = PALETTE[(n.bssid.hashCode() and 0x7fffffff) % PALETTE.size]
    }

    private val d = resources.displayMetrics.density
    private fun sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

    private var band = Band.GHZ_2_4
    private var nets: List<WifiNet> = emptyList()
    private var mySsids: Set<String> = emptySet()
    private var best: Candidate? = null
    private var us = false
    private var emptyText = ""
    private var segments: List<IntRange> = listOf(2400..2495)

    private val onSurface = themeColor(com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
    private val onSurfaceVar = themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
    private val outline = themeColor(com.google.android.material.R.attr.colorOutlineVariant, Color.LTGRAY)

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = outline; strokeWidth = d }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(outline, 0x70); strokeWidth = d
    }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = onSurfaceVar; textSize = sp(11f); textAlign = Paint.Align.CENTER
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(11f); textAlign = Paint.Align.CENTER }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val bestPaint = Paint().apply { color = 0x3343A047 }
    private val bestText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF43A047.toInt(); textSize = sp(11f); textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = onSurfaceVar; textSize = sp(14f); textAlign = Paint.Align.CENTER
    }
    private val path = Path()

    fun setData(band: Band, nets: List<WifiNet>, mySsids: Set<String>, best: Candidate?, us: Boolean, emptyText: String) {
        val layoutChanged = band != this.band || us != this.us
        this.band = band
        this.nets = nets.filter { it.band == band }
        this.mySsids = mySsids
        this.best = best
        this.us = us
        this.emptyText = emptyText
        val newSegments = computeSegments()
        if (layoutChanged || newSegments != segments) {
            segments = newSegments
            requestLayout()
        }
        invalidate()
    }

    private fun computeSegments(): List<IntRange> {
        val maxHigh = nets.maxOfOrNull { it.highFreq } ?: 0
        return when (band) {
            Band.GHZ_2_4 -> listOf(2400..2495)
            Band.GHZ_5 -> listOf(5150..5350, 5470..(if (us || maxHigh > 5730) 5850 else 5730))
            Band.GHZ_6 -> listOf(5925..(if (us) 7125 else max(6425, (maxHigh + 20).coerceAtMost(7125))))
        }
    }

    private val minPxPerMhz get() = if (band == Band.GHZ_2_4) 2.6f * d else 1.15f * d
    private val gap get() = 16f * d
    private val padSide get() = 10f * d
    private fun totalMhz() = segments.sumOf { it.last - it.first }.coerceAtLeast(1)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val need = (2 * padSide + gap * (segments.size - 1) + totalMhz() * minPxPerMhz).toInt()
        val mode = MeasureSpec.getMode(widthMeasureSpec)
        val size = MeasureSpec.getSize(widthMeasureSpec)
        val w = if (mode == MeasureSpec.UNSPECIFIED) need else max(size, need)
        val h = resolveSize((220 * d).toInt(), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    private fun ppm(): Float = (width - 2 * padSide - gap * (segments.size - 1)) / totalMhz()

    private fun x(freq: Float): Float {
        var x0 = padSide
        val p = ppm()
        for ((i, s) in segments.withIndex()) {
            if (freq <= s.last || i == segments.lastIndex) {
                return x0 + (freq.coerceIn(s.first.toFloat(), s.last.toFloat()) - s.first) * p
            }
            x0 += (s.last - s.first) * p + gap
        }
        return x0
    }

    private fun y(dbm: Float): Float {
        val top = padTop(d)
        val bottom = height - padBottom(d)
        val t = ((TOP_DBM - dbm) / (TOP_DBM - BOTTOM_DBM)).coerceIn(0f, 1f)
        return top + t * (bottom - top)
    }

    private fun inSegments(f: Int) = segments.any { f in it }

    private fun labelChannels(): List<Int> = when (band) {
        Band.GHZ_2_4 -> (1..13).toList()
        Band.GHZ_5 -> ((36..64 step 4) + (100..144 step 4) + (149..165 step 4))
            .filter { inSegments(WifiMath.freqOf(band, it)) }
        Band.GHZ_6 -> (1..233 step 4).filter { inSegments(WifiMath.freqOf(band, it)) }
    }

    override fun onDraw(c: Canvas) {
        val top = padTop(d)
        val bottom = height - padBottom(d)

        var db = TOP_DBM
        while (db >= BOTTOM_DBM) {
            val yy = y(db)
            c.drawLine(padSide, yy, width - padSide, yy, gridPaint)
            db -= 10f
        }

        val chans = labelChannels()
        val stepMhz = if (band == Band.GHZ_2_4) 5 else 20
        val every = max(1, ceil((axisText.measureText("165") + 6 * d) / (stepMhz * ppm())).toInt())
        chans.forEachIndexed { i, ch ->
            val xx = x(WifiMath.freqOf(band, ch).toFloat())
            c.drawLine(xx, top, xx, bottom, tickPaint)
            if (i % every == 0) c.drawText("$ch", xx, height - 8 * d, axisText)
        }

        best?.let { b ->
            val l = x(b.lowFreq.toFloat())
            val r = x(b.highFreq.toFloat())
            c.drawRect(l, top, r, bottom, bestPaint)
            c.drawText("best", (l + r) / 2, top - 8 * d, bestText)
        }

        if (nets.isEmpty()) {
            if (emptyText.isNotEmpty()) c.drawText(emptyText, width / 2f, (top + bottom) / 2, emptyPaint)
            return
        }

        fun isMine(n: WifiNet) = n.ssid.isNotEmpty() && n.ssid in mySsids
        // Weak first, strong on top, own network last (always visible).
        val order = nets.sortedWith(compareBy<WifiNet>({ isMine(it) }, { it.level }))
        for (n in order) {
            val mine = isMine(n)
            val col = if (mine) MINE_COLOR else colorFor(n)
            val xl = x(n.lowFreq.toFloat())
            val xr = x(n.highFreq.toFloat())
            val w = xr - xl
            val yt = y(n.level.toFloat())
            path.reset()
            path.moveTo(xl, bottom)
            path.cubicTo(xl + w * 0.06f, yt, xl + w * 0.14f, yt, xl + w * 0.22f, yt)
            path.lineTo(xr - w * 0.22f, yt)
            path.cubicTo(xr - w * 0.14f, yt, xr - w * 0.06f, yt, xr, bottom)
            fillPaint.color = ColorUtils.setAlphaComponent(col, if (mine) 0x60 else 0x30)
            c.drawPath(path, fillPaint)
            strokePaint.color = col
            strokePaint.strokeWidth = (if (mine) 3.5f else 1.8f) * d
            c.drawPath(path, strokePaint)
        }

        // Labels: own network and strongest first, skip ones that would overlap.
        val placed = ArrayList<RectF>()
        for (n in order.asReversed()) {
            val mine = isMine(n)
            val name = n.displayName.let { if (it.length > 18) it.take(17) + "…" else it }
            val text = if (mine) "★ $name" else name
            labelPaint.typeface = if (mine) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            labelPaint.color = if (mine) ColorUtils.blendARGB(MINE_COLOR, onSurface, 0.25f)
            else ColorUtils.blendARGB(colorFor(n), onSurface, 0.35f)
            val tw = labelPaint.measureText(text)
            val th = labelPaint.textSize
            val cx = x(n.centerFreq.toFloat()).coerceIn(tw / 2 + 2 * d, width - tw / 2 - 2 * d)
            val base = y(n.level.toFloat()) - 4 * d
            val rect = RectF(cx - tw / 2, base - th, cx + tw / 2, base + 3 * d)
            var tries = 0
            while (placed.any { RectF.intersects(it, rect) } && tries < 4) {
                rect.offset(0f, th + 3 * d)
                tries++
            }
            if (tries >= 4 && !mine) continue
            if (rect.bottom > bottom) continue
            placed += rect
            c.drawText(text, cx, rect.bottom - 3 * d, labelPaint)
        }
    }
}

/** Fixed dBm scale to the left of the scrolling channel graph. */
class DbmAxisView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@DbmAxisView, com.google.android.material.R.attr.colorOnSurfaceVariant, Color.DKGRAY)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics)
        textAlign = Paint.Align.RIGHT
    }

    override fun onDraw(c: Canvas) {
        val top = ChannelGraphView.padTop(d)
        val bottom = height - ChannelGraphView.padBottom(d)
        var db = ChannelGraphView.TOP_DBM
        while (db >= ChannelGraphView.BOTTOM_DBM) {
            val t = (ChannelGraphView.TOP_DBM - db) / (ChannelGraphView.TOP_DBM - ChannelGraphView.BOTTOM_DBM)
            c.drawText(db.toInt().toString(), width - 4 * d, top + t * (bottom - top) + paint.textSize / 3, paint)
            db -= 10f
        }
        c.drawText("dBm", width - 4 * d, top - 10 * d, paint)
    }
}
