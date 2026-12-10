package org.phoenicx.stickermaker

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The sticker editor: preview with pinch-zoom, frame shapes, zoomable timeline, export.
 */
class EditorView(
    private val act: Activity,
    private val uri: Uri,
    private val info: VideoInfo,
    private val onBack: () -> Unit,
    private val onSave: (File, String, Bitmap) -> Unit
) : ScrollView(act) {

    private val handler = Handler(Looper.getMainLooper())

    private var trimStart = 0L
    private var trimEnd = min(info.durationMs, 6000L)
    private var fps = 15
    private var shape = Shape.SQUARE

    @Volatile
    private var cancelled = false
    private var encoding = false
    private var userPlaying = true
    private var released = false
    private var thumbGen = 0

    private lateinit var crop: CropFrame
    private lateinit var timeline: TimelineView
    private lateinit var timeLabel: TextView
    private lateinit var trimLabel: TextView
    private lateinit var playBtn: Button
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var resultBox: LinearLayout
    private lateinit var createBtn: Button
    private lateinit var emojiEdit: EditText

    private fun dp(v: Int) = Ui.dp(act, v)

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val p = crop.player
            if (p.prepared) {
                val pos = p.position().toLong()
                if (userPlaying && !encoding) {
                    if (pos >= trimEnd || pos < trimStart - 400) p.seek(trimStart)
                    if (!p.playing) p.play()
                } else if (p.playing) {
                    p.pause()
                }
                timeline.playhead = pos
                timeline.invalidate()
                timeLabel.text = Ui.fmtTime(pos) + " / " + Ui.fmtTime(info.durationMs)
            }
            handler.postDelayed(this, 50)
        }
    }

    private val thumbRunnable = Runnable { loadThumbs(++thumbGen) }

    init {
        setBackgroundColor(Ui.BG)
        isFillViewport = true

        val col = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

        // header
        col.addView(LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.label(act, "←  Back", 15f, Ui.ACCENT, bold = true).apply {
                setPadding(0, dp(4), dp(16), dp(4))
                setOnClickListener { onBack() }
            })
            addView(Ui.label(act, "New sticker", 20f, bold = true))
        })

        // preview
        val side = resources.displayMetrics.widthPixels - dp(32)
        crop = CropFrame(act, side, info.width, info.height)
        col.addView(crop, Ui.lp(act, side, side, 12))
        crop.player.onPrepared = {
            crop.player.seek(trimStart)
            if (userPlaying) crop.player.play()
        }
        crop.player.load(uri)

        col.addView(Ui.label(act, "Pinch to zoom, drag to move the video inside the frame.", 12f, Ui.MUTED), Ui.lp(act, -2, -2, 6))

        // play + zoom row
        val row1 = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        playBtn = Ui.small(act, "⏸  Pause") {
            userPlaying = !userPlaying
            playBtn.text = if (userPlaying) "⏸  Pause" else "▶  Play"
        }
        row1.addView(playBtn)
        timeLabel = Ui.label(act, "0:00.0 / " + Ui.fmtTime(info.durationMs), 12f, Ui.MUTED).apply {
            setPadding(dp(10), 0, 0, 0)
        }
        row1.addView(timeLabel, LinearLayout.LayoutParams(0, -2, 1f))
        row1.addView(Ui.small(act, "−") { crop.zoomBy(1 / 1.2f) })
        row1.addView(Ui.small(act, "+") { crop.zoomBy(1.2f) }, Ui.lp(act, -2, -2).apply { leftMargin = dp(6) })
        row1.addView(Ui.small(act, "Reset") { crop.reset() }, Ui.lp(act, -2, -2).apply { leftMargin = dp(6) })
        col.addView(row1, Ui.lp(act, -1, -2, 10))

        // timeline
        col.addView(Ui.label(act, "Timeline", 13f, Ui.MUTED), Ui.lp(act, -2, -2, 18))
        timeline = TimelineView(act).apply {
            duration = info.durationMs
            winStart = 0
            winEnd = info.durationMs
            trimStart = this@EditorView.trimStart
            trimEnd = this@EditorView.trimEnd
            minLen = min(300L, info.durationMs)
            maxLen = StickerEncoder.MAX_LEN_MS
        }
        timeline.onTrim = { s, e, done ->
            trimStart = s
            trimEnd = e
            updateTrimLabel()
            if (done) crop.player.seek(trimStart)
        }
        timeline.onSeek = { t -> crop.player.seek(t) }
        timeline.onWindow = { scheduleThumbs() }
        col.addView(timeline, Ui.lp(act, -1, -2, 4))

        val row2 = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(Ui.small(act, "Zoom −") { timeline.zoomAround(mid(), 1 / 1.6f) })
        row2.addView(Ui.small(act, "Zoom +") { timeline.zoomAround(mid(), 1.6f) }, Ui.lp(act, -2, -2).apply { leftMargin = dp(6) })
        row2.addView(Ui.small(act, "Selection") { timeline.showSelection() }, Ui.lp(act, -2, -2).apply { leftMargin = dp(6) })
        row2.addView(Ui.small(act, "Whole video") { timeline.showAll() }, Ui.lp(act, -2, -2).apply { leftMargin = dp(6) })
        col.addView(HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            addView(row2)
        }, Ui.lp(act, -1, -2, 8))

        trimLabel = Ui.label(act, "", 13f, Color.WHITE)
        col.addView(trimLabel, Ui.lp(act, -2, -2, 8))
        col.addView(
            Ui.label(act, "Drag the purple handles to pick the part. Pinch the timeline to zoom it. A sticker can be up to 10 seconds.", 12f, Ui.MUTED),
            Ui.lp(act, -2, -2, 2)
        )
        updateTrimLabel()

        // shapes
        col.addView(Ui.label(act, "Frame shape", 13f, Ui.MUTED), Ui.lp(act, -2, -2, 18))
        val shapeRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val icons = ArrayList<ShapeIconView>()
        for (sh in Shape.values()) {
            val iv = ShapeIconView(act, sh).apply {
                background = Ui.round(act, Ui.CARD, 10)
                selectedShape = sh == shape
                setOnClickListener {
                    shape = sh
                    crop.overlay.shape = sh
                    icons.forEach { it.selectedShape = it.shape == sh }
                }
            }
            icons.add(iv)
            shapeRow.addView(iv, LinearLayout.LayoutParams(dp(52), dp(52)).apply { rightMargin = dp(8) })
        }
        col.addView(HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            addView(shapeRow)
        }, Ui.lp(act, -1, -2, 6))

        // frame rate
        col.addView(Ui.label(act, "Frame rate (lower = smaller file)", 13f, Ui.MUTED), Ui.lp(act, -2, -2, 16))
        val fpsGroup = RadioGroup(act).apply { orientation = RadioGroup.HORIZONTAL }
        val fpsButtons = listOf(10, 15, 20).map { f ->
            RadioButton(act).apply {
                text = "$f fps"
                id = View.generateViewId()
                tag = f
                setTextColor(Color.WHITE)
                buttonTintList = ColorStateList.valueOf(Ui.ACCENT)
            }
        }
        fpsButtons.forEach { fpsGroup.addView(it) }
        fpsGroup.check(fpsButtons[1].id)
        fpsGroup.setOnCheckedChangeListener { _, id ->
            fps = fpsButtons.first { it.id == id }.tag as Int
        }
        col.addView(fpsGroup, Ui.lp(act, -1, -2, 0))

        // emoji
        col.addView(Ui.label(act, "Emoji for this sticker", 13f, Ui.MUTED), Ui.lp(act, -2, -2, 14))
        emojiEdit = EditText(act).apply {
            setText("😀")
            setTextColor(Color.WHITE)
            setSingleLine()
            textSize = 20f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = Ui.round(act, Ui.CARD, 10)
        }
        col.addView(emojiEdit, Ui.lp(act, dp(120), -2, 4))

        // create
        status = Ui.label(act, "", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
        }
        resultBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        createBtn = Ui.button(act, "Create sticker") { createSticker() }
        col.addView(createBtn, Ui.lp(act, -1, dp(52), 22))
        col.addView(bar, Ui.lp(act, -1, -2, 8))
        col.addView(status, Ui.lp(act, -1, -2, 6))
        col.addView(resultBox, Ui.lp(act, -1, -2, 8))

        addView(col)
        handler.post(tick)
        handler.postDelayed(thumbRunnable, 500)
    }

    private fun mid() = (trimStart + trimEnd) / 2

    private fun updateTrimLabel() {
        trimLabel.text = "Selected  ${Ui.fmtTime(trimStart)}  →  ${Ui.fmtTime(trimEnd)}    (${"%.1f".format((trimEnd - trimStart) / 1000.0)} s)"
    }

    // ------------------------------------------------------------ thumbnails

    private fun scheduleThumbs() {
        handler.removeCallbacks(thumbRunnable)
        handler.postDelayed(thumbRunnable, 250)
    }

    private fun loadThumbs(gen: Int) {
        if (released) return
        val tw = timeline.width
        if (tw <= 0) {
            handler.postDelayed(thumbRunnable, 200)
            return
        }
        val ws = timeline.winStart
        val we = timeline.winEnd
        val thumbH = dp(70)
        val aspect = info.width.toFloat() / info.height
        val thumbW = max(40, (thumbH * aspect).toInt())
        val n = ceil(tw.toDouble() / thumbW).toInt().coerceIn(3, 16)
        val slot = max(1L, (we - ws) / n)
        Thread {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(act, uri)
                val out = ArrayList<Pair<Long, Bitmap>>()
                for (i in 0 until n) {
                    if (gen != thumbGen || released) return@Thread
                    val t = ws + slot * i + slot / 2
                    val b = mmr.getScaledFrameAtTime(
                        t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, thumbW, thumbH
                    ) ?: continue
                    out.add(t to b)
                }
                handler.post {
                    if (gen == thumbGen && !released) {
                        timeline.thumbs = out
                        timeline.thumbSlotMs = slot
                        timeline.invalidate()
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }.start()
    }

    // ---------------------------------------------------------------- export

    private fun createSticker() {
        if (encoding) return
        encoding = true
        cancelled = false
        createBtn.isEnabled = false
        resultBox.visibility = View.GONE
        resultBox.removeAllViews()
        bar.visibility = View.VISIBLE
        bar.progress = 0
        status.text = "Starting…"

        val s = trimStart
        val e = trimEnd
        val useFps = fps
        val z = crop.zoom
        val x = crop.tx
        val y = crop.ty
        val sh = shape

        Thread {
            try {
                val r = StickerEncoder.encode(
                    act, uri, s, e, useFps, z, x, y, sh,
                    progress = { msg, pct -> handler.post { status.text = msg; bar.progress = pct } },
                    cancelled = { cancelled }
                )
                handler.post {
                    encoding = false
                    createBtn.isEnabled = true
                    bar.visibility = View.GONE
                    status.text = "Done  ·  ${r.bytes / 1024} KB  ·  ${r.frames} frames"
                    showResult(r)
                }
            } catch (c: StickerEncoder.Cancelled) {
                encoding = false
            } catch (t: Throwable) {
                handler.post {
                    encoding = false
                    createBtn.isEnabled = true
                    bar.visibility = View.GONE
                    status.text = "Failed: ${t.message ?: t.javaClass.simpleName}"
                }
            }
        }.start()
    }

    private fun showResult(r: StickerEncoder.Result) {
        resultBox.removeAllViews()
        val size = dp(220)
        resultBox.addView(ImageView(act).apply {
            background = Ui.round(act, Ui.CARD, 14)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setImageDrawable(Ui.animated(r.file))
        }, LinearLayout.LayoutParams(size, size))

        resultBox.addView(Ui.button(act, "Save to pack") {
            onSave(r.file, Ui.cleanEmoji(emojiEdit.text.toString()), r.thumb)
        }, Ui.lp(act, -1, dp(52), 12))
        resultBox.addView(Ui.button(act, "Discard", primary = false) {
            resultBox.removeAllViews()
            resultBox.visibility = View.GONE
        }, Ui.lp(act, -1, dp(48), 8))
        resultBox.visibility = View.VISIBLE
    }

    // ------------------------------------------------------------- lifecycle

    fun pausePlayback() {
        crop.player.pause()
    }

    fun release() {
        released = true
        cancelled = true
        handler.removeCallbacksAndMessages(null)
        crop.player.releasePlayer()
    }
}
