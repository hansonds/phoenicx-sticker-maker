package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView

/** Basic facts about a video. Width/height are as displayed (rotation applied). */
class VideoInfo(val durationMs: Long, val width: Int, val height: Int) {
    companion object {
        fun readRemote(uri: Uri, headers: Map<String, String>): VideoInfo? {
            val m = MediaMetadataRetriever()
            return try {
                m.setDataSource(uri.toString(), headers)
                val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                var w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                var h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                if (dur < 300 || w <= 0 || h <= 0) null else VideoInfo(dur, w, h)
            } catch (e: Exception) {
                null
            } finally {
                try { m.release() } catch (_: Exception) {}
            }
        }

        fun read(ctx: Context, uri: Uri): VideoInfo? {
            val m = MediaMetadataRetriever()
            return try {
                m.setDataSource(ctx, uri)
                val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                var w = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                var h = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                if (rot == 90 || rot == 270) {
                    val t = w; w = h; h = t
                }
                if (dur < 300 || w <= 0 || h <= 0) null else VideoInfo(dur, w, h)
            } catch (e: Exception) {
                null
            } finally {
                try { m.release() } catch (_: Exception) {}
            }
        }
    }
}

/**
 * A video surface that can be scaled and moved like any other view
 * (TextureView + MediaPlayer).
 */
class VideoPlayerView(ctx: Context) : TextureView(ctx), TextureView.SurfaceTextureListener {

    private var mp: MediaPlayer? = null
    private var surface: Surface? = null
    private var uri: Uri? = null

    var prepared = false
        private set
    var onPrepared: (() -> Unit)? = null

    var volume: Float = 0f
        set(v) {
            field = v
            try { mp?.setVolume(v, v) } catch (_: Exception) {}
        }

    init {
        surfaceTextureListener = this
    }

    var onError: ((String) -> Unit)? = null

    fun load(u: Uri) {
        uri = u
        if (isAvailable) open()
    }

    private fun open() {
        releasePlayer()
        val u = uri ?: return
        val st = surfaceTexture ?: return
        val p = MediaPlayer()
        try {
            val s = Surface(st)
            surface = s
            if (RemoteMedia.isRemote(u)) p.setDataSource(context, u, RemoteMedia.headers) else p.setDataSource(context, u)
            p.setSurface(s)
            p.setOnPreparedListener {
                prepared = true
                try { it.setVolume(volume, volume) } catch (_: Exception) {}
                onPrepared?.invoke()
            }
            p.setOnErrorListener { _, what, extra -> onError?.invoke("Player error $what/$extra"); true }
            p.prepareAsync()
            mp = p
        } catch (e: Exception) {
            onError?.invoke(e.message ?: e.javaClass.simpleName)
            try { p.release() } catch (_: Exception) {}
        }
    }

    fun releasePlayer() {
        prepared = false
        try { mp?.release() } catch (_: Exception) {}
        mp = null
        try { surface?.release() } catch (_: Exception) {}
        surface = null
    }

    fun position(): Int = if (prepared) {
        try { mp?.currentPosition ?: 0 } catch (_: Exception) { 0 }
    } else 0

    val playing: Boolean
        get() = prepared && try { mp?.isPlaying == true } catch (_: Exception) { false }

    fun seek(ms: Long) {
        if (prepared) try { mp?.seekTo(ms, MediaPlayer.SEEK_CLOSEST) } catch (_: Exception) {}
    }

    fun play() {
        if (prepared) try { mp?.start() } catch (_: Exception) {}
    }

    fun pause() {
        if (prepared) try { mp?.pause() } catch (_: Exception) {}
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
        if (uri != null) open()
    }

    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}

    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        releasePlayer()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
}
