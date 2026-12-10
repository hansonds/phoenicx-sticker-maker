package org.phoenicx.stickermaker

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.icu.text.BreakIterator
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** Look and feel shared by all screens. */
object Ui {
    val BG = Color.parseColor("#0D0E12")
    val SURFACE = Color.parseColor("#16181E")
    val SURFACE2 = Color.parseColor("#20232B")
    val STROKE = Color.parseColor("#2B2F39")
    val ACCENT = Color.parseColor("#7C4DFF")
    val ACCENT_SOFT = Color.parseColor("#2A2148")
    val ACCENT_LIGHT = Color.parseColor("#B79CFF")
    val FIRE = Color.parseColor("#FF6B3D")
    val TEXT = Color.parseColor("#F4F5F8")
    val MUTED = Color.parseColor("#9AA1AE")
    val GREEN = Color.parseColor("#25D366")
    val RED = Color.parseColor("#FF4D5E")

    // older names
    val CARD = SURFACE
    val CARD2 = SURFACE2

    val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    val BOLD: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density + 0.5f).toInt()

    fun round(c: Context, color: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(c, r).toFloat()
        if (stroke != 0) setStroke(dp(c, 1), stroke)
    }

    fun gradient(c: Context, r: Int, vararg colors: Int) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(c, r).toFloat()
        }

    fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** Background with a touch ripple. */
    fun pressable(c: Context, bg: Drawable, r: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), bg, round(c, Color.WHITE, r))

    fun label(c: Context, s: String, sp: Float = 14f, color: Int = TEXT, bold: Boolean = false) =
        TextView(c).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) typeface = MEDIUM
            setLineSpacing(0f, 1.12f)
        }

    fun title(c: Context, s: String, sp: Float = 17f) = label(c, s, sp, TEXT).apply { typeface = BOLD }

    fun icon(c: Context, res: Int, sizeDp: Int, tint: Int = TEXT) = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp))
    }

    /**
     * A full-width action button with an optional icon.
     * style: 0 = primary (purple), 1 = secondary (grey), 2 = WhatsApp green, 3 = fire gradient
     */
    fun action(c: Context, text: String, iconRes: Int = 0, style: Int = 0, onClick: () -> Unit): LinearLayout {
        val bg: Drawable = when (style) {
            1 -> round(c, SURFACE2, 14, STROKE)
            2 -> round(c, GREEN, 14)
            3 -> gradient(c, 14, ACCENT, Color.parseColor("#B04BFF"), FIRE)
            else -> round(c, ACCENT, 14)
        }
        val fg = if (style == 2) Color.parseColor("#05210F") else Color.WHITE
        return LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pressable(c, bg, 14)
            isClickable = true
            isFocusable = true
            setPadding(dp(c, 16), 0, dp(c, 16), 0)
            if (iconRes != 0) {
                addView(icon(c, iconRes, 20, fg).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(c, 20), dp(c, 20)).apply { rightMargin = dp(c, 10) }
                })
            }
            addView(label(c, text, 15f, fg).apply { typeface = MEDIUM; gravity = Gravity.CENTER })
            setOnClickListener { onClick() }
        }
    }

    fun setEnabled(v: View, on: Boolean) {
        v.isEnabled = on
        v.alpha = if (on) 1f else 0.45f
    }

    /** Old style plain button (still used for small places). */
    fun button(c: Context, s: String, primary: Boolean = true, onClick: () -> Unit) = Button(c).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        typeface = MEDIUM
        setTextColor(Color.WHITE)
        background = pressable(c, if (primary) round(c, ACCENT, 14) else round(c, SURFACE2, 14, STROKE), 14)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    /** Compact chip button for toolbars. */
    fun small(c: Context, s: String, iconRes: Int = 0, onClick: () -> Unit): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = pressable(c, round(c, SURFACE2, 20, STROKE), 20)
            isClickable = true
            setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
            if (iconRes != 0) addView(icon(c, iconRes, 16, TEXT).apply {
                layoutParams = LinearLayout.LayoutParams(dp(c, 16), dp(c, 16)).apply {
                    if (s.isNotEmpty()) rightMargin = dp(c, 6)
                }
            })
            if (s.isNotEmpty()) addView(label(c, s, 13f, TEXT).apply { typeface = MEDIUM })
            setOnClickListener { onClick() }
        }

    /** Round icon button. */
    fun roundButton(c: Context, iconRes: Int, sizeDp: Int, bg: Int, tint: Int = Color.WHITE, onClick: () -> Unit) =
        FrameLayout(c).apply {
            background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), circle(bg), circle(Color.WHITE))
            isClickable = true
            val s = (sizeDp * 0.5f).toInt()
            addView(icon(c, iconRes, s, tint), FrameLayout.LayoutParams(dp(c, s), dp(c, s), Gravity.CENTER))
            setOnClickListener { onClick() }
        }

    /** Rounded panel. */
    fun card(c: Context, padDp: Int = 16): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        background = round(c, SURFACE, 18, STROKE)
        setPadding(dp(c, padDp), dp(c, padDp), dp(c, padDp), dp(c, padDp))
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

    fun secs(ms: Long) = "%.1f s".format(ms / 1000f)
}
