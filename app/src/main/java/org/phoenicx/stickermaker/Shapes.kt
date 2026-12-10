package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Frames (masks) a sticker can be cut into. */
enum class Shape(val title: String) {
    SQUARE("Square"),
    ROUNDED("Rounded"),
    CIRCLE("Circle"),
    TRIANGLE("Triangle"),
    DIAMOND("Diamond"),
    HEXAGON("Hexagon"),
    STAR("Star"),
    HEART("Heart"),
    CLOUD("Cloud"),
    FLOWER("Flower");

    /** True when the shape is the whole square, so no mask is needed. */
    val isFull: Boolean get() = this == SQUARE

    /** The shape as a path scaled to a size x size canvas. */
    fun path(size: Float): Path {
        val p = unit()
        val m = Matrix()
        m.setScale(size, size)
        p.transform(m)
        return p
    }

    private fun unit(): Path = when (this) {
        SQUARE -> Path().apply { addRect(0f, 0f, 1f, 1f, Path.Direction.CW) }
        ROUNDED -> Path().apply { addRoundRect(0f, 0f, 1f, 1f, 0.2f, 0.2f, Path.Direction.CW) }
        CIRCLE -> Path().apply { addOval(0f, 0f, 1f, 1f, Path.Direction.CW) }
        TRIANGLE -> fit(poly(0.5f, 0f, 1f, 0.88f, 0f, 0.88f))
        DIAMOND -> poly(0.5f, 0f, 1f, 0.5f, 0.5f, 1f, 0f, 0.5f)
        HEXAGON -> fit(regular(6, 0.5f, 0.5f))
        STAR -> fit(star(5, 0.5f, 0.22f))
        HEART -> fit(Path().apply {
            moveTo(0.5f, 0.92f)
            cubicTo(0.1f, 0.62f, 0.0f, 0.32f, 0.2f, 0.14f)
            cubicTo(0.34f, 0.02f, 0.48f, 0.1f, 0.5f, 0.26f)
            cubicTo(0.52f, 0.1f, 0.66f, 0.02f, 0.8f, 0.14f)
            cubicTo(1.0f, 0.32f, 0.9f, 0.62f, 0.5f, 0.92f)
            close()
        })
        CLOUD -> fit(union(
            Path().apply { addCircle(0.28f, 0.6f, 0.18f, Path.Direction.CW) },
            Path().apply { addCircle(0.48f, 0.4f, 0.24f, Path.Direction.CW) },
            Path().apply { addCircle(0.72f, 0.52f, 0.2f, Path.Direction.CW) },
            Path().apply { addRoundRect(0.1f, 0.56f, 0.9f, 0.8f, 0.12f, 0.12f, Path.Direction.CW) }
        ))
        FLOWER -> fit(union(
            Path().apply { addCircle(0.5f, 0.5f, 0.2f, Path.Direction.CW) },
            *Array(5) { i ->
                val a = Math.toRadians(-90.0 + i * 72.0)
                Path().apply {
                    addCircle(
                        (0.5 + 0.25 * cos(a)).toFloat(), (0.5 + 0.25 * sin(a)).toFloat(),
                        0.2f, Path.Direction.CW
                    )
                }
            }
        ))
    }

    private fun poly(vararg v: Float): Path {
        val p = Path()
        p.moveTo(v[0], v[1])
        var i = 2
        while (i < v.size) {
            p.lineTo(v[i], v[i + 1])
            i += 2
        }
        p.close()
        return p
    }

    private fun regular(n: Int, r: Float, c: Float): Path {
        val p = Path()
        for (i in 0 until n) {
            val a = Math.toRadians(-90.0 + i * 360.0 / n)
            val x = (c + r * cos(a)).toFloat()
            val y = (c + r * sin(a)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }

    private fun star(points: Int, outer: Float, inner: Float): Path {
        val p = Path()
        for (i in 0 until points * 2) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.toRadians(-90.0 + i * 180.0 / points)
            val x = (0.5 + r * cos(a)).toFloat()
            val y = (0.5 + r * sin(a)).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
        return p
    }

    private fun union(first: Path, vararg rest: Path): Path {
        val r = Path()
        r.set(first)
        for (q in rest) r.op(q, Path.Op.UNION)
        return r
    }

    /** Scale a path so it fills the unit square (keeps proportions). */
    private fun fit(p: Path): Path {
        val b = RectF()
        p.computeBounds(b, true)
        val m = Matrix()
        m.setRectToRect(b, RectF(0.03f, 0.03f, 0.97f, 0.97f), Matrix.ScaleToFit.CENTER)
        val out = Path()
        p.transform(m, out)
        return out
    }
}

/** Small icon in the shape picker. */
class ShapeIconView(ctx: Context, val shape: Shape) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var selectedShape = false
        set(v) {
            field = v
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        val pad = 6 * resources.displayMetrics.density
        val s = min(width, height) - pad * 2
        paint.color = if (selectedShape) Ui.ACCENT else Color.parseColor("#C9CDD3")
        c.save()
        c.translate(pad, pad)
        c.drawPath(shape.path(s), paint)
        c.restore()
    }
}

/** Dims the part of the preview that will be cut away by the chosen shape. */
class ShapeOverlayView(ctx: Context) : View(ctx) {
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B0000000") }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * resources.displayMetrics.density
    }

    var shape: Shape = Shape.SQUARE
        set(v) {
            field = v
            invalidate()
        }

    override fun onDraw(c: Canvas) {
        if (shape.isFull) return
        val s = min(width, height).toFloat()
        val p = shape.path(s)
        p.fillType = Path.FillType.INVERSE_WINDING
        c.drawPath(p, dim)
        p.fillType = Path.FillType.WINDING
        c.drawPath(p, line)
    }
}
