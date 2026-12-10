package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.icu.text.BreakIterator
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** Small helpers shared by the screens. */
object Ui {
    val BG = Color.parseColor("#101114")
    val CARD = Color.parseColor("#1B1D23")
    val CARD2 = Color.parseColor("#2A2D36")
    val ACCENT = Color.parseColor("#7C4DFF")
    val MUTED = Color.parseColor("#9AA0A6")

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun round(c: Context, color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, r).toFloat()
    }

    fun label(c: Context, s: String, sp: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    fun button(c: Context, s: String, primary: Boolean = true, onClick: () -> Unit) = Button(c).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        background = round(c, if (primary) ACCENT else CARD2, 12)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    /** Compact button for toolbars. */
    fun small(c: Context, s: String, onClick: () -> Unit) = Button(c).apply {
        text = s
        isAllCaps = false
        textSize = 13f
        setTextColor(Color.WHITE)
        background = round(c, CARD2, 10)
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        setPadding(dp(c, 12), dp(c, 8), dp(c, 12), dp(c, 8))
        setOnClickListener { onClick() }
    }

    fun lp(c: Context, w: Int, h: Int, top: Int = 0) =
        LinearLayout.LayoutParams(w, h).apply { topMargin = dp(c, top) }

    fun animated(f: File): Drawable? = try {
        val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(f))
        if (d is AnimatedImageDrawable) {
            d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            d.start()
        }
        d
    } catch (e: Exception) {
        null
    }

    /** WhatsApp wants 1-3 emoji, comma separated. */
    fun cleanEmoji(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return "😀"
        val out = ArrayList<String>()
        val bi = BreakIterator.getCharacterInstance()
        bi.setText(s)
        var start = bi.first()
        var end = bi.next()
        while (end != BreakIterator.DONE && out.size < 3) {
            val g = s.substring(start, end)
            if (g.isNotBlank() && !g.all { it.isLetterOrDigit() }) out.add(g)
            start = end
            end = bi.next()
        }
        return if (out.isEmpty()) "😀" else out.joinToString(",")
    }

    fun fmtTime(ms: Long, withTenths: Boolean = true): String {
        val t = if (ms < 0) 0 else ms
        val m = t / 60000
        val s = (t / 1000) % 60
        val tenth = (t / 100) % 10
        return if (withTenths) "%d:%02d.%d".format(m, s, tenth) else "%d:%02d".format(m, s)
    }
}
