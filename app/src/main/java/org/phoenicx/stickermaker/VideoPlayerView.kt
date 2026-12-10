package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters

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
 * (TextureView + ExoPlayer). Online videos with a separate sound stream
 * are played with picture and sound together.
 */
class VideoPlayerView(ctx: Context) : TextureView(ctx), TextureView.SurfaceTextureListener {

    private var player: ExoPlayer? = null
    private var surface: Surface? = null
    private var uri: Uri? = null

    var prepared = false
        private set
    var onPrepared: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    var volume: Float = 1f
        set(v) {
            field = v
            try { player?.volume = v } catch (_: Exception) {}
        }

    init {
        surfaceTextureListener = this
    }

    fun load(u: Uri) {
        uri = u
        if (isAvailable) open()
    }

    private fun open() {
        releasePlayer()
        val u = uri ?: return
        val st = surfaceTexture ?: return
        try {
            val s = Surface(st)
            surface = s
            val p = ExoPlayer.Builder(context).build()
            p.setVideoSurface(s)
            p.volume = volume
            p.repeatMode = Player.REPEAT_MODE_OFF
            p.setSeekParameters(SeekParameters.EXACT)
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY && !prepared) {
                        prepared = true
                        onPrepared?.invoke()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    onError?.invoke(error.errorCodeName + (error.message?.let { ": $it" } ?: ""))
                }
            })
            p.setMediaSource(RemoteMedia.playerSource(context, u))
            p.prepare()
            player = p
        } catch (e: Exception) {
            onError?.invoke(e.message ?: e.javaClass.simpleName)
        }
    }

    fun releasePlayer() {
        prepared = false
        try { player?.release() } catch (_: Exception) {}
        player = null
        try { surface?.release() } catch (_: Exception) {}
        surface = null
    }

    fun position(): Int = if (prepared) {
        try { (player?.currentPosition ?: 0L).toInt() } catch (_: Exception) { 0 }
    } else 0

    /** True while playback is wanted (also while it is still loading). */
    val playing: Boolean
        get() = prepared && try { player?.playWhenReady == true } catch (_: Exception) { false }

    fun seek(ms: Long) {
        if (prepared) try { player?.seekTo(ms) } catch (_: Exception) {}
    }

    fun play() {
        if (prepared) try { player?.play() } catch (_: Exception) {}
    }

    fun pause() {
        if (prepared) try { player?.pause() } catch (_: Exception) {}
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
