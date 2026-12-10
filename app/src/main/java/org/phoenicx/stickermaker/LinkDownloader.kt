package org.phoenicx.stickermaker

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.transformer.AssetLoader
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.ExoPlayerAssetLoader
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import org.json.JSONObject

/**
 * The online video that is open in the editor.
 * Many sites (YouTube) give the picture and the sound as two separate streams:
 * [audioUrl] is the separate sound stream, or null when the video stream already has sound.
 */
object RemoteMedia {
    @Volatile
    var headers: Map<String, String> = emptyMap()

    @Volatile
    var audioUrl: String? = null

    private const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    fun isRemote(u: Uri) = u.scheme == "http" || u.scheme == "https"

    /** Builds media sources; online addresses get the headers the site needs. */
    fun mediaSourceFactory(ctx: Context): MediaSource.Factory {
        val h = headers
        val ua = h.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value ?: DEFAULT_UA
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(20_000)
            .setReadTimeoutMs(20_000)
            .setUserAgent(ua)
            .setDefaultRequestProperties(h.filterKeys { !it.equals("User-Agent", true) })
        return DefaultMediaSourceFactory(DefaultDataSource.Factory(ctx.applicationContext, http))
    }

    /** Media source for the player: picture and (if separate) sound together. */
    fun playerSource(ctx: Context, video: Uri): MediaSource {
        val f = mediaSourceFactory(ctx)
        val v = f.createMediaSource(MediaItem.fromUri(video))
        val a = audioUrl
        return if (isRemote(video) && a != null) {
            MergingMediaSource(true, true, v, f.createMediaSource(MediaItem.fromUri(a)))
        } else v
    }

    /** For Media3 Transformer exports reading online addresses. */
    fun assetLoaderFactory(ctx: Context): AssetLoader.Factory =
        ExoPlayerAssetLoader.Factory(
            ctx.applicationContext,
            DefaultDecoderFactory.Builder(ctx.applicationContext).build(),
            Clock.DEFAULT,
            mediaSourceFactory(ctx)
        )
}

class Stream(
    val url: String,
    val audioUrl: String?,
    val headers: Map<String, String>,
    val durationMs: Long,
    val width: Int,
    val height: Int
)

/**
 * Finds direct, playable stream addresses for a link (YouTube, Instagram and many other sites)
 * with yt-dlp. Nothing is downloaded here: the editor plays the stream and only the chosen
 * part is fetched when the sticker is made. Low resolution is enough for a 512 px sticker.
 */
object LinkDownloader {
    private const val FORMAT =
        // one stream with picture + sound, small
        "b[height<=480][vcodec^=avc1][protocol^=http]/b[height<=480][protocol^=http]/" +
            // picture and sound as separate streams, small
            "bv*[height<=480][vcodec^=avc1][protocol^=http]+ba[ext=m4a][protocol^=http]/" +
            "bv*[height<=480][protocol^=http]+ba[protocol^=http]/" +
            // anything that works
            "b[height<=720][protocol^=http]/bv*[height<=720][protocol^=http]+ba[protocol^=http]/" +
            "b[protocol^=http]/bv*[protocol^=http]+ba[protocol^=http]/b/bv*+ba"

    // Different YouTube "player clients" - one of them usually works when another is blocked.
    private val ATTEMPTS = listOf<String?>(
        null,
        "youtube:player_client=android_vr",
        "youtube:player_client=tv",
        "youtube:player_client=web_safari",
        "youtube:player_client=ios",
        "youtube:player_client=mweb",
        "youtube:player_client=android"
    )

    @Volatile
    private var ready = false

    @Volatile
    private var cancelled = false

    private fun init(ctx: Context) {
        if (!ready) {
            synchronized(this) {
                if (!ready) {
                    YoutubeDL.getInstance().init(ctx.applicationContext)
                    ready = true
                }
            }
        }
    }

    fun cancel() {
        cancelled = true
    }

    private fun isYoutube(url: String) = url.contains("youtube.com") || url.contains("youtu.be")

    private fun headersOf(o: JSONObject?): Map<String, String> {
        val out = HashMap<String, String>()
        if (o != null) for (k in o.keys()) out[k] = o.optString(k)
        return out
    }

    private fun hasVideo(f: JSONObject) = f.optString("vcodec", "") != "none"
    private fun hasAudio(f: JSONObject) = f.optString("acodec", "") != "none"

    private fun tryResolve(url: String, extractor: String?): Stream? {
        val req = YoutubeDLRequest(url)
        req.addOption("-f", FORMAT)
        req.addOption("--no-playlist")
        req.addOption("--dump-json")
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", "20")
        if (extractor != null) req.addOption("--extractor-args", extractor)
        val resp = YoutubeDL.getInstance().execute(req, "phoenicx_info") { _, _, _ -> }
        val line = resp.out.lines().lastOrNull { it.trim().startsWith("{") } ?: return null
        val j = JSONObject(line)
        val durMs = (j.optDouble("duration", 0.0) * 1000).toLong()

        val rf = j.optJSONArray("requested_formats")
        if (rf != null && rf.length() >= 2) {
            var v: JSONObject? = null
            var a: JSONObject? = null
            for (i in 0 until rf.length()) {
                val f = rf.getJSONObject(i)
                if (v == null && hasVideo(f)) v = f
                else if (a == null && hasAudio(f)) a = f
            }
            val vu = v?.optString("url", "").orEmpty()
            if (!vu.startsWith("http")) return null
            val au = a?.optString("url", "")?.takeIf { it.startsWith("http") }
            val h = headersOf(v!!.optJSONObject("http_headers") ?: j.optJSONObject("http_headers"))
            return Stream(vu, au, h, durMs, v.optInt("width", 0), v.optInt("height", 0))
        }

        val direct = j.optString("url", "")
        if (!direct.startsWith("http")) return null
        return Stream(
            direct, null, headersOf(j.optJSONObject("http_headers")),
            durMs, j.optInt("width", 0), j.optInt("height", 0)
        )
    }

    private fun resolveAll(url: String, progress: (String) -> Unit, errors: MutableList<String>): Stream? {
        val list = if (isYoutube(url)) ATTEMPTS else listOf<String?>(null)
        for ((i, a) in list.withIndex()) {
            if (cancelled) throw InterruptedException("Cancelled")
            progress(if (i == 0) "Reading the link…" else "Trying another way (${i + 1}/${list.size})…")
            try {
                val r = tryResolve(url, a)
                if (r != null) return r
                errors.add("No playable stream found")
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                errors.add(e.message ?: e.javaClass.simpleName)
            }
        }
        return null
    }

    /** Blocks until done. */
    fun resolve(ctx: Context, url: String, progress: (String) -> Unit): Stream {
        cancelled = false
        init(ctx)
        val errors = ArrayList<String>()
        resolveAll(url, progress, errors)?.let { return it }

        // Sites change often. Update the link reader once and try again.
        progress("Updating the link reader…")
        try {
            YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext)
        } catch (_: Throwable) {
        }
        resolveAll(url, progress, errors)?.let { return it }

        val last = errors.lastOrNull { it.isNotBlank() } ?: "unknown error"
        val msg = last.lines().filter { it.isNotBlank() && !it.startsWith("WARNING") }
            .takeLast(3).joinToString("\n").ifBlank { last }
        throw IllegalStateException(msg.take(500))
    }
}
