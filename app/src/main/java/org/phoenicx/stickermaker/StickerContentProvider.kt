package org.phoenicx.stickermaker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes our sticker pack to WhatsApp using its sticker content-provider contract.
 */
class StickerContentProvider : ContentProvider() {

    private val matcher = UriMatcher(UriMatcher.NO_MATCH)
    private lateinit var authority: String

    override fun onCreate(): Boolean {
        authority = context!!.packageName + ".stickercontentprovider"
        matcher.addURI(authority, "metadata", METADATA_ALL)
        matcher.addURI(authority, "metadata/*", METADATA_ONE)
        matcher.addURI(authority, "stickers/*", STICKERS)
        matcher.addURI(authority, "stickers_asset/*/*", ASSET)
        return true
    }

    private fun store() = PackStore(context!!)

    override fun query(
        uri: Uri, projection: Array<String>?, selection: String?,
        selectionArgs: Array<String>?, sortOrder: String?
    ): Cursor? = when (matcher.match(uri)) {
        METADATA_ALL, METADATA_ONE -> metadata(uri)
        STICKERS -> stickers(uri)
        else -> null
    }

    private fun metadata(uri: Uri): Cursor {
        val c = MatrixCursor(
            arrayOf(
                "sticker_pack_identifier", "sticker_pack_name", "sticker_pack_publisher",
                "sticker_pack_icon", "android_play_store_link", "ios_app_download_link",
                "sticker_pack_publisher_email", "sticker_pack_publisher_website",
                "sticker_pack_privacy_policy_website", "sticker_pack_license_agreement_website",
                "image_data_version", "whatsapp_will_not_cache_stickers", "animated_sticker_pack"
            )
        )
        val s = store()
        if (s.stickers.isNotEmpty()) {
            c.addRow(
                arrayOf<Any>(
                    PackStore.ID, s.name, "Phoenicx", PackStore.TRAY, "", "",
                    "hanson.in@outlook.com", "https://phoenicx.org", "", "",
                    s.version.toString(), 0, 1
                )
            )
        }
        c.setNotificationUri(context!!.contentResolver, uri)
        return c
    }

    private fun stickers(uri: Uri): Cursor {
        val c = MatrixCursor(arrayOf("sticker_file_name", "sticker_emoji", "sticker_accessibility_text"))
        val id = uri.lastPathSegment
        if (id == PackStore.ID) {
            for (st in store().stickers) c.addRow(arrayOf<Any>(st.file, st.emoji, "Animated sticker"))
        }
        c.setNotificationUri(context!!.contentResolver, uri)
        return c
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor? {
        if (matcher.match(uri) != ASSET) throw FileNotFoundException("Unknown uri $uri")
        val seg = uri.pathSegments
        if (seg.size != 3 || seg[1] != PackStore.ID) throw FileNotFoundException("Unknown pack")
        val dir = store().dir
        val f = File(dir, seg[2])
        if (!f.canonicalPath.startsWith(dir.canonicalPath + File.separator) || !f.exists()) {
            throw FileNotFoundException("No such file")
        }
        return AssetFileDescriptor(
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY),
            0, AssetFileDescriptor.UNKNOWN_LENGTH
        )
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        METADATA_ALL -> "vnd.android.cursor.dir/vnd.$authority.metadata"
        METADATA_ONE -> "vnd.android.cursor.item/vnd.$authority.metadata"
        STICKERS -> "vnd.android.cursor.dir/vnd.$authority.stickers"
        ASSET -> if (uri.lastPathSegment?.endsWith(".png") == true) "image/png" else "image/webp"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    companion object {
        private const val METADATA_ALL = 1
        private const val METADATA_ONE = 2
        private const val STICKERS = 3
        private const val ASSET = 4
    }
}
