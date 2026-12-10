package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a slice of a video into a WhatsApp animated sticker:
 * 512 x 512 animated WebP, under 500 KB, 10 seconds at most.
 */
object StickerEncoder {
    const val SIZE = 512
    const val MAX_BYTES = 490_000 // WhatsApp limit is 500 KB, keep a little margin
    const val MAX_LEN_MS = 10_000L

    class Cancelled : Exception()

    class Result(
        val file: File,
        val bytes: Int,
        val frames: Int,
        val frameMs: Int,
        val quality: Int,
        val thumb: Bitmap
    )

    private fun compressStill(bmp: Bitmap, quality: Int, out: ByteArrayOutputStream) {
        val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY
        else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        bmp.compress(fmt, quality, out)
    }

    fun encode(
        ctx: Context,
        uri: Uri,
        startMs: Long,
        endMs: Long,
        fps: Int,
        fit: Boolean,
        crop: Float,
        progress: (String, Int) -> Unit,
        cancelled: () -> Boolean
    ): Result {
        val mmr = MediaMetadataRetriever()
        val raw = File(ctx.cacheDir, "frames.raw")
        try {
            mmr.setDataSource(ctx, uri)
            var vw = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                ?: throw IllegalStateException("Cannot read video size")
            var vh = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                ?: throw IllegalStateException("Cannot read video size")
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) {
                val t = vw; vw = vh; vh = t
            }

            val lenMs = min(endMs - startMs, MAX_LEN_MS)
            val n = (lenMs * fps / 1000).toInt().coerceIn(2, 200)
            val stepMs = 1000.0 / fps

            // Scale and position of the video inside the 512 x 512 canvas
            val scale = if (fit) min(SIZE.toFloat() / vw, SIZE.toFloat() / vh)
            else max(SIZE.toFloat() / vw, SIZE.toFloat() / vh)
            val dw = max(2, (vw * scale).roundToInt())
            val dh = max(2, (vh * scale).roundToInt())
            val dx = if (dw > SIZE) -(dw - SIZE) * crop.coerceIn(0f, 1f) else (SIZE - dw) / 2f
            val dy = if (dh > SIZE) -(dh - SIZE) * crop.coerceIn(0f, 1f) else (SIZE - dh) / 2f

            // Step 1: read every frame once and keep it as raw pixels on disk
            val frameBytes = SIZE * SIZE * 4
            val buf = ByteBuffer.allocate(frameBytes)
            val canvasBmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBmp)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var thumb: Bitmap? = null

            BufferedOutputStream(FileOutputStream(raw), 1 shl 20).use { os ->
                for (i in 0 until n) {
                    if (cancelled()) throw Cancelled()
                    progress("Reading frames ${i + 1}/$n", i * 40 / n)
                    val tUs = ((startMs + i * stepMs) * 1000).toLong()
                    val src = mmr.getScaledFrameAtTime(
                        tUs, MediaMetadataRetriever.OPTION_CLOSEST, dw, dh
                    )
                    if (src != null) {
                        canvasBmp.eraseColor(0)
                        canvas.drawBitmap(src, dx, dy, paint)
                        src.recycle()
                        buf.clear()
                        canvasBmp.copyPixelsToBuffer(buf)
                        if (thumb == null) thumb = Bitmap.createScaledBitmap(canvasBmp, 96, 96, true)
                    } else if (i == 0) {
                        throw IllegalStateException("Could not read the first frame of the video")
                    }
                    os.write(buf.array(), 0, frameBytes) // repeats the previous frame if one was missing
                }
            }

            // Step 2: compress and assemble, lowering quality (then frame rate) until it fits
            val rf = RandomAccessFile(raw, "r")
            val fb = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
            val tmp = ByteArray(frameBytes)
            val still = ByteArrayOutputStream(64 * 1024)

            fun attempt(idx: List<Int>, quality: Int, durMs: Int, pct: Int, label: String): ByteArray {
                val stills = ArrayList<ByteArray>(idx.size)
                for ((k, fi) in idx.withIndex()) {
                    if (cancelled()) throw Cancelled()
                    progress(label, pct + (k * 8 / idx.size))
                    rf.seek(fi.toLong() * frameBytes)
                    rf.readFully(tmp)
                    fb.copyPixelsFromBuffer(ByteBuffer.wrap(tmp))
                    fb.setHasAlpha(fit)
                    still.reset()
                    compressStill(fb, quality, still)
                    stills.add(still.toByteArray())
                }
                return WebpMuxer.build(stills, durMs, SIZE, SIZE)
            }

            try {
                for (dec in 1..3) {
                    val idx = (0 until n step dec).toList()
                    if (idx.size < 2) break
                    val durMs = (1000.0 / fps * dec).roundToInt().coerceAtLeast(20)
                    val fpsLabel = "Compressing (${(1000 / durMs)} fps)"

                    var best: ByteArray? = null
                    var bestQ = 0
                    var out = attempt(idx, 80, durMs, 45, fpsLabel)
                    if (out.size <= MAX_BYTES) {
                        best = out; bestQ = 80
                    } else {
                        out = attempt(idx, 15, durMs, 55, fpsLabel)
                        if (out.size <= MAX_BYTES) {
                            best = out; bestQ = 15
                            var lo = 15
                            var hi = 79
                            var pct = 65
                            while (hi - lo > 4) {
                                val mid = (lo + hi) / 2
                                val o = attempt(idx, mid, durMs, pct, fpsLabel)
                                pct = min(90, pct + 6)
                                if (o.size <= MAX_BYTES) {
                                    best = o; bestQ = mid; lo = mid
                                } else hi = mid
                            }
                        }
                    }
                    if (best != null) {
                        val outFile = File(ctx.cacheDir, "sticker_out.webp")
                        outFile.writeBytes(best)
                        progress("Done", 100)
                        return Result(outFile, best.size, idx.size, durMs, bestQ, thumb!!)
                    }
                }
            } finally {
                rf.close()
                fb.recycle()
            }
            throw IllegalStateException(
                "Could not fit this clip under 500 KB. Try a shorter clip or a lower frame rate."
            )
        } finally {
            try { mmr.release() } catch (_: Exception) {}
            raw.delete()
        }
    }
}
