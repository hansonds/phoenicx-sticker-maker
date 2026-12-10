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
import android.view.ViewOutlineProvider
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.transformer.Transformer
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the editor needs from the activity that shows it. */
interface EditorHost {
    fun back()
    fun saveSticker(file: File, emoji: String, thumb: Bitmap)
    fun requestMic(cb: (Boolean) -> Unit)
    fun pickAudio(cb: (Uri?) -> Unit)
    fun shareClip(uri: Uri)
    fun openWhatsApp()
}

/**
 * The sticker editor: a fixed preview (pinch-zoom, drag) and four tool tabs:
 * Trim (zoomable timeline), Frame (shapes + zoom), Sound (original / mute / voice / file)
 * and Export (sound-sticker clip, or silent animated sticker for the pack).
 */
class EditorView(
    private val act: Activity,
    private val host: EditorHost,
    private val uri: Uri,
    private val info: VideoInfo
) : LinearLayout(act) {

    private val handler = Handler(Looper.getMainLooper())
    private val remote = RemoteMedia.isRemote(uri)

    private var trimStart = 0L
    private var trimEnd = min(info.durationMs, 5000L)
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
    private lateinit var lenLabel: TextView
    private lateinit var trimLabel: TextView
    private lateinit var playIcon: ImageView
    private lateinit var zoomBar: SeekBar
    private lateinit var zoomLabel: TextView
    private val shapeCells = ArrayList<Pair<Shape, LinearLayout>>()

    // tabs
    private val tabViews = ArrayList<LinearLayout>()
    private val panels = ArrayList<View>()

    // silent sticker export
    private lateinit var status: TextView
    private lateinit var bar: ProgressBar
    private lateinit var resultBox: LinearLayout
    private lateinit var createBtn: View
    private lateinit var emojiEdit: EditText
    private var fetcher: Transformer? = null

    // sound
    private enum class AudioMode { ORIGINAL, NONE, VOICE, FILE }

    private var audioMode = AudioMode.ORIGINAL
    private var keepOriginal = false
    private var pickedAudio: Uri? = null
    private val recorder = VoiceRecorder(act)
    private val audioPreview = AudioPreview(act)
    private var transformer: Transformer? = null
    private var exporting = false
    private val modeCards = ArrayList<Pair<AudioMode, LinearLayout>>()
    private lateinit var voiceBox: LinearLayout
    private lateinit var fileBox: LinearLayout
    private lateinit var keepBox: CheckBox
    private lateinit var recBtn: LinearLayout
    private lateinit var listenBtn: LinearLayout
    private lateinit var voiceStatus: TextView
    private lateinit var fileStatus: TextView
    private lateinit var soundBtn: View
    private lateinit var soundStatus: TextView
    private lateinit var soundBar: ProgressBar
    private lateinit var soundResult: LinearLayout
    private lateinit var soundSummary: TextView

    private fun dp(v: Int) = Ui.dp(act, v)
    private fun lp(w: Int, h: Int, top: Int = 0) = Ui.lp(act, w, h, top)
    private fun toast(s: String) = Toast.makeText(act, s, Toast.LENGTH_LONG).show()

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            val p = crop.player
            if (p.prepared) {
                val pos = p.position().toLong()
                val busy = encoding || exporting
                if (userPlaying && !busy) {
                    if (pos >= trimEnd || pos < trimStart - 400) p.seek(trimStart)
                    if (!p.playing) p.play()
                } else if (p.playing) {
                    p.pause()
                }
                if (recorder.recording && recorder.elapsedMs() >= trimEnd - trimStart) stopRecording()
                if (recorder.recording) voiceStatus.text = "Recording…  " + Ui.fmtTime(recorder.elapsedMs())
                timeline.playhead = pos
                timeline.invalidate()
                timeLabel.text = Ui.fmtTime(pos) + "  /  " + Ui.fmtTime(info.durationMs)
            }
            handler.postDelayed(this, 50)
        }
    }

    private val thumbRunnable = Runnable { loadThumbs(++thumbGen) }

    init {
        orientation = VERTICAL
        setBackgroundColor(Ui.BG)

        addView(topBar(), LayoutParams(-1, dp(56)))

        val scroll = ScrollView(act).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
        val col = LinearLayout(act).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(32))
        }
        scroll.addView(col)
        addView(scroll, LayoutParams(-1, 0, 1f))

        // ---- preview
        val dm = resources.displayMetrics
        val side = min(dm.widthPixels - dp(32), (dm.heightPixels * 0.42f).toInt())
        crop = CropFrame(act, side, info.width, info.height)
        val frameBox = FrameLayout(act).apply {
            background = Ui.round(act, Color.parseColor("#0A0B0E"), 20, Ui.STROKE)
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
        frameBox.addView(crop, FrameLayout.LayoutParams(side, side))
        col.addView(frameBox, LinearLayout.LayoutParams(side, side).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(4)
        })
        crop.player.onPrepared = {
            crop.player.seek(trimStart)
            if (userPlaying) crop.player.play()
            updateVolume()
        }
        crop.player.onError = { msg ->
            handler.post { if (!released) toast("Can't play this video: $msg") }
        }
        crop.onChange = { syncZoomUi() }
        crop.player.load(uri)

        // ---- transport
        val transport = LinearLayout(act).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val playBtn = Ui.roundButton(act, R.drawable.ic_pause, 48, Ui.ACCENT) { togglePlay() }
        playIcon = playBtn.getChildAt(0) as ImageView
        transport.addView(playBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        val times = LinearLayout(act).apply {
            orientation = VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        timeLabel = Ui.label(act, "0:00.0  /  " + Ui.fmtTime(info.durationMs), 14f).apply { typeface = Ui.MEDIUM }
        lenLabel = Ui.label(act, "", 12f, Ui.MUTED)
        times.addView(timeLabel)
        times.addView(lenLabel)
        transport.addView(times, LinearLayout.LayoutParams(0, -2, 1f))
        transport.addView(Ui.small(act, "", R.drawable.ic_zoom_out) { crop.zoomBy(1 / 1.2f) })
        transport.addView(Ui.small(act, "", R.drawable.ic_zoom_in) { crop.zoomBy(1.2f) },
            lp(-2, -2).apply { leftMargin = dp(6) })
        col.addView(transport, lp(-1, -2, 14))

        // ---- tabs
        val tabBar = LinearLayout(act).apply {
            orientation = HORIZONTAL
            background = Ui.round(act, Ui.SURFACE, 16, Ui.STROKE)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val tabDefs = listOf(
            "Trim" to R.drawable.ic_cut,
            "Frame" to R.drawable.ic_frame,
            "Sound" to R.drawable.ic_sound,
            "Export" to R.drawable.ic_send
        )
        for ((i, d) in tabDefs.withIndex()) {
            val t = LinearLayout(act).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
                isClickable = true
                addView(Ui.icon(act, d.second, 22, Ui.MUTED))
                addView(Ui.label(act, d.first, 12f, Ui.MUTED).apply {
                    typeface = Ui.MEDIUM
                    gravity = Gravity.CENTER
                    setPadding(0, dp(3), 0, 0)
                })
                setOnClickListener { selectTab(i) }
            }
            tabViews.add(t)
            tabBar.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
        }
        col.addView(tabBar, lp(-1, -2, 16))

        val panelBox = FrameLayout(act)
        for (p in listOf(trimPanel(), framePanel(), soundPanel(), exportPanel())) {
            panels.add(p)
            panelBox.addView(p, FrameLayout.LayoutParams(-1, -2))
        }
        col.addView(panelBox, lp(-1, -2, 12))

        col.addView(Ui.label(act, "Phoenicx  ·  phoenicx.org", 11f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
        }, lp(-1, -2, 24))

        selectTab(0)
        updateTrimLabel()
        updateVolume()
        syncZoomUi()
        handler.post(tick)
        handler.postDelayed(thumbRunnable, 500)
    }

    // ================================================================ layout parts

    private fun topBar(): View = LinearLayout(act).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), 0, dp(16), 0)
        val back = Ui.roundButton(act, R.drawable.ic_back, 40, Color.TRANSPARENT) { host.back() }
        addView(back, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(Ui.title(act, "Edit sticker", 18f).apply { setPadding(dp(8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        addView(Ui.label(act, if (remote) "Online video" else "Phone video", 12f, Ui.MUTED).apply {
            background = Ui.round(act, Ui.SURFACE2, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
    }

    private fun panel(): LinearLayout = Ui.card(act)

    private fun heading(p: LinearLayout, title: String, sub: String? = null, top: Int = 0) {
        p.addView(Ui.title(act, title, 16f), lp(-2, -2, top))
        if (sub != null) p.addView(Ui.label(act, sub, 12.5f, Ui.MUTED), lp(-1, -2, 4))
    }

    private fun chipRow(vararg chips: View): HorizontalScrollView {
        val row = LinearLayout(act).apply { orientation = HORIZONTAL }
        for ((i, c) in chips.withIndex()) {
            row.addView(c, lp(-2, -2).apply { if (i > 0) leftMargin = dp(8) })
        }
        return HorizontalScrollView(act).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
    }

    private fun progressBar() = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        visibility = View.GONE
        progressTintList = ColorStateList.valueOf(Ui.ACCENT)
        progressBackgroundTintList = ColorStateList.valueOf(Ui.SURFACE2)
    }

    // ---------------------------------------------------------------- Trim tab

    private fun trimPanel(): View {
        val p = panel()
        heading(p, "Pick the part", "Drag the purple handles. Pinch the strip to zoom in on long videos. Up to 10 seconds.")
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
        p.addView(timeline, lp(-1, -2, 12))

        trimLabel = Ui.label(act, "", 13f).apply { typeface = Ui.MEDIUM }
        p.addView(trimLabel, lp(-1, -2, 10))

        p.addView(chipRow(
            Ui.small(act, "Start here") { setStartHere() },
            Ui.small(act, "End here") { setEndHere() },
            Ui.small(act, "", R.drawable.ic_zoom_in) { timeline.zoomAround(mid(), 1.6f) },
            Ui.small(act, "", R.drawable.ic_zoom_out) { timeline.zoomAround(mid(), 1 / 1.6f) },
            Ui.small(act, "Selection") { timeline.showSelection() },
            Ui.small(act, "Whole video") { timeline.showAll() }
        ), lp(-1, -2, 12))
        return p
    }

    private fun mid() = (timeline.winStart + timeline.winEnd) / 2

    private fun syncTimeline() {
        timeline.trimStart = trimStart
        timeline.trimEnd = trimEnd
        timeline.invalidate()
        updateTrimLabel()
    }

    private fun setStartHere() {
        val pos = crop.player.position().toLong()
        if (pos > trimEnd - 300) {
            trimStart = pos.coerceAtMost(max(0L, info.durationMs - 300))
            trimEnd = min(info.durationMs, trimStart + 3000)
        } else {
            trimStart = pos
            if (trimEnd - trimStart > StickerEncoder.MAX_LEN_MS) trimEnd = trimStart + StickerEncoder.MAX_LEN_MS
        }
        syncTimeline()
        crop.player.seek(trimStart)
    }

    private fun setEndHere() {
        val pos = crop.player.position().toLong()
        if (pos < trimStart + 300) {
            toast("Move past the start first")
            return
        }
        trimEnd = pos
        if (trimEnd - trimStart > StickerEncoder.MAX_LEN_MS) trimStart = trimEnd - StickerEncoder.MAX_LEN_MS
        syncTimeline()
        crop.player.seek(trimStart)
    }

    private fun updateTrimLabel() {
        val len = trimEnd - trimStart
        trimLabel.text = "Start " + Ui.fmtTime(trimStart) + "   ·   End " + Ui.fmtTime(trimEnd) +
            "   ·   " + Ui.secs(len)
        lenLabel.text = "Selected part: " + Ui.secs(len)
    }

    // ---------------------------------------------------------------- Frame tab

    private fun framePanel(): View {
        val p = panel()
        heading(p, "Frame shape", "The sticker is cut to this shape. Pinch the preview to zoom, drag to move the video inside the frame.")

        val perRow = 5
        var row: LinearLayout? = null
        for ((i, sh) in Shape.values().withIndex()) {
            if (i % perRow == 0) {
                row = LinearLayout(act).apply { orientation = HORIZONTAL }
                p.addView(row, lp(-1, -2, if (i == 0) 14 else 8))
            }
            val cell = LinearLayout(act).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, dp(6))
                isClickable = true
                addView(ShapeIconView(act, sh), LinearLayout.LayoutParams(dp(36), dp(36)))
                addView(Ui.label(act, sh.title, 10.5f, Ui.MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                    maxLines = 1
                })
                setOnClickListener { selectShape(sh) }
            }
            shapeCells.add(sh to cell)
            row!!.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i % perRow != 0) leftMargin = dp(6)
            })
        }

        val zr = LinearLayout(act).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        zr.addView(Ui.label(act, "Zoom", 13f).apply { typeface = Ui.MEDIUM })
        zoomBar = SeekBar(act).apply {
            max = 470 // zoom 0.3 … 5.0
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
            thumbTintList = ColorStateList.valueOf(Ui.ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, fromUser: Boolean) {
                    if (fromUser) crop.setZoomValue((v + 30) / 100f)
                }

                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        zr.addView(zoomBar, LinearLayout.LayoutParams(0, -2, 1f))
        zoomLabel = Ui.label(act, "1.0×", 13f, Ui.MUTED)
        zr.addView(zoomLabel, LinearLayout.LayoutParams(dp(44), -2))
        p.addView(zr, lp(-1, -2, 16))

        p.addView(chipRow(
            Ui.small(act, "Fill frame", R.drawable.ic_fit) { crop.reset() },
            Ui.small(act, "Center") { crop.center() },
            Ui.small(act, "Whole video") { fitWhole() }
        ), lp(-1, -2, 10))

        selectShape(Shape.SQUARE)
        return p
    }

    /** Zoom out so the whole video is visible inside the square. */
    private fun fitWhole() {
        val r = min(info.width, info.height).toFloat() / max(info.width, info.height)
        crop.center()
        crop.setZoomValue(r)
    }

    private fun selectShape(sh: Shape) {
        shape = sh
        crop.overlay.shape = sh
        for ((s, cell) in shapeCells) {
            val on = s == sh
            cell.background = Ui.round(act, if (on) Ui.ACCENT_SOFT else Ui.SURFACE2, 12, if (on) Ui.ACCENT else 0)
            (cell.getChildAt(0) as ShapeIconView).selectedShape = on
            (cell.getChildAt(1) as TextView).setTextColor(if (on) Ui.TEXT else Ui.MUTED)
        }
    }

    private fun syncZoomUi() {
        if (!::zoomBar.isInitialized) return
        zoomBar.progress = ((crop.zoom * 100).roundToInt() - 30).coerceIn(0, zoomBar.max)
        zoomLabel.text = "%.1f×".format(crop.zoom)
    }

    // ---------------------------------------------------------------- Sound tab

    private fun soundPanel(): View {
        val p = panel()
        heading(p, "Sound", "The sound goes into the sound-sticker clip (Export tab). Silent stickers have no sound.")

        val defs = listOf(
            Triple(AudioMode.ORIGINAL, "Video sound", R.drawable.ic_sound),
            Triple(AudioMode.NONE, "Mute", R.drawable.ic_mute),
            Triple(AudioMode.VOICE, "My voice", R.drawable.ic_mic),
            Triple(AudioMode.FILE, "Audio file", R.drawable.ic_music)
        )
        var row: LinearLayout? = null
        for ((i, d) in defs.withIndex()) {
            if (i % 2 == 0) {
                row = LinearLayout(act).apply { orientation = HORIZONTAL }
                p.addView(row, lp(-1, -2, if (i == 0) 14 else 8))
            }
            val card = LinearLayout(act).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(12), dp(12), dp(12))
                isClickable = true
                addView(Ui.icon(act, d.third, 22, Ui.TEXT))
                addView(Ui.label(act, d.second, 14f).apply {
                    typeface = Ui.MEDIUM
                    setPadding(dp(10), 0, 0, 0)
                })
                setOnClickListener { setAudioMode(d.first) }
            }
            modeCards.add(d.first to card)
            row!!.addView(card, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (i % 2 == 1) leftMargin = dp(8)
            })
        }

        // voice
        voiceBox = LinearLayout(act).apply { orientation = VERTICAL; visibility = View.GONE }
        val vr = LinearLayout(act).apply { orientation = HORIZONTAL }
        recBtn = Ui.action(act, "Record", R.drawable.ic_mic, 0) { toggleRecording() }
        listenBtn = Ui.action(act, "Listen", R.drawable.ic_play, 1) { toggleListen() }
        vr.addView(recBtn, LinearLayout.LayoutParams(0, dp(46), 1f))
        vr.addView(listenBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(8) })
        voiceBox.addView(vr)
        voiceStatus = Ui.label(act, "Tap Record and speak while the chosen part plays. It stops by itself at the end.", 12.5f, Ui.MUTED)
        voiceBox.addView(voiceStatus, lp(-1, -2, 8))
        p.addView(voiceBox, lp(-1, -2, 14))

        // file
        fileBox = LinearLayout(act).apply { orientation = VERTICAL; visibility = View.GONE }
        val fr = LinearLayout(act).apply { orientation = HORIZONTAL }
        fr.addView(Ui.action(act, "Choose audio", R.drawable.ic_music, 0) {
            host.pickAudio { u ->
                if (u != null) {
                    pickedAudio = u
                    fileStatus.text = "Selected: " + (u.lastPathSegment ?: "audio") + "  (its first part is used)"
                }
            }
        }, LinearLayout.LayoutParams(0, dp(46), 1f))
        fr.addView(Ui.action(act, "Listen", R.drawable.ic_play, 1) { toggleListen() },
            LinearLayout.LayoutParams(0, dp(46), 1f).apply { leftMargin = dp(8) })
        fileBox.addView(fr)
        fileStatus = Ui.label(act, "No file chosen yet.", 12.5f, Ui.MUTED)
        fileBox.addView(fileStatus, lp(-1, -2, 8))
        p.addView(fileBox, lp(-1, -2, 14))

        keepBox = CheckBox(act).apply {
            text = "Also keep the video's own sound"
            setTextColor(Ui.TEXT)
            buttonTintList = ColorStateList.valueOf(Ui.ACCENT)
            visibility = View.GONE
            setOnCheckedChangeListener { _, c ->
                keepOriginal = c
                updateVolume()
            }
        }
        p.addView(keepBox, lp(-2, -2, 8))

        setAudioMode(AudioMode.ORIGINAL)
        return p
    }

    private fun setAudioMode(m: AudioMode) {
        audioMode = m
        if (m != AudioMode.VOICE) stopRecording()
        audioPreview.stop()
        for ((mode, card) in modeCards) {
            val on = mode == m
            card.background = Ui.round(act, if (on) Ui.ACCENT_SOFT else Ui.SURFACE2, 14, if (on) Ui.ACCENT else 0)
            (card.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) Ui.TEXT else Ui.MUTED)
        }
        if (::voiceBox.isInitialized) {
            voiceBox.visibility = if (m == AudioMode.VOICE) View.VISIBLE else View.GONE
            fileBox.visibility = if (m == AudioMode.FILE) View.VISIBLE else View.GONE
            keepBox.visibility = if (m == AudioMode.VOICE || m == AudioMode.FILE) View.VISIBLE else View.GONE
        }
        updateVolume()
        updateSoundSummary()
    }

    private fun updateSoundSummary() {
        if (!::soundSummary.isInitialized) return
        soundSummary.text = "Sound: " + when (audioMode) {
            AudioMode.ORIGINAL -> "video's own sound"
            AudioMode.NONE -> "none (muted)"
            AudioMode.VOICE -> "your voice" + if (keepOriginal) " + video sound" else ""
            AudioMode.FILE -> "audio file" + if (keepOriginal) " + video sound" else ""
        } + "   ·   change it in the Sound tab"
    }

    private fun originalOn() = audioMode == AudioMode.ORIGINAL ||
        ((audioMode == AudioMode.VOICE || audioMode == AudioMode.FILE) && keepOriginal)

    private fun updateVolume() {
        crop.player.volume = if (originalOn() && !recorder.recording) 1f else 0f
        updateSoundSummary()
    }

    // ---------------------------------------------------------------- Export tab

    private fun exportPanel(): View {
        val wrap = LinearLayout(act).apply { orientation = VERTICAL }

        // 1. sound sticker clip
        val c1 = panel()
        val h1 = LinearLayout(act).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        h1.addView(Ui.title(act, "Sound sticker", 16f), LinearLayout.LayoutParams(0, -2, 1f))
        h1.addView(Ui.label(act, "WITH SOUND", 10.5f, Color.WHITE).apply {
            typeface = Ui.MEDIUM
            background = Ui.gradient(act, 10, Ui.ACCENT, Ui.FIRE)
            setPadding(dp(8), dp(3), dp(8), dp(3))
        })
        c1.addView(h1)
        c1.addView(Ui.label(act,
            "Makes a square 512×512 MP4 clip (H.264 + AAC) with your sound and saves it to the gallery. " +
                "WhatsApp's own sticker maker turns it into a sound sticker.", 12.5f, Ui.MUTED), lp(-1, -2, 4))
        soundSummary = Ui.label(act, "", 12.5f, Ui.TEXT)
        c1.addView(soundSummary, lp(-1, -2, 10))
        soundBtn = Ui.action(act, "Make sound sticker clip", R.drawable.ic_movie, 3) { makeSoundClip() }
        c1.addView(soundBtn, lp(-1, dp(52), 14))
        soundBar = progressBar()
        c1.addView(soundBar, lp(-1, -2, 10))
        soundStatus = Ui.label(act, "", 12.5f, Ui.MUTED)
        c1.addView(soundStatus, lp(-1, -2, 6))
        soundResult = LinearLayout(act).apply { orientation = VERTICAL; visibility = View.GONE }
        c1.addView(soundResult, lp(-1, -2, 4))
        wrap.addView(c1)

        // 2. silent sticker for the pack
        val c2 = panel()
        c2.addView(Ui.title(act, "Silent animated sticker", 16f))
        c2.addView(Ui.label(act,
            "An animated WebP sticker (no sound) added to your pack. Add the pack to WhatsApp from the home screen.",
            12.5f, Ui.MUTED), lp(-1, -2, 4))

        c2.addView(Ui.label(act, "Smoothness", 13f).apply { typeface = Ui.MEDIUM }, lp(-2, -2, 12))
        val fpsChips = ArrayList<Pair<Int, LinearLayout>>()
        val fpsRow = LinearLayout(act).apply { orientation = HORIZONTAL }
        for ((i, f) in listOf(10, 15, 20).withIndex()) {
            val chip = Ui.small(act, "$f fps") {}
            chip.setOnClickListener {
                fps = f
                for ((v, ch) in fpsChips) ch.background =
                    Ui.round(act, if (v == f) Ui.ACCENT_SOFT else Ui.SURFACE2, 20, if (v == f) Ui.ACCENT else Ui.STROKE)
            }
            fpsChips.add(f to chip)
            fpsRow.addView(chip, lp(-2, -2).apply { if (i > 0) leftMargin = dp(8) })
        }
        fpsChips[1].second.performClick()
        c2.addView(fpsRow, lp(-1, -2, 6))

        c2.addView(Ui.label(act, "Emoji (helps WhatsApp search)", 13f).apply { typeface = Ui.MEDIUM }, lp(-2, -2, 12))
        emojiEdit = EditText(act).apply {
            setText("😀")
            setTextColor(Ui.TEXT)
            setSingleLine()
            textSize = 20f
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = Ui.round(act, Ui.SURFACE2, 12, Ui.STROKE)
        }
        c2.addView(emojiEdit, lp(dp(120), -2, 6))

        createBtn = Ui.action(act, "Create silent sticker", R.drawable.ic_image, 1) { createSticker() }
        c2.addView(createBtn, lp(-1, dp(50), 14))
        bar = progressBar()
        c2.addView(bar, lp(-1, -2, 10))
        status = Ui.label(act, "", 12.5f, Ui.MUTED)
        c2.addView(status, lp(-1, -2, 6))
        resultBox = LinearLayout(act).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        c2.addView(resultBox, lp(-1, -2, 8))
        wrap.addView(c2, lp(-1, -2, 12))
        return wrap
    }

    // ================================================================ tabs / playback

    private fun selectTab(i: Int) {
        for ((k, t) in tabViews.withIndex()) {
            val on = k == i
            t.background = if (on) Ui.round(act, Ui.ACCENT_SOFT, 12) else null
            (t.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(if (on) Ui.ACCENT_LIGHT else Ui.MUTED)
            (t.getChildAt(1) as TextView).setTextColor(if (on) Ui.TEXT else Ui.MUTED)
        }
        for ((k, p) in panels.withIndex()) p.visibility = if (k == i) View.VISIBLE else View.GONE
        if (i == 3) updateSoundSummary()
    }

    private fun togglePlay() {
        userPlaying = !userPlaying
        playIcon.setImageResource(if (userPlaying) R.drawable.ic_pause else R.drawable.ic_play)
    }

    private fun setPlaying(on: Boolean) {
        userPlaying = on
        playIcon.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
    }

    // ================================================================ thumbnails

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
        val n = ceil(tw.toDouble() / thumbW).toInt().coerceIn(3, if (remote) 10 else 16)
        val slot = max(1L, (we - ws) / n)
        Thread {
            val mmr = MediaMetadataRetriever()
            try {
                if (remote) mmr.setDataSource(uri.toString(), RemoteMedia.headers) else mmr.setDataSource(act, uri)
                val out = ArrayList<Pair<Long, Bitmap>>()
                for (i in 0 until n) {
                    if (gen != thumbGen || released) return@Thread
                    val t = ws + slot * i + slot / 2
                    val b = mmr.getScaledFrameAtTime(
                        t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, thumbW, thumbH
                    ) ?: continue
                    out.add(t to b)
                    if (remote && (i % 3 == 2 || i == n - 1)) {
                        val copy = ArrayList(out)
                        handler.post {
                            if (gen == thumbGen && !released) {
                                timeline.thumbs = copy
                                timeline.thumbSlotMs = slot
                                timeline.invalidate()
                            }
                        }
                    }
                }
                handler.post {
                    if (gen == thumbGen && !released) {
                        timeline.thumbs = out
                        timeline.thumbSlotMs = slot
                        timeline.invalidate()
                    }
                }
            } catch (_: Throwable) {
            } finally {
                try { mmr.release() } catch (_: Exception) {}
            }
        }.start()
    }

    // ================================================================ silent sticker

    private fun createSticker() {
        if (encoding || exporting) return
        encoding = true
        cancelled = false
        Ui.setEnabled(createBtn, false)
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

        if (!remote) {
            runEncode(uri, s, e, useFps, z, x, y, sh)
            return
        }
        // Online video: fetch only the chosen part, then build the sticker from that small file.
        status.text = "Getting the chosen part…"
        val clipFile = File(act.cacheDir, "online_clip.mp4")
        try {
            fetcher = ClipFetcher.start(act, uri, s, e, clipFile) { err ->
                handler.post {
                    fetcher = null
                    if (released) return@post
                    if (err != null) {
                        stickerFailed("Could not get the part: " + (err.message ?: err.javaClass.simpleName))
                    } else {
                        val len = VideoInfo.read(act, Uri.fromFile(clipFile))?.durationMs ?: (e - s)
                        runEncode(Uri.fromFile(clipFile), 0L, min(len, e - s), useFps, z, x, y, sh)
                    }
                }
            }
            val poll = object : Runnable {
                override fun run() {
                    val t = fetcher ?: return
                    if (released) return
                    val pr = SoundExport.progress(t)
                    if (pr >= 0) bar.progress = pr / 3
                    handler.postDelayed(this, 300)
                }
            }
            handler.postDelayed(poll, 300)
        } catch (ex: Exception) {
            stickerFailed("Failed: " + (ex.message ?: ex.javaClass.simpleName))
        }
    }

    private fun stickerFailed(msg: String) {
        encoding = false
        Ui.setEnabled(createBtn, true)
        bar.visibility = View.GONE
        status.text = msg
    }

    private fun runEncode(src: Uri, s: Long, e: Long, useFps: Int, z: Float, x: Float, y: Float, sh: Shape) {
        Thread {
            try {
                val r = StickerEncoder.encode(
                    act, src, s, e, useFps, z, x, y, sh,
                    progress = { msg, pct -> handler.post { status.text = msg; bar.progress = pct } },
                    cancelled = { cancelled }
                )
                handler.post {
                    if (released) return@post
                    encoding = false
                    Ui.setEnabled(createBtn, true)
                    bar.visibility = View.GONE
                    status.text = "Done  ·  ${r.bytes / 1024} KB  ·  ${r.frames} frames"
                    showResult(r)
                }
            } catch (c: StickerEncoder.Cancelled) {
                encoding = false
            } catch (t: Throwable) {
                handler.post { stickerFailed("Failed: ${t.message ?: t.javaClass.simpleName}") }
            }
        }.start()
    }

    private fun showResult(r: StickerEncoder.Result) {
        resultBox.removeAllViews()
        val size = dp(200)
        resultBox.addView(ImageView(act).apply {
            background = Ui.round(act, Ui.SURFACE2, 16)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setImageDrawable(Ui.animated(r.file))
        }, LinearLayout.LayoutParams(size, size))
        resultBox.addView(Ui.action(act, "Add to my pack", R.drawable.ic_check, 0) {
            host.saveSticker(r.file, Ui.cleanEmoji(emojiEdit.text.toString()), r.thumb)
        }, lp(-1, dp(50), 12))
        resultBox.addView(Ui.action(act, "Discard", R.drawable.ic_delete, 1) {
            resultBox.removeAllViews()
            resultBox.visibility = View.GONE
            status.text = ""
        }, lp(-1, dp(46), 8))
        resultBox.visibility = View.VISIBLE
    }

    // ================================================================ sound

    private fun toggleRecording() {
        if (recorder.recording) {
            stopRecording()
            return
        }
        host.requestMic { ok ->
            if (!ok) {
                toast("Microphone permission is needed to record")
            } else {
                audioPreview.stop()
                setPlaying(true)
                crop.player.seek(trimStart)
                if (recorder.start()) {
                    setActionText(recBtn, "Stop", R.drawable.ic_stop)
                    recBtn.background = Ui.pressable(act, Ui.round(act, Ui.RED, 14), 14)
                    updateVolume()
                } else {
                    voiceStatus.text = "Could not start the microphone"
                }
            }
        }
    }

    private fun stopRecording() {
        if (!recorder.recording) return
        recorder.stop()
        setActionText(recBtn, "Record again", R.drawable.ic_mic)
        recBtn.background = Ui.pressable(act, Ui.round(act, Ui.ACCENT, 14), 14)
        voiceStatus.text = if (recorder.hasRecording) "Recorded " + Ui.secs(recorder.lengthMs) + ". Tap Listen to check it."
        else "Nothing was recorded. Try again."
        updateVolume()
    }

    private fun setActionText(v: LinearLayout, text: String, iconRes: Int) {
        for (i in 0 until v.childCount) {
            val c = v.getChildAt(i)
            if (c is TextView) c.text = text
            if (c is ImageView) c.setImageResource(iconRes)
        }
    }

    private fun toggleListen() {
        if (audioPreview.playing) {
            audioPreview.stop()
            setActionText(listenBtn, "Listen", R.drawable.ic_play)
            return
        }
        val u = extraAudio()
        if (u == null) {
            toast(if (audioMode == AudioMode.VOICE) "Record your voice first" else "Choose an audio file first")
            return
        }
        setActionText(listenBtn, "Stop", R.drawable.ic_stop)
        audioPreview.play(u) { handler.post { setActionText(listenBtn, "Listen", R.drawable.ic_play) } }
    }

    private fun extraAudio(): Uri? = when (audioMode) {
        AudioMode.VOICE -> if (recorder.hasRecording) Uri.fromFile(recorder.file) else null
        AudioMode.FILE -> pickedAudio
        else -> null
    }

    private fun makeSoundClip() {
        if (exporting || encoding) return
        if (recorder.recording) stopRecording()
        val extra = extraAudio()
        if (audioMode == AudioMode.VOICE && extra == null) {
            toast("Record your voice first (Sound tab)")
            selectTab(2)
            return
        }
        if (audioMode == AudioMode.FILE && extra == null) {
            toast("Choose an audio file first (Sound tab)")
            selectTab(2)
            return
        }
        exporting = true
        Ui.setEnabled(soundBtn, false)
        soundResult.removeAllViews()
        soundResult.visibility = View.GONE
        soundBar.visibility = View.VISIBLE
        soundBar.progress = 0
        soundStatus.text = if (remote) "Getting the chosen part and making the clip…" else "Making the clip…"
        audioPreview.stop()

        val params = SoundExport.Params(
            uri, trimStart, trimEnd, crop.zoom, crop.tx, crop.ty, shape, originalOn(), extra
        )
        val out = File(act.cacheDir, "sound_clip.mp4")
        try {
            val t = SoundExport.start(act, params, out) { err ->
                handler.post { finishSoundClip(err, out) }
            }
            transformer = t
            val poll = object : Runnable {
                override fun run() {
                    if (!exporting || released) return
                    val pr = SoundExport.progress(t)
                    if (pr >= 0) soundBar.progress = pr
                    handler.postDelayed(this, 300)
                }
            }
            handler.postDelayed(poll, 300)
        } catch (e: Exception) {
            finishSoundClip(e, out)
        }
    }

    private fun finishSoundClip(err: Throwable?, out: File) {
        if (released) return
        exporting = false
        transformer = null
        Ui.setEnabled(soundBtn, true)
        soundBar.visibility = View.GONE
        if (err != null) {
            soundStatus.text = "Failed: " + (err.message ?: err.javaClass.simpleName) +
                (err.cause?.message?.let { "\n$it" } ?: "")
            return
        }
        soundStatus.text = "Saving to the gallery…"
        Thread {
            val saved = try { SoundExport.saveToGallery(act, out) } catch (e: Exception) { null }
            handler.post {
                if (released) return@post
                if (saved == null) {
                    soundStatus.text = "The clip was made but could not be saved to the gallery."
                    return@post
                }
                soundStatus.text = "Saved to the gallery: Movies / Phoenicx"
                soundResult.removeAllViews()
                val steps = LinearLayout(act).apply {
                    orientation = VERTICAL
                    background = Ui.round(act, Ui.SURFACE2, 14)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                steps.addView(Ui.label(act, "Turn it into a sound sticker", 13.5f).apply { typeface = Ui.MEDIUM })
                steps.addView(Ui.label(act,
                    "1. Open a chat in WhatsApp and tap the sticker button\n" +
                        "2. Tap Create (+) and pick this clip from the gallery\n" +
                        "3. Tap the sound icon at the top to keep the sound (up to 10 s), then send",
                    12.5f, Ui.MUTED), lp(-1, -2, 6))
                soundResult.addView(steps, lp(-1, -2, 8))
                soundResult.addView(Ui.action(act, "Open WhatsApp", R.drawable.ic_send, 2) { host.openWhatsApp() },
                    lp(-1, dp(50), 10))
                soundResult.addView(Ui.action(act, "Share the clip", R.drawable.ic_share, 1) { host.shareClip(saved) },
                    lp(-1, dp(46), 8))
                soundResult.visibility = View.VISIBLE
            }
        }.start()
    }

    // ================================================================ lifecycle

    fun pausePlayback() {
        setPlaying(false)
        crop.player.pause()
    }

    fun release() {
        released = true
        cancelled = true
        handler.removeCallbacksAndMessages(null)
        try { transformer?.cancel() } catch (_: Exception) {}
        try { fetcher?.cancel() } catch (_: Exception) {}
        recorder.stop()
        audioPreview.stop()
        crop.player.releasePlayer()
    }
}
