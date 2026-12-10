package org.phoenicx.stickermaker

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File

/** Fetches only the chosen part of an online video into a small local file. */
object ClipFetcher {
    /** Must be called on the main thread. */
    fun start(
        ctx: Context,
        url: Uri,
        startMs: Long,
        endMs: Long,
        out: File,
        onDone: (Throwable?) -> Unit
    ): Transformer {
        if (out.exists()) out.delete()
        val clip = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(startMs)
            .setEndPositionMs(endMs)
            .build()
        val item = MediaItem.Builder().setUri(url).setClippingConfiguration(clip).build()
        val edited = EditedMediaItem.Builder(item).setRemoveAudio(true).build()
        val t = Transformer.Builder(ctx)
            .setAssetLoaderFactory(RemoteMedia.assetLoaderFactory(ctx))
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: androidx.media3.transformer.Composition, exportResult: ExportResult) {
                    onDone(null)
                }

                override fun onError(
                    composition: androidx.media3.transformer.Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    onDone(exportException)
                }
            })
            .build()
        t.start(edited, out.absolutePath)
        return t
    }
}
