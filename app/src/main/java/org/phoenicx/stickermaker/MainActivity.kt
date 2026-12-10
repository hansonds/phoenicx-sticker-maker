package org.phoenicx.stickermaker

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {

    private lateinit var store: PackStore

    private var editor: EditorView? = null
    private var nameEdit: EditText? = null
    private var downloading = false
    private var pendingMic: ((Boolean) -> Unit)? = null
    private var pendingAudio: ((Uri?) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PackStore(this)
        showHome()
        if (savedInstanceState == null) handleIncoming(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent)
    }

    // ---------------------------------------------------------------- helpers

    private fun dp(v: Int) = Ui.dp(this, v)
    private fun lp(w: Int, h: Int, top: Int = 0) = Ui.lp(this, w, h, top)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(18), dp(18), dp(28))
    }

    private fun page(content: View) {
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(content)
        })
    }

    private fun logo(sizeDp: Int) = ImageView(this).apply {
        setImageResource(R.drawable.logo)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    private fun versionName(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    } catch (_: Exception) {
        ""
    }

    // ------------------------------------------------------------------- home

    private fun showHome() {
        editor?.release()
        editor = null
        store.load()

        val col = column()

        // header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(logo(46))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        names.addView(Ui.title(this, "Phoenicx", 21f))
        names.addView(Ui.label(this, "Sticker Maker", 13f, Ui.MUTED))
        header.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Ui.label(this, "v" + versionName(), 11.5f, Ui.MUTED).apply {
            background = Ui.round(this@MainActivity, Ui.SURFACE2, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        col.addView(header, lp(-1, -2, 4))

        // hero
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.gradient(this@MainActivity, 24, Ui.ACCENT, android.graphics.Color.parseColor("#B04BFF"), Ui.FIRE)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        hero.addView(Ui.title(this, "Create a sticker", 22f).apply { setTextColor(android.graphics.Color.WHITE) })
        hero.addView(
            Ui.label(this, "Cut any video, put it in a frame, add your own voice, then send it to WhatsApp.", 13.5f,
                android.graphics.Color.parseColor("#E6FFFFFF")),
            lp(-1, -2, 6)
        )
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tiles.addView(tile(R.drawable.ic_video, "Phone video", "From gallery") {
            if (checkRoom()) {
                saveName()
                startActivityForResult(
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "video/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    },
                    REQ_PICK
                )
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        tiles.addView(tile(R.drawable.ic_link, "Paste a link", "YouTube · Instagram") {
            if (checkRoom()) {
                saveName()
                promptLink()
            }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        hero.addView(tiles, lp(-1, -2, 18))
        col.addView(hero, lp(-1, -2, 20))

        // pack
        val packHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        packHead.addView(Ui.title(this, "My sticker pack", 17f), LinearLayout.LayoutParams(0, -2, 1f))
        packHead.addView(Ui.label(this, "${store.stickers.size} / ${PackStore.MAX}", 12f, Ui.TEXT).apply {
            typeface = Ui.MEDIUM
            background = Ui.round(this@MainActivity, Ui.ACCENT_SOFT, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        col.addView(packHead, lp(-1, -2, 26))

        val pack = Ui.card(this)
        pack.addView(Ui.label(this, "Pack name", 12f, Ui.MUTED))
        val ne = EditText(this).apply {
            setText(store.name)
            setTextColor(Ui.TEXT)
            textSize = 15f
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(40))
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = Ui.round(this@MainActivity, Ui.SURFACE2, 12, Ui.STROKE)
        }
        nameEdit = ne
        pack.addView(ne, lp(-1, -2, 6))

        if (store.stickers.isEmpty()) {
            pack.addView(
                Ui.label(this, "No stickers yet.\nMake one from a video above.", 13.5f, Ui.MUTED).apply {
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(26), dp(8), dp(26))
                    background = Ui.round(this@MainActivity, Ui.SURFACE2, 14)
                },
                lp(-1, -2, 14)
            )
        } else {
            val cell = (resources.displayMetrics.widthPixels - dp(36) - dp(32) - dp(16)) / 3
            var row: LinearLayout? = null
            for ((i, s) in store.stickers.withIndex()) {
                if (i % 3 == 0) {
                    row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    pack.addView(row, lp(-1, -2, if (i == 0) 14 else 8))
                }
                val iv = ImageView(this).apply {
                    background = Ui.round(this@MainActivity, Ui.SURFACE2, 14)
                    setPadding(dp(6), dp(6), dp(6), dp(6))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(Ui.animated(File(store.dir, s.file)))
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

        val addBtn = Ui.action(this, "Add pack to WhatsApp", R.drawable.ic_send, 2) { addToWhatsApp() }
        if (!store.isReady()) addBtn.alpha = 0.55f
        pack.addView(addBtn, lp(-1, dp(52), 16))
        pack.addView(
            Ui.label(
                this,
                if (store.isReady()) "Tap a sticker to delete it. WhatsApp asks you to confirm the pack."
                else "WhatsApp needs at least ${PackStore.MIN} stickers in a pack. Tap a sticker to delete it.",
                12f, Ui.MUTED
            ).apply { gravity = Gravity.CENTER },
            lp(-1, -2, 8)
        )
        col.addView(pack, lp(-1, -2, 10))

        // sound sticker guide
        col.addView(Ui.title(this, "Sound stickers", 17f), lp(-1, -2, 26))
        val guide = Ui.card(this)
        val steps = listOf(
            "Open a video and pick the part",
            "Choose the sound: the video's own, your voice or an audio file",
            "Export → Make sound sticker clip (saved to the gallery)",
            "In WhatsApp: sticker button → Create → pick the clip → keep the sound"
        )
        for ((i, st) in steps.withIndex()) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            r.addView(Ui.label(this, "${i + 1}", 12f, Ui.TEXT).apply {
                typeface = Ui.MEDIUM
                gravity = Gravity.CENTER
                background = Ui.circle(Ui.ACCENT_SOFT)
            }, LinearLayout.LayoutParams(dp(26), dp(26)))
            r.addView(Ui.label(this, st, 13f, Ui.TEXT).apply { setPadding(dp(12), 0, 0, 0) },
                LinearLayout.LayoutParams(0, -2, 1f))
            guide.addView(r, lp(-1, -2, if (i == 0) 0 else 10))
        }
        col.addView(guide, lp(-1, -2, 10))

        col.addView(
            Ui.label(this, "Made by Phoenicx  ·  phoenicx.org", 12f, Ui.MUTED).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, dp(8))
                setOnClickListener {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://phoenicx.org")))
                    } catch (_: Exception) {
                    }
                }
            },
            lp(-1, -2, 22)
        )
        page(col)
    }

    private fun tile(icon: Int, title: String, sub: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.pressable(
            this@MainActivity,
            Ui.round(this@MainActivity, android.graphics.Color.parseColor("#33FFFFFF"), 16), 16
        )
        isClickable = true
        setPadding(dp(14), dp(14), dp(14), dp(14))
        addView(Ui.icon(this@MainActivity, icon, 26, android.graphics.Color.WHITE))
        addView(Ui.label(this@MainActivity, title, 15f, android.graphics.Color.WHITE).apply { typeface = Ui.MEDIUM }, lp(-2, -2, 10))
        addView(Ui.label(this@MainActivity, sub, 11.5f, android.graphics.Color.parseColor("#CCFFFFFF")), lp(-2, -2, 2))
        setOnClickListener { onClick() }
    }

    private fun checkRoom(): Boolean {
        if (store.stickers.size >= PackStore.MAX) {
            toast("A pack can hold ${PackStore.MAX} stickers")
            return false
        }
        return true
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

    // ------------------------------------------------------------ video links

    private fun promptLink(prefill: String = "") {
        var start = prefill
        if (start.isEmpty()) {
            try {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val t = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                if (URL_REGEX.containsMatchIn(t)) start = URL_REGEX.find(t)!!.value
            } catch (_: Exception) {
            }
        }
        val input = EditText(this).apply {
            setText(start)
            hint = "https://…"
            setSingleLine()
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Paste a video link")
            .setMessage("YouTube, Instagram and many other sites work. Only use videos you are allowed to use.")
            .setView(input)
            .setPositiveButton("Open") { _, _ ->
                val m = URL_REGEX.find(input.text.toString())
                if (m != null) startDownload(m.value) else toast("That doesn't look like a link")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startDownload(url: String) {
        downloading = true
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(90), dp(28), dp(28))
        }
        col.addView(logo(84))
        col.addView(Ui.title(this, "Opening the video", 20f).apply { gravity = Gravity.CENTER }, lp(-2, -2, 22))
        col.addView(Ui.label(this, url, 12f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, lp(-1, -2, 6))
        col.addView(ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(Ui.ACCENT)
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { topMargin = dp(28) })
        val status: TextView = Ui.label(this, "Starting… the first time can take a little longer", 13f, Ui.MUTED).apply {
            gravity = Gravity.CENTER
        }
        col.addView(status, lp(-1, -2, 16))
        col.addView(Ui.label(this, "Nothing is downloaded now. Only the part you choose is fetched when you export.",
            12f, Ui.MUTED).apply { gravity = Gravity.CENTER }, lp(-1, -2, 10))
        col.addView(Ui.action(this, "Cancel", 0, 1) {
            downloading = false
            LinkDownloader.cancel()
            showHome()
        }, lp(-1, dp(48), 30))
        page(col)

        Thread {
            try {
                val stream = LinkDownloader.resolve(this, url) { line ->
                    runOnUiThread { if (downloading) status.text = line }
                }
                RemoteMedia.headers = stream.headers
                RemoteMedia.audioUrl = stream.audioUrl
                var info: VideoInfo? = if (stream.width > 0 && stream.height > 0 && stream.durationMs >= 300)
                    VideoInfo(stream.durationMs, stream.width, stream.height) else null
                if (info == null) info = VideoInfo.readRemote(Uri.parse(stream.url), stream.headers)
                runOnUiThread {
                    if (downloading) {
                        downloading = false
                        if (info == null) {
                            showHome()
                            toast("Could not play this video")
                        } else {
                            openVideo(Uri.parse(stream.url), info)
                        }
                    }
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    if (downloading) {
                        downloading = false
                        showHome()
                        AlertDialog.Builder(this)
                            .setTitle("Could not open the link")
                            .setMessage((t.message ?: t.javaClass.simpleName).take(600))
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        }.start()
    }

    // ----------------------------------------------------------------- editor

    private fun openVideo(uri: Uri, known: VideoInfo? = null) {
        if (!RemoteMedia.isRemote(uri)) {
            RemoteMedia.audioUrl = null
            RemoteMedia.headers = emptyMap()
        }
        val info = known ?: VideoInfo.read(this, uri)
        if (info == null) {
            toast("Can't read this video")
            showHome()
            return
        }
        val host = object : EditorHost {
            override fun back() {
                showHome()
            }

            override fun saveSticker(file: File, emoji: String, thumb: Bitmap) {
                store.add(file, emoji, thumb)
                toast("Sticker added")
                showHome()
            }

            override fun requestMic(cb: (Boolean) -> Unit) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    cb(true)
                } else {
                    pendingMic = cb
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                }
            }

            override fun pickAudio(cb: (Uri?) -> Unit) {
                pendingAudio = cb
                startActivityForResult(
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "audio/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    },
                    REQ_AUDIO
                )
            }

            override fun shareClip(uri: Uri) {
                val i = Intent(Intent.ACTION_SEND).apply {
                    type = "video/mp4"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val wa = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull {
                    try { packageManager.getPackageInfo(it, 0); true } catch (_: Exception) { false }
                }
                try {
                    if (wa != null) {
                        i.setPackage(wa)
                        startActivity(i)
                    } else {
                        startActivity(Intent.createChooser(i, "Share clip"))
                    }
                } catch (_: Exception) {
                    toast("Could not open WhatsApp")
                }
            }

            override fun openWhatsApp() {
                for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
                    val i = packageManager.getLaunchIntentForPackage(pkg)
                    if (i != null) {
                        startActivity(i)
                        return
                    }
                }
                toast("WhatsApp was not found")
            }
        }
        val ev = EditorView(this, host, uri, info)
        editor = ev
        setContentView(ev)
    }

    private fun handleIncoming(i: Intent?) {
        if (i == null || i.action != Intent.ACTION_SEND) return
        val stream: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (stream != null && (i.type ?: "").startsWith("video")) {
            openVideo(stream)
            return
        }
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val m = URL_REGEX.find(text) ?: return
        if (store.stickers.size >= PackStore.MAX) {
            toast("A pack can hold ${PackStore.MAX} stickers")
            return
        }
        startDownload(m.value)
    }

    // --------------------------------------------------------------- lifecycle

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_PICK -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) openVideo(uri)
            }
            REQ_AUDIO -> {
                val cb = pendingAudio
                pendingAudio = null
                cb?.invoke(if (resultCode == RESULT_OK) data?.data else null)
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

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MIC) {
            val cb = pendingMic
            pendingMic = null
            cb?.invoke(grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            downloading -> {
                downloading = false
                LinkDownloader.cancel()
                showHome()
            }
            editor != null -> showHome()
            else -> super.onBackPressed()
        }
    }

    override fun onPause() {
        super.onPause()
        if (editor == null && !downloading) nameEdit?.let { saveName() }
        editor?.pausePlayback()
    }

    override fun onDestroy() {
        editor?.release()
        super.onDestroy()
    }

    companion object {
        private const val REQ_PICK = 101
        private const val REQ_WA = 200
        private const val REQ_AUDIO = 102
        private const val REQ_MIC = 300
        private val URL_REGEX = Regex("https?://\\S+")
    }
}
