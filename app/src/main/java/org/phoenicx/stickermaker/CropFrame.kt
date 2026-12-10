package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The square preview. Pinch to zoom the video, drag to move it.
 * Positions are kept in sticker pixels (the sticker canvas is 512 x 512),
 * so the encoder can reproduce exactly what is seen here.
 *
 * zoom = 1 means the video just covers the square.
 * tx / ty = how far the video centre is from the square centre.
 */
class CropFrame(ctx: Context, private val side: Int, vw: Int, vh: Int) : FrameLayout(ctx) {

    val player = VideoPlayerView(ctx)
    val overlay = ShapeOverlayView(ctx)

    var zoom = 1f
        private set
    var tx = 0f
        private set
    var ty = 0f
        private set

    private val k = side / 512f
    private val coverW: Float
    private val coverH: Float

    private var lastX = 0f
    private var lastY = 0f

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val nz = (zoom * d.scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
            val real = nz / zoom
            val fx = d.focusX / k - 256f
            val fy = d.focusY / k - 256f
            tx = fx - (fx - tx) * real
            ty = fy - (fy - ty) * real
            zoom = nz
            applyTransform()
            return true
        }
    })

    init {
        val s = 512f / min(vw, vh)
        coverW = vw * s
        coverH = vh * s
        setBackgroundColor(Color.parseColor("#0A0B0E"))
        clipChildren = true
        addView(
            player,
            LayoutParams((coverW * k).roundToInt(), (coverH * k).roundToInt(), Gravity.CENTER)
        )
        addView(overlay, LayoutParams(side, side))
        applyTransform()
    }

    /** Called whenever zoom or position changes. */
    var onChange: (() -> Unit)? = null

    fun setZoomValue(z: Float) {
        zoom = z.coerceIn(MIN_ZOOM, MAX_ZOOM)
        applyTransform()
    }

    fun center() {
        tx = 0f
        ty = 0f
        applyTransform()
    }

    fun zoomBy(f: Float) {
        zoom = (zoom * f).coerceIn(MIN_ZOOM, MAX_ZOOM)
        applyTransform()
    }

    fun reset() {
        zoom = 1f
        tx = 0f
        ty = 0f
        applyTransform()
    }

    private fun applyTransform() {
        val limX = coverW * zoom / 2f + 128f
        val limY = coverH * zoom / 2f + 128f
        tx = tx.coerceIn(-limX, limX)
        ty = ty.coerceIn(-limY, limY)
        player.scaleX = zoom
        player.scaleY = zoom
        player.translationX = tx * k
        player.translationY = ty * k
        onChange?.invoke()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.x
                lastY = e.y
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                val idx = if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                    if (e.actionIndex == 0) 1 else 0
                } else 0
                if (idx < e.pointerCount) {
                    lastX = e.getX(idx)
                    lastY = e.getY(idx)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (!scaler.isInProgress && e.pointerCount == 1) {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    if (abs(dx) > 0f || abs(dy) > 0f) {
                        tx += dx / k
                        ty += dy / k
                        applyTransform()
                    }
                    lastX = e.x
                    lastY = e.y
                }
            }
        }
        return true
    }

    companion object {
        const val MIN_ZOOM = 0.3f
        const val MAX_ZOOM = 10f
    }
}
