package org.phoenicx.stickermaker

import android.content.Context
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File

/**
 * Downloads a video from a link (YouTube, Instagram and many other sites) with yt-dlp.
 * The downloaded file is kept in the app's cache folder.
 */
object LinkDownloader {
    private const val PROCESS_ID = "phoenicx_dl"

    @Volatile
    private var ready = false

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
        try {
            YoutubeDL.getInstance().destroyProcessById(PROCESS_ID)
        } catch (_: Throwable) {
        }
    }

    /** Blocks until done. [progress] gets a percentage and the last log line. */
    fun download(ctx: Context, url: String, progress: (Float, String) -> Unit): File {
        init(ctx)
        val dir = File(ctx.cacheDir, "dl")
        dir.deleteRecursively()
        dir.mkdirs()

        fun run() {
            val req = YoutubeDLRequest(url)
            req.addOption("-f", "best[height<=720][ext=mp4]/best[ext=mp4]/best")
            req.addOption("--no-playlist")
            req.addOption("--no-mtime")
            req.addOption("-o", dir.absolutePath + "/clip.%(ext)s")
            YoutubeDL.getInstance().execute(req, PROCESS_ID) { p, _, line -> progress(p, line) }
        }

        try {
            run()
        } catch (first: Exception) {
            // Sites change often. Update the downloader once and try again.
            progress(0f, "Updating downloader…")
            try {
                YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext)
            } catch (_: Throwable) {
            }
            dir.deleteRecursively()
            dir.mkdirs()
            run()
        }

        return dir.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.length() }
            ?: throw IllegalStateException("The download finished but no video file was found")
    }
}
