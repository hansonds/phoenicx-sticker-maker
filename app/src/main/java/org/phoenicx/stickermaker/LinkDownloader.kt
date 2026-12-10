package org.phoenicx.stickermaker

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest

/**
 * Finds a direct, playable stream address for a link (YouTube, Instagram and many other sites)
 * with yt-dlp. Nothing is downloaded here: the editor plays the stream and only the chosen
 * part is fetched when the sticker is made.
 */
object LinkDownloader {
    private const val FORMAT =
        "best[height<=720][protocol^=http][ext=mp4]/best[protocol^=http][ext=mp4]/best[protocol^=http]/best"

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

    private fun tryResolve(url: String, extractor: String?): String? {
        val req = YoutubeDLRequest(url)
        req.addOption("-f", FORMAT)
        req.addOption("--no-playlist")
        req.addOption("--socket-timeout", "20")
        if (extractor != null) req.addOption("--extractor-args", extractor)
        val info = YoutubeDL.getInstance().getInfo(req)
        val direct = info.url
        return if (!direct.isNullOrBlank() && direct.startsWith("http")) direct else null
    }

    private fun resolveAll(url: String, progress: (String) -> Unit, errors: MutableList<String>): String? {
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

    /** Blocks until done. Returns the direct stream address. */
    fun resolve(ctx: Context, url: String, progress: (String) -> Unit): String {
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
