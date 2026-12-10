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
import android.widget.CheckBox
import android.widget.Toast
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
import androidx.media3.transformer.Transformer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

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
 * The sticker editor: preview with pinch-zoom, frame shapes, zoomable timeline, export.
 */
class EditorView(
    private val act: Activity,
    private val host: EditorHost,
    private val uri: Uri,
    private val info: VideoInfo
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

    // sound
    private enum class AudioMode { ORIGINAL, NONE, VOICE, FILE }
    private var audioMode = AudioMode.ORIGINAL
    private var keepOriginal = false
    private var pickedAudio: Uri? = null
    private val recorder = VoiceRecorder(act)
    private val audioPreview = AudioPreview(act)
    private var transformer: Transformer? = null
    private var exporting = false
    private lateinit var voiceBox: LinearLayout
    private lateinit var fileBox: LinearLayout
    private lateinit var keepBox: CheckBox
    private lateinit var recBtn: Button
    private lateinit var listenBtn: Button
    private lateinit var voiceStatus: TextView
    private lateinit var fileStatus: TextView
    private lateinit var soundBtn: Button
    private lateinit var soundStatus: TextView
    private lateinit var soundBar: ProgressBar
    private lateinit var soundResult: LinearLayout

    private fun dp(v: Int) = Ui.dp(act, v)

    private val remote = uri.scheme == "http" || uri.scheme == "https"
    private var fetcher: Transformer? = null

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
                if (recorder.recording && recorder.elapsedMs() >= trimEnd - trimStart) stopRecording()
                if (recorder.recording) voiceStatus.text = "Recording…  " + Ui.fmtTime(recorder.elapsedMs())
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
                setOnClickListener { host.back() }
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
        crop.player.onError = { msg -> handler.post { Toast.makeText(act, "Can't play: $msg", Toast.LENGTH_LONG).show() } }
        crop.player.load(uri)

        col.addView(Ui.label(act, "Pinch to zoom, drag to move the video inside the frame.", 12f, Ui.MUTED), Ui.lp(act, -2, -2, 6))

        // shapes
        col.addView(Ui.label(act, "Frame shape  (tap to choose)", 14f, Color.WHITE, bold = true), Ui.lp(act, -2, -2, 14))
        val shapeRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        val icons = ArrayList<ShapeIconView>()
        for (sh in Shape.values()) {
            val iv = ShapeIconView(act, sh).apply {
                background = Ui.round(act, Ui.CARD, 10)
                selectedShape = sh == this@EditorView.shape
                setOnClickListener {
                    this@EditorView.shape = sh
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

        // ---- sound
        col.addView(Ui.label(act, "Sound", 14f, Color.WHITE, bold = true), Ui.lp(act, -2, -2, 22))
        col.addView(
            Ui.label(act, "Used for the clip with sound (WhatsApp sound sticker). A normal animated sticker has no sound.", 12f, Ui.MUTED),
            Ui.lp(act, -2, -2, 2)
        )
        val audioGroup = RadioGroup(act).apply { orientation = RadioGroup.VERTICAL }
        fun rb(text: String, mode: AudioMode) = RadioButton(act).apply {
            this.text = text
            id = View.generateViewId()
            tag = mode
            setTextColor(Color.WHITE)
            buttonTintList = ColorStateList.valueOf(Ui.ACCENT)
        }
        val rbs = listOf(
            rb("Video's own sound", AudioMode.ORIGINAL),
            rb("No sound", AudioMode.NONE),
            rb("Record my voice", AudioMode.VOICE),
            rb("Audio file from phone", AudioMode.FILE)
        )
        rbs.forEach { audioGroup.addView(it) }
        audioGroup.check(rbs[0].id)
        col.addView(audioGroup, Ui.lp(act, -1, -2, 4))

        voiceBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val voiceRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        recBtn = Ui.small(act, "●  Record") { toggleRecording() }
        listenBtn = Ui.small(act, "▶  Listen") { toggleListen() }
        voiceRow.addView(recBtn)
        voiceRow.addView(listenBtn, Ui.lp(act, -2, -2).apply { leftMargin = dp(8) })
        voiceBox.addView(voiceRow)
        voiceStatus = Ui.label(act, "Tap Record, then speak while the video plays.", 12f, Ui.MUTED)
        voiceBox.addView(voiceStatus, Ui.lp(act, -2, -2, 6))
        col.addView(voiceBox, Ui.lp(act, -1, -2, 6))

        fileBox = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        fileBox.addView(Ui.small(act, "Choose audio file…") {
            host.pickAudio { u ->
                if (u != null) {
                    pickedAudio = u
                    fileStatus.text = "Selected: " + (u.lastPathSegment ?: "audio")
                }
            }
        })
        fileStatus = Ui.label(act, "No file chosen. The first part of the file is used.", 12f, Ui.MUTED)
        fileBox.addView(fileStatus, Ui.lp(act, -2, -2, 6))
        col.addView(fileBox, Ui.lp(act, -1, -2, 6))

        keepBox = CheckBox(act).apply {
            text = "Also keep the video's own sound"
            setTextColor(Color.WHITE)
            buttonTintList = ColorStateList.valueOf(Ui.ACCENT)
            visibility = View.GONE
            setOnCheckedChangeListener { _, c ->
                keepOriginal = c
                updateVolume()
            }
        }
        col.addView(keepBox, Ui.lp(act, -2, -2, 4))

        audioGroup.setOnCheckedChangeListener { _, id ->
            audioMode = rbs.first { it.id == id }.tag as AudioMode
            if (audioMode != AudioMode.VOICE) stopRecording()
            audioPreview.stop()
            voiceBox.visibility = if (audioMode == AudioMode.VOICE) View.VISIBLE else View.GONE
            fileBox.visibility = if (audioMode == AudioMode.FILE) View.VISIBLE else View.GONE
            keepBox.visibility =
                if (audioMode == AudioMode.VOICE || audioMode == AudioMode.FILE) View.VISIBLE else View.GONE
            updateVolume()
        }
        updateVolume()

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

        // sound clip export
        col.addView(Ui.label(act, "Clip with sound for WhatsApp", 14f, Color.WHITE, bold = true), Ui.lp(act, -2, -2, 28))
        col.addView(
            Ui.label(act, "Saves a short square video with your sound to the gallery. In WhatsApp: sticker button → Create new sticker → pick this video → keep the audio.", 12f, Ui.MUTED),
            Ui.lp(act, -2, -2, 2)
        )
        soundBtn = Ui.button(act, "Make clip with sound") { makeSoundClip() }
        col.addView(soundBtn, Ui.lp(act, -1, dp(52), 10))
        soundBar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(Ui.ACCENT)
        }
        col.addView(soundBar, Ui.lp(act, -1, -2, 8))
        soundStatus = Ui.label(act, "", 13f, Ui.MUTED).apply { gravity = Gravity.CENTER }
        col.addView(soundStatus, Ui.lp(act, -1, -2, 6))
        soundResult = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        col.addView(soundResult, Ui.lp(act, -1, -2, 8))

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
                if (remote) mmr.setDataSource(uri.toString(), RemoteMedia.headers) else mmr.setDataSource(act, uri)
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

        if (!remote) {
            runEncode(uri, s, e, useFps, z, x, y, sh)
            return
        }
        // Online video: fetch only the chosen part, then build the sticker from that small file.
        status.text = "Getting the chosen part…"
        crop.player.pause()
        val clipFile = File(act.cacheDir, "online_clip.mp4")
        try {
            fetcher = ClipFetcher.start(act, uri, s, e, clipFile) { err ->
                handler.post {
                    fetcher = null
                    if (released) return@post
                    if (err != null) {
                        encoding = false
                        createBtn.isEnabled = true
                        bar.visibility = View.GONE
                        status.text = "Could not get the part: " + (err.message ?: err.javaClass.simpleName)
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
            encoding = false
            createBtn.isEnabled = true
            bar.visibility = View.GONE
            status.text = "Failed: " + (ex.message ?: ex.javaClass.simpleName)
        }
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
            host.saveSticker(r.file, Ui.cleanEmoji(emojiEdit.text.toString()), r.thumb)
        }, Ui.lp(act, -1, dp(52), 12))
        resultBox.addView(Ui.button(act, "Discard", primary = false) {
            resultBox.removeAllViews()
            resultBox.visibility = View.GONE
        }, Ui.lp(act, -1, dp(48), 8))
        resultBox.visibility = View.VISIBLE
    }

    // ----------------------------------------------------------------- sound

    private fun updateVolume() {
        val on = audioMode == AudioMode.ORIGINAL ||
            ((audioMode == AudioMode.VOICE || audioMode == AudioMode.FILE) && keepOriginal)
        crop.player.volume = if (on && !recorder.recording) 1f else 0f
    }

    private fun toggleRecording() {
        if (recorder.recording) {
            stopRecording()
            return
        }
        host.requestMic { ok ->
            if (!ok) {
                Toast.makeText(act, "Microphone permission is needed to record", Toast.LENGTH_LONG).show()
            } else {
                audioPreview.stop()
                userPlaying = true
                playBtn.text = "⏸  Pause"
                crop.player.seek(trimStart)
                if (recorder.start()) {
                    recBtn.text = "■  Stop"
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
        recBtn.text = "●  Record"
        voiceStatus.text = if (recorder.hasRecording) "Recorded  " + Ui.fmtTime(recorder.lengthMs) + "  (tap Record to redo)"
        else "Nothing recorded. Try again."
        updateVolume()
    }

    private fun toggleListen() {
        if (audioPreview.playing) {
            audioPreview.stop()
            listenBtn.text = "▶  Listen"
            return
        }
        val u = extraAudio() ?: return
        listenBtn.text = "■  Stop"
        audioPreview.play(u) { handler.post { listenBtn.text = "▶  Listen" } }
    }

    private fun extraAudio(): Uri? = when (audioMode) {
        AudioMode.VOICE -> if (recorder.hasRecording) Uri.fromFile(recorder.file) else null
        AudioMode.FILE -> pickedAudio
        else -> null
    }

    private fun makeSoundClip() {
        if (exporting) return
        if (recorder.recording) stopRecording()
        val extra = extraAudio()
        if (audioMode == AudioMode.VOICE && extra == null) {
            Toast.makeText(act, "Record your voice first", Toast.LENGTH_LONG).show()
            return
        }
        if (audioMode == AudioMode.FILE && extra == null) {
            Toast.makeText(act, "Choose an audio file first", Toast.LENGTH_LONG).show()
            return
        }
        exporting = true
        soundBtn.isEnabled = false
        soundResult.removeAllViews()
        soundResult.visibility = View.GONE
        soundBar.visibility = View.VISIBLE
        soundBar.progress = 0
        soundStatus.text = "Making the clip…"
        crop.player.pause()
        audioPreview.stop()

        val keep = audioMode == AudioMode.ORIGINAL ||
            ((audioMode == AudioMode.VOICE || audioMode == AudioMode.FILE) && keepOriginal)
        val params = SoundExport.Params(
            uri, trimStart, trimEnd, crop.zoom, crop.tx, crop.ty, shape, keep, extra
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
        exporting = false
        transformer = null
        soundBtn.isEnabled = true
        soundBar.visibility = View.GONE
        if (err != null) {
            soundStatus.text = "Failed: " + (err.message ?: err.javaClass.simpleName)
            return
        }
        Thread {
            val saved = try { SoundExport.saveToGallery(act, out) } catch (e: Exception) { null }
            handler.post {
                if (released) return@post
                if (saved == null) {
                    soundStatus.text = "The clip was made but could not be saved to the gallery"
                } else {
                    soundStatus.text = "Saved to the gallery (Movies / Phoenicx).\nIn WhatsApp: open the sticker panel → Create sticker → pick this clip → the sound is kept."
                    soundResult.removeAllViews()
                    soundResult.addView(Ui.button(act, "Open WhatsApp") { host.openWhatsApp() }, Ui.lp(act, -1, dp(52), 0))
                    soundResult.addView(Ui.button(act, "Share clip to WhatsApp", primary = false) { host.shareClip(saved) }, Ui.lp(act, -1, dp(48), 8))
                    soundResult.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    // ------------------------------------------------------------- lifecycle

    fun pausePlayback() {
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
