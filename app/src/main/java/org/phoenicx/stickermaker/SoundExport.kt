package org.phoenicx.stickermaker

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File

/**
 * Makes a short square MP4 with sound. WhatsApp's own sticker maker turns this clip
 * into a "sound sticker": it keeps the video's audio track.
 */
object SoundExport {

    class Params(
        val videoUri: Uri,
        val startMs: Long,
        val endMs: Long,
        val zoom: Float,
        val tx: Float,
        val ty: Float,
        val shape: Shape,
        /** keep the video's own sound */
        val keepOriginal: Boolean,
        /** extra sound mixed in (recorded voice or a file), or null */
        val extraAudio: Uri?
    )

    private fun maskBitmap(shape: Shape): Bitmap {
        val size = 512
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.BLACK)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        c.drawPath(shape.path(size.toFloat()), p)
        return b
    }

    /** Must be called on the main thread. Returns the Transformer so the caller can cancel it. */
    fun start(
        ctx: Context,
        p: Params,
        out: File,
        onDone: (Throwable?) -> Unit
    ): Transformer {
        if (out.exists()) out.delete()

        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(p.startMs)
            .setEndPositionMs(p.endMs)
            .build()
        val videoItem = MediaItem.Builder().setUri(p.videoUri).setClippingConfiguration(clip).build()

        val effects = ArrayList<Effect>()
        effects.add(
            Presentation.createForWidthAndHeight(512, 512, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        )
        if (p.zoom != 1f || p.tx != 0f || p.ty != 0f) {
            val z = p.zoom
            val dx = p.tx / 256f
            val dy = -p.ty / 256f
            effects.add(MatrixTransformation {
                Matrix().apply {
                    postScale(z, z)
                    postTranslate(dx, dy)
                }
            })
        }
        if (!p.shape.isFull) {
            val overlay: TextureOverlay = BitmapOverlay.createStaticBitmapOverlay(maskBitmap(p.shape))
            effects.add(OverlayEffect(ImmutableList.of(overlay)))
        }

        // Online videos may have their sound as a separate stream
        val remote = RemoteMedia.isRemote(p.videoUri)
        val separateAudio = if (remote) RemoteMedia.audioUrl else null
        val videoEdited = EditedMediaItem.Builder(videoItem)
            .setRemoveAudio(!p.keepOriginal || separateAudio != null)
            .setEffects(Effects(emptyList(), effects))
            .build()

        val sequences = ArrayList<EditedMediaItemSequence>()
        sequences.add(EditedMediaItemSequence.Builder(videoEdited).build())

        if (p.keepOriginal && separateAudio != null) {
            val origItem = MediaItem.Builder()
                .setUri(separateAudio)
                .setClippingConfiguration(clip)
                .build()
            val origEdited = EditedMediaItem.Builder(origItem).setRemoveVideo(true).build()
            sequences.add(EditedMediaItemSequence.Builder(origEdited).build())
        }

        if (p.extraAudio != null) {
            val audioClip = MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(0)
                .setEndPositionMs(p.endMs - p.startMs)
                .build()
            val audioItem = MediaItem.Builder()
                .setUri(p.extraAudio)
                .setClippingConfiguration(audioClip)
                .build()
            val audioEdited = EditedMediaItem.Builder(audioItem).setRemoveVideo(true).build()
            sequences.add(EditedMediaItemSequence.Builder(audioEdited).build())
        }

        val composition = Composition.Builder(sequences).build()

        val transformer = Transformer.Builder(ctx)
            .apply { if (remote) setAssetLoaderFactory(RemoteMedia.assetLoaderFactory(ctx)) }
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    onDone(null)
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    onDone(exportException)
                }
            })
            .build()
        transformer.start(composition, out.absolutePath)
        return transformer
    }

    /** 0..100, or -1 if not known yet. */
    fun progress(t: Transformer): Int {
        val h = ProgressHolder()
        val state = t.getProgress(h)
        return if (state == Transformer.PROGRESS_STATE_AVAILABLE) h.progress else -1
    }

    /** Copies the clip into the phone's gallery (Movies/Phoenicx). */
    fun saveToGallery(ctx: Context, file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Phoenicx_sound_" + System.currentTimeMillis() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Phoenicx")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { os ->
            file.inputStream().use { it.copyTo(os) }
        } ?: return null
        val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
        return uri
    }
}
