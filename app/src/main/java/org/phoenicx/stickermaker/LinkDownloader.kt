package org.phoenicx.stickermaker

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Finds a direct, playable stream address for a link (YouTube, Instagram and many other sites)
 * with yt-dlp. Nothing is downloaded here: the editor plays the stream and only the chosen
 * part is fetched when the sticker is made.
 */
/** Request headers the current online video needs (set by [LinkDownloader.resolve]). */
object RemoteMedia {
    @Volatile
    var headers: Map<String, String> = emptyMap()

    fun isRemote(u: android.net.Uri) = u.scheme == "http" || u.scheme == "https"

    /** Media3 source factory that sends the right headers. */
    fun mediaSourceFactory(ctx: Context): androidx.media3.exoplayer.source.MediaSource.Factory {
        val h = headers
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(h.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                ?: "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            .setDefaultRequestProperties(h.filterKeys { !it.equals("User-Agent", true) })
        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(ctx.applicationContext, http)
        )
    }
}

fun RemoteMedia.assetLoaderFactory(ctx: Context): androidx.media3.transformer.AssetLoader.Factory =
    androidx.media3.transformer.ExoPlayerAssetLoader.Factory(
        ctx.applicationContext,
        androidx.media3.transformer.DefaultDecoderFactory.Builder(ctx.applicationContext).build(),
        androidx.media3.common.util.Clock.DEFAULT,
        mediaSourceFactory(ctx)
    )

class Stream(val url: String, val headers: Map<String, String>, val durationMs: Long, val width: Int, val height: Int)

object LinkDownloader {
    private const val FORMAT =
        "best[height<=480][protocol^=http][ext=mp4]/best[height<=720][protocol^=http][ext=mp4]/" +
            "best[protocol^=http][ext=mp4]/best[protocol^=http]/bv*[height<=480][protocol^=http][ext=mp4]/best"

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

    private fun tryResolve(url: String, extractor: String?): Stream? {
        val req = YoutubeDLRequest(url)
        req.addOption("-f", FORMAT)
        req.addOption("--no-playlist")
        req.addOption("--dump-json")
        req.addOption("--socket-timeout", "20")
        if (extractor != null) req.addOption("--extractor-args", extractor)
        val resp = YoutubeDL.getInstance().execute(req, "phoenicx_info") { _, _, _ -> }
        val line = resp.out.lines().lastOrNull { it.trim().startsWith("{") } ?: return null
        val j = org.json.JSONObject(line)
        var direct = j.optString("url", "")
        var src: org.json.JSONObject = j
        if (direct.isBlank()) {
            val rf = j.optJSONArray("requested_formats")
            if (rf != null && rf.length() > 0) {
                src = rf.getJSONObject(0)
                direct = src.optString("url", "")
            }
        }
        if (!direct.startsWith("http")) return null
        val hdr = HashMap<String, String>()
        val hj = src.optJSONObject("http_headers") ?: j.optJSONObject("http_headers")
        if (hj != null) for (k in hj.keys()) hdr[k] = hj.optString(k)
        val dur = (j.optDouble("duration", 0.0) * 1000).toLong()
        return Stream(direct, hdr, dur, src.optInt("width", 0), src.optInt("height", 0))
    }

    private fun resolveAll(url: String, progress: (String) -> Unit, errors: MutableList<String>): Stream? {
        val list = if (isYoutube(url)) ATTEMPTS else listOf<String?>(null)
        for ((i, a) in list.withIndex()) {
            if (cancelled) throw InterruptedException("Cancelled")
            progress(if (i == 0) "Opening the link…" else "Trying another way (${i + 1}/${list.size})…")
            try {
                val r = tryResolve(url, a)
                if (r != null) return r
                errors.add("no playable address (${a ?: "default"})")
            } catch (e: InterruptedException) {
                throw e
            } catch (e: Throwable) {
                errors.add(e.message ?: e.javaClass.simpleName)
            }
        }
        return null
    }

    /** Blocks until done. Returns the stream. */
    fun resolve(ctx: Context, url: String, progress: (String) -> Unit): Stream {
        cancelled = false
        init(ctx)
        val errors = ArrayList<String>()
        resolveAll(url, progress, errors)?.let { return it }

        // Sites change often. Update the extractor once and try again.
        progress("Updating the link reader…")
        try {
            YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext)
        } catch (_: Throwable) {
        }
        resolveAll(url, progress, errors)?.let { return it }

        val last = errors.lastOrNull { it.isNotBlank() } ?: "unknown error"
        val msg = last.lines().filter { it.isNotBlank() }.takeLast(3).joinToString("\n")
        throw IllegalStateException(msg.take(500))
    }
}
