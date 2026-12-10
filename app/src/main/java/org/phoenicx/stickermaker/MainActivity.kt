package org.phoenicx.stickermaker

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.ImageDecoder
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.icu.text.BreakIterator
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import java.io.File
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    private val BG = Color.parseColor("#101114")
    private val CARD = Color.parseColor("#1B1D23")
    private val CARD2 = Color.parseColor("#2A2D36")
    private val ACCENT = Color.parseColor("#7C4DFF")
    private val MUTED = Color.parseColor("#9AA0A6")

    private lateinit var store: PackStore
    private val handler = Handler(Looper.getMainLooper())

    private var inEditor = false
    @Volatile private var cancelFlag = false
    private var nameEdit: EditText? = null
    private var videoView: VideoView? = null
    private var loopRunnable: Runnable? = null
    private var videoPrepared = false

    // Editor state
    private var curStart = 0L
    private var curEnd = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PackStore(this)
        showHome()
    }

    // ---------------------------------------------------------------- helpers

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun round(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }

    private fun label(s: String, sp: Float = 14f, color: Int = Color.WHITE, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun button(s: String, primary: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        setTextColor(Color.WHITE)
        background = round(if (primary) ACCENT else CARD2, 12)
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun lp(w: Int, h: Int, top: Int = 0) = LinearLayout.LayoutParams(w, h).apply { topMargin = dp(top) }

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(20), dp(16), dp(24))
    }

    private fun page(content: View) {
        setContentView(ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(content)
        })
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun animated(f: File): Drawable? = try {
        val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(f))
        if (d is AnimatedImageDrawable) {
            d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            d.start()
        }
        d
    } catch (e: Exception) {
        null
    }

    private fun tint(rb: RadioButton) {
        rb.setTextColor(Color.WHITE)
        rb.buttonTintList = ColorStateList.valueOf(ACCENT)
    }

    // ------------------------------------------------------------------- home

    private fun showHome() {
        inEditor = false
        stopLoop()
        videoView = null
        store.load()

        val col = column()
        col.addView(label("Phoenicx Sticker Maker", 24f, bold = true))
        col.addView(label("Turn video clips into animated WhatsApp stickers", 14f, MUTED), lp(-2, -2, 2))

        col.addView(label("Pack name", 13f, MUTED), lp(-2, -2, 20))
        val ne = EditText(this).apply {
            setText(store.name)
            setTextColor(Color.WHITE)
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(40))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = round(CARD, 10)
        }
        nameEdit = ne
        col.addView(ne, lp(-1, -2, 4))

        col.addView(
            label("Stickers  ${store.stickers.size} / ${PackStore.MAX}", 13f, MUTED),
            lp(-2, -2, 20)
        )

        if (store.stickers.isEmpty()) {
            col.addView(
                label("No stickers yet. Add a video to make your first one.", 14f, MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(28), dp(8), dp(28))
                    background = round(CARD, 12)
                },
                lp(-1, -2, 6)
            )
        } else {
            val cell = (resources.displayMetrics.widthPixels - dp(32) - dp(16)) / 3
            var row: LinearLayout? = null
            for ((i, s) in store.stickers.withIndex()) {
                if (i % 3 == 0) {
                    row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    col.addView(row, lp(-1, -2, if (i == 0) 6 else 8))
                }
                val iv = ImageView(this).apply {
                    background = round(CARD, 12)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(animated(File(store.dir, s.file)))
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setMessage("Delete this sticker?")
                            .setPositiveButton("Delete") { _, _ ->
                                store.remove(i)
                                showHome()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
                row!!.addView(iv, LinearLayout.LayoutParams(cell, cell).apply {
                    if (i % 3 != 0) leftMargin = dp(8)
                })
            }
        }

        col.addView(button("+  Add video sticker") {
            if (store.stickers.size >= PackStore.MAX) {
                toast("A pack can hold ${PackStore.MAX} stickers")
            } else {
                saveName()
                startActivityForResult(
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "video/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    },
                    REQ_PICK
                )
            }
        }, lp(-1, dp(52), 20))

        col.addView(button("Add pack to WhatsApp", primary = false) { addToWhatsApp() }, lp(-1, dp(52), 10))
        col.addView(
            label(
                if (store.stickers.size >= PackStore.MIN) "Opens WhatsApp so you can confirm the pack."
                else "WhatsApp needs at least ${PackStore.MIN} stickers in a pack.",
                12f, MUTED
            ).apply { gravity = Gravity.CENTER },
            lp(-1, -2, 8)
        )

        col.addView(
            label("Phoenicx  ·  phoenicx.org", 12f, MUTED).apply {
                gravity = Gravity.CENTER
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://phoenicx.org")))
                    } catch (_: Exception) {
                    }
                }
            },
            lp(-1, -2, 28)
        )
        page(col)
    }

    private fun saveName() {
        val n = nameEdit?.text?.toString()?.trim().orEmpty().ifEmpty { "My Stickers" }
        store.rename(n)
    }

    private fun addToWhatsApp() {
        saveName()
        if (!store.isReady()) {
            toast("Add at least ${PackStore.MIN} stickers first")
            return
        }
        val authority = "$packageName.stickercontentprovider"
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            val i = Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
                putExtra("sticker_pack_id", PackStore.ID)
                putExtra("sticker_pack_authority", authority)
                putExtra("sticker_pack_name", store.name)
                setPackage(pkg)
            }
            try {
                startActivityForResult(i, REQ_WA)
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
        toast("WhatsApp was not found, or it needs an update")
    }

    // ----------------------------------------------------------------- editor

    private fun showEditor(uri: Uri) {
        val mmr = MediaMetadataRetriever()
        var dur = 0L
        var vw0 = 0
        var vh0 = 0
        try {
            mmr.setDataSource(this, uri)
            dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            vw0 = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            vh0 = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) {
                val t = vw0; vw0 = vh0; vh0 = t
            }
        } catch (e: Exception) {
            toast("Can't read this video")
            return
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
        val vw = vw0
        val vh = vh0
        val videoLen = dur
        if (dur < 300 || vw <= 0 || vh <= 0) {
            toast("Can't read this video")
            return
        }

        inEditor = true
        cancelFlag = false
        videoPrepared = false
        curStart = 0L
        curEnd = min(videoLen, 6000L)
        val minLen = min(500L, videoLen)
        var fps = 15
        var fit = false
        var crop = 0.5f
        var encoding = false

        val col = column()
        col.addView(
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("←  Back", 15f, ACCENT, bold = true).apply {
                    setPadding(0, dp(4), dp(16), dp(4))
                    setOnClickListener { leaveEditor() }
                })
                addView(label("New sticker", 20f, bold = true))
            }
        )

        // Preview square: shows exactly the part of the video that ends up in the sticker
        val side = resources.displayMetrics.widthPixels - dp(32)
        val frame = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#22252C"))
            clipChildren = true
        }
        val vv = VideoView(this)
        videoView = vv
        frame.addView(vv, FrameLayout.LayoutParams(side, side))
        col.addView(frame, lp(side, side, 14))

        fun applyFraming() {
            val s = side.toFloat()
            val scale = if (fit) min(s / vw, s / vh) else max(s / vw, s / vh)
            val w = (vw * scale).toInt()
            val h = (vh * scale).toInt()
            val p = FrameLayout.LayoutParams(w, h)
            p.leftMargin = if (w > side) -((w - side) * crop).toInt() else (side - w) / 2
            p.topMargin = if (h > side) -((h - side) * crop).toInt() else (side - h) / 2
            vv.layoutParams = p
        }
        applyFraming()

        vv.setOnPreparedListener { mp ->
            mp.isLooping = false
            mp.setVolume(0f, 0f)
            videoPrepared = true
            vv.seekTo(curStart.toInt())
            vv.start()
            startLoop(vv)
        }
        vv.setVideoURI(uri)

        // Trim
        val startLabel = label("", 13f, MUTED)
        val endLabel = label("", 13f, MUTED)
        val startBar = SeekBar(this).apply { max = (videoLen / 100).toInt() }
        val endBar = SeekBar(this).apply { max = (videoLen / 100).toInt() }

        fun refreshTrim() {
            startBar.progress = (curStart / 100).toInt()
            endBar.progress = (curEnd / 100).toInt()
            startLabel.text = "Start  %.1f s".format(curStart / 1000.0)
            endLabel.text = "End  %.1f s    ·    length %.1f s".format(curEnd / 1000.0, (curEnd - curStart) / 1000.0)
        }

        startBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                curStart = min(p * 100L, videoLen - minLen)
                if (curEnd - curStart > StickerEncoder.MAX_LEN_MS) curEnd = curStart + StickerEncoder.MAX_LEN_MS
                if (curEnd - curStart < minLen) curEnd = min(videoLen, curStart + minLen)
                refreshTrim()
                if (videoPrepared) vv.seekTo(curStart.toInt())
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        endBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (!fromUser) return
                curEnd = min(max(p * 100L, minLen), videoLen)
                if (curEnd - curStart > StickerEncoder.MAX_LEN_MS) curStart = curEnd - StickerEncoder.MAX_LEN_MS
                if (curEnd - curStart < minLen) curStart = max(0L, curEnd - minLen)
                refreshTrim()
                if (videoPrepared) vv.seekTo(curStart.toInt())
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        refreshTrim()

        col.addView(startLabel, lp(-2, -2, 16))
        col.addView(startBar, lp(-1, -2, 0))
        col.addView(endLabel, lp(-2, -2, 6))
        col.addView(endBar, lp(-1, -2, 0))
        col.addView(label("Stickers can be up to 10 seconds long.", 12f, MUTED), lp(-2, -2, 2))

        // Framing
        col.addView(label("Framing", 13f, MUTED), lp(-2, -2, 18))
        val fitGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val rbFill = RadioButton(this).apply { text = "Fill square"; id = View.generateViewId(); tint(this) }
        val rbFit = RadioButton(this).apply { text = "Fit (transparent edges)"; id = View.generateViewId(); tint(this) }
        fitGroup.addView(rbFill)
        fitGroup.addView(rbFit)
        fitGroup.check(rbFill.id)
        col.addView(fitGroup, lp(-1, -2, 0))

        val cropLabel = label("Crop position", 13f, MUTED)
        val cropBar = SeekBar(this).apply { max = 100; progress = 50 }
        cropBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                crop = p / 100f
                applyFraming()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        fitGroup.setOnCheckedChangeListener { _, id ->
            fit = id == rbFit.id
            val vis = if (fit) View.GONE else View.VISIBLE
            cropLabel.visibility = vis
            cropBar.visibility = vis
            applyFraming()
        }
        col.addView(cropLabel, lp(-2, -2, 6))
        col.addView(cropBar, lp(-1, -2, 0))

        // Frame rate
        col.addView(label("Frame rate (lower = smaller file)", 13f, MUTED), lp(-2, -2, 14))
        val fpsGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val fpsButtons = listOf(10, 15, 20).map { f ->
            RadioButton(this).apply { text = "$f fps"; id = View.generateViewId(); tint(this); tag = f }
        }
        fpsButtons.forEach { fpsGroup.addView(it) }
        fpsGroup.check(fpsButtons[1].id)
        fpsGroup.setOnCheckedChangeListener { _, id ->
            fps = fpsButtons.first { it.id == id }.tag as Int
        }
        col.addView(fpsGroup, lp(-1, -2, 0))

        // Emoji
        col.addView(label("Emoji for this sticker", 13f, MUTED), lp(-2, -2, 14))
        val emojiEdit = EditText(this).apply {
            setText("😀")
            setTextColor(Color.WHITE)
            setSingleLine()
            textSize = 20f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = round(CARD, 10)
        }
        col.addView(emojiEdit, lp(dp(120), -2, 4))

        // Create
        val status = label("", 13f, MUTED).apply { gravity = Gravity.CENTER }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(ACCENT)
        }
        val resultBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        lateinit var createBtn: Button
        createBtn = button("Create sticker") {
            if (encoding) return@button
            encoding = true
            cancelFlag = false
            createBtn.isEnabled = false
            resultBox.visibility = View.GONE
            resultBox.removeAllViews()
            bar.visibility = View.VISIBLE
            bar.progress = 0
            status.text = "Starting…"
            vv.pause()
            val s = curStart
            val e = curEnd
            val useFps = fps
            val useFit = fit
            val useCrop = crop
            Thread {
                try {
                    val r = StickerEncoder.encode(
                        this, uri, s, e, useFps, useFit, useCrop,
                        progress = { msg, pct -> runOnUiThread { status.text = msg; bar.progress = pct } },
                        cancelled = { cancelFlag }
                    )
                    runOnUiThread {
                        encoding = false
                        createBtn.isEnabled = true
                        bar.visibility = View.GONE
                        status.text = "Done  ·  ${r.bytes / 1024} KB  ·  ${r.frames} frames"
                        showResult(resultBox, r, emojiEdit.text.toString())
                    }
                } catch (c: StickerEncoder.Cancelled) {
                    encoding = false
                } catch (t: Throwable) {
                    runOnUiThread {
                        encoding = false
                        createBtn.isEnabled = true
                        bar.visibility = View.GONE
                        status.text = "Failed: ${t.message ?: t.javaClass.simpleName}"
                        if (videoPrepared) vv.start()
                    }
                }
            }.start()
        }
        col.addView(createBtn, lp(-1, dp(52), 22))
        col.addView(bar, lp(-1, -2, 8))
        col.addView(status, lp(-1, -2, 6))
        col.addView(resultBox, lp(-1, -2, 8))

        page(col)
    }

    private fun showResult(box: LinearLayout, r: StickerEncoder.Result, emojiRaw: String) {
        box.removeAllViews()
        val size = dp(220)
        box.addView(ImageView(this).apply {
            background = round(CARD, 14)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            setImageDrawable(animated(r.file))
        }, LinearLayout.LayoutParams(size, size))

        box.addView(button("Save to pack") {
            store.add(r.file, cleanEmoji(emojiRaw), r.thumb)
            toast("Sticker added")
            showHome()
        }, lp(-1, dp(52), 12))
        box.addView(button("Discard", primary = false) {
            box.removeAllViews()
            box.visibility = View.GONE
        }, lp(-1, dp(48), 8))
        box.visibility = View.VISIBLE
    }

    /** WhatsApp wants 1-3 emoji, comma separated. */
    private fun cleanEmoji(raw: String): String {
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

    // -------------------------------------------------------- preview looping

    private fun startLoop(vv: VideoView) {
        stopLoop()
        val r = object : Runnable {
            override fun run() {
                if (videoPrepared) {
                    val p = vv.currentPosition
                    if (p >= curEnd || p < curStart - 400) vv.seekTo(curStart.toInt())
                    if (!vv.isPlaying) vv.start()
                }
                handler.postDelayed(this, 80)
            }
        }
        loopRunnable = r
        handler.postDelayed(r, 80)
    }

    private fun stopLoop() {
        loopRunnable?.let { handler.removeCallbacks(it) }
        loopRunnable = null
    }

    private fun leaveEditor() {
        cancelFlag = true
        stopLoop()
        videoView?.stopPlayback()
        showHome()
    }

    // --------------------------------------------------------------- lifecycle

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_PICK -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) showEditor(uri)
            }
            REQ_WA -> {
                if (resultCode == RESULT_CANCELED && data != null) {
                    val err = data.getStringExtra("validation_error")
                    if (!err.isNullOrEmpty()) {
                        AlertDialog.Builder(this)
                            .setTitle("WhatsApp could not add the pack")
                            .setMessage(err)
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (inEditor) leaveEditor() else super.onBackPressed()
    }

    override fun onPause() {
        super.onPause()
        if (!inEditor) nameEdit?.let { saveName() }
        stopLoop()
        videoView?.pause()
    }

    override fun onResume() {
        super.onResume()
        if (inEditor && videoPrepared) videoView?.let { startLoop(it) }
    }

    override fun onDestroy() {
        cancelFlag = true
        stopLoop()
        super.onDestroy()
    }

    companion object {
        private const val REQ_PICK = 101
        private const val REQ_WA = 200
    }
}
