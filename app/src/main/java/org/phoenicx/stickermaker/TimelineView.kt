package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Timeline with video thumbnails.
 *  - drag the two purple handles to choose the part you want
 *  - pinch (or use the buttons) to zoom the time axis in and out
 *  - drag the strip to scroll, tap it or drag on the ruler to move the playhead
 */
class TimelineView(ctx: Context) : View(ctx) {

    var duration = 1L
    var winStart = 0L
    var winEnd = 1L
    var trimStart = 0L
    var trimEnd = 1L
    var playhead = 0L
    var maxLen = 10_000L
    var minLen = 300L

    var onTrim: ((Long, Long, Boolean) -> Unit)? = null
    var onSeek: ((Long) -> Unit)? = null
    var onWindow: (() -> Unit)? = null

    var thumbs: List<Pair<Long, Bitmap>> = emptyList()
    var thumbSlotMs = 1L

    private val d = ctx.resources.displayMetrics.density
    private val rulerH = 24 * d
    private val handleW = 16 * d

    private val bgPaint = Paint().apply { color = Color.parseColor("#1B1D23") }
    private val dimPaint = Paint().apply { color = Color.parseColor("#B8101114") }
    private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.ACCENT }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val tickPaint = Paint().apply {
        color = Color.parseColor("#6B7078")
        strokeWidth = 1 * d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#9AA0A6")
        textSize = 10 * d
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val dst = RectF()

    private var mode = 0 // 1 start handle, 2 end handle, 3 scrub, 4 pan
    private var lastX = 0f
    private var moved = 0f

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            if (width == 0) return true
            val focusT = tAt(det.focusX)
            val frac = det.focusX / width
            val span = (winEnd - winStart).toDouble()
            val newSpan = (span / det.scaleFactor).coerceIn(min(500.0, duration.toDouble()), duration.toDouble())
            val ns = (focusT - frac * newSpan).toLong().coerceIn(0L, max(0L, duration - newSpan.toLong()))
            winStart = ns
            winEnd = ns + newSpan.toLong()
            windowChanged()
            return true
        }
    })

    private fun windowChanged() {
        invalidate()
        onWindow?.invoke()
    }

    private fun span() = max(1L, winEnd - winStart)
    fun xAt(t: Long): Float = (t - winStart).toFloat() / span() * width
    fun tAt(x: Float): Long = (winStart + (x / max(1, width)) * span()).toLong().coerceIn(0L, duration)

    // ---- zoom buttons

    fun zoomAround(centerT: Long, factor: Float) {
        val newSpan = (span() / factor.toDouble()).coerceIn(min(500.0, duration.toDouble()), duration.toDouble())
        val ns = (centerT - newSpan / 2).toLong().coerceIn(0L, max(0L, duration - newSpan.toLong()))
        winStart = ns
        winEnd = ns + newSpan.toLong()
        windowChanged()
    }

    fun showAll() {
        winStart = 0
        winEnd = duration
        windowChanged()
    }

    fun showSelection() {
        val len = max(trimEnd - trimStart, 500L)
        val margin = len / 5
        val s = max(0L, trimStart - margin)
        val e = min(duration, trimEnd + margin)
        winStart = s
        winEnd = max(e, s + 500L).coerceAtMost(duration)
        windowChanged()
    }

    // ---- touch

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w), (100 * d).toInt())
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        if (scaler.isInProgress) {
            mode = 0
            return true
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x
                moved = 0f
                val xs = xAt(trimStart)
                val xe = xAt(trimEnd)
                val ds = abs(e.x - (xs - handleW / 2))
                val de = abs(e.x - (xe + handleW / 2))
                mode = when {
                    e.y <= rulerH -> 3
                    ds < handleW * 1.5f && ds <= de -> 1
                    de < handleW * 1.5f -> 2
                    else -> 4
                }
                if (mode == 3) scrub(e.x)
            }
            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount == 1) {
                    moved += abs(e.x - lastX)
                    when (mode) {
                        1 -> moveStart(tAt(e.x + handleW / 2))
                        2 -> moveEnd(tAt(e.x - handleW / 2))
                        3 -> scrub(e.x)
                        4 -> {
                            pan(e.x - lastX)
                        }
                    }
                    lastX = e.x
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> mode = 0
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == 1 || mode == 2) onTrim?.invoke(trimStart, trimEnd, true)
                if (mode == 4 && moved < 8 * d) scrub(e.x)
                mode = 0
            }
        }
        return true
    }

    private fun scrub(x: Float) {
        playhead = tAt(x)
        invalidate()
        onSeek?.invoke(playhead)
    }

    private fun pan(dx: Float) {
        if (width == 0) return
        val dt = (-dx / width * span()).toLong()
        val s = span()
        val ns = (winStart + dt).coerceIn(0L, max(0L, duration - s))
        if (ns != winStart) {
            winStart = ns
            winEnd = ns + s
            windowChanged()
        }
    }

    private fun moveStart(t: Long) {
        val s = t.coerceIn(0L, max(0L, trimEnd - minLen))
        if (trimEnd - s > maxLen) trimEnd = s + maxLen
        trimStart = s
        invalidate()
        onTrim?.invoke(trimStart, trimEnd, false)
    }

    private fun moveEnd(t: Long) {
        val e = t.coerceIn(min(duration, trimStart + minLen), duration)
        if (e - trimStart > maxLen) trimStart = e - maxLen
        trimEnd = e
        invalidate()
        onTrim?.invoke(trimStart, trimEnd, false)
    }

    // ---- drawing

    private fun fmt(t: Long, step: Long): String {
        val m = t / 60000
        val s = (t / 1000) % 60
        return if (step < 1000) "%d:%02d.%d".format(m, s, (t / 100) % 10) else "%d:%02d".format(m, s)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = rulerH
        val bottom = h - 4 * d

        c.drawRect(0f, top, w, bottom, bgPaint)

        for ((t, bmp) in thumbs) {
            val x0 = xAt(t - thumbSlotMs / 2)
            val x1 = xAt(t + thumbSlotMs / 2)
            if (x1 < 0 || x0 > w) continue
            dst.set(x0, top, x1, bottom)
            c.drawBitmap(bmp, null, dst, null)
        }

        // ruler
        val steps = longArrayOf(
            100, 200, 500, 1000, 2000, 5000, 10000, 15000, 30000,
            60000, 120000, 300000, 600000, 1800000
        )
        val sp = span()
        val step = steps.firstOrNull { sp / it <= 8 } ?: 1800000L
        var t = (winStart / step) * step
        while (t <= winEnd) {
            val x = xAt(t)
            if (x in 0f..w) {
                c.drawLine(x, rulerH - 8 * d, x, rulerH, tickPaint)
                c.drawText(fmt(t, step), x + 3 * d, rulerH - 10 * d, textPaint)
            }
            t += step
        }

        // dim outside the chosen part
        val xs = xAt(trimStart)
        val xe = xAt(trimEnd)
        if (xs > 0) c.drawRect(0f, top, min(xs, w), bottom, dimPaint)
        if (xe < w) c.drawRect(max(xe, 0f), top, w, bottom, dimPaint)

        // selection frame + handles
        c.drawRect(xs, top, xe, top + 3 * d, accent)
        c.drawRect(xs, bottom - 3 * d, xe, bottom, accent)
        drawHandle(c, xs - handleW, top, xs, bottom)
        drawHandle(c, xe, top, xe + handleW, bottom)

        // playhead
        val xp = xAt(playhead)
        if (xp in 0f..w) c.drawRect(xp - d, 0f, xp + d, h, headPaint)
    }

    private fun drawHandle(c: Canvas, l: Float, t: Float, r: Float, b: Float) {
        dst.set(l, t, r, b)
        c.drawRoundRect(dst, 4 * d, 4 * d, accent)
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        c.drawRoundRect(cx - 1.5f * d, cy - 9 * d, cx + 1.5f * d, cy + 9 * d, d, d, gripPaint)
    }
}
