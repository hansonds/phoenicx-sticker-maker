package org.phoenicx.stickermaker

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import java.io.File

/** Records a voice clip from the microphone (AAC in an .m4a file). */
class VoiceRecorder(private val ctx: Context) {
    private var rec: MediaRecorder? = null
    private var startedAt = 0L

    val file = File(ctx.cacheDir, "voice.m4a")
    var recording = false
        private set
    var lengthMs = 0L
        private set

    fun start(): Boolean {
        stop()
        return try {
            if (file.exists()) file.delete()
            val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else @Suppress("DEPRECATION") MediaRecorder()
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
            rec = r
            recording = true
            startedAt = System.currentTimeMillis()
            lengthMs = 0
            true
        } catch (e: Exception) {
            rec?.release()
            rec = null
            recording = false
            false
        }
    }

    fun elapsedMs(): Long = if (recording) System.currentTimeMillis() - startedAt else lengthMs

    fun stop() {
        val r = rec ?: return
        val ms = System.currentTimeMillis() - startedAt
        try {
            r.stop()
            lengthMs = ms
        } catch (_: Exception) {
            // stopped too quickly: nothing usable was recorded
            lengthMs = 0
            file.delete()
        }
        try { r.release() } catch (_: Exception) {}
        rec = null
        recording = false
    }

    val hasRecording: Boolean get() = !recording && lengthMs > 300 && file.exists()
}

/** Plays a short audio clip so the user can listen to it. */
class AudioPreview(private val ctx: Context) {
    private var mp: MediaPlayer? = null

    val playing: Boolean
        get() = try { mp?.isPlaying == true } catch (_: Exception) { false }

    fun play(uri: Uri, onEnd: () -> Unit) {
        stop()
        try {
            val p = MediaPlayer()
            p.setDataSource(ctx, uri)
            p.setOnCompletionListener {
                stop()
                onEnd()
            }
            p.setOnPreparedListener { it.start() }
            p.prepareAsync()
            mp = p
        } catch (e: Exception) {
            stop()
            onEnd()
        }
    }

    fun stop() {
        try { mp?.release() } catch (_: Exception) {}
        mp = null
    }
}
