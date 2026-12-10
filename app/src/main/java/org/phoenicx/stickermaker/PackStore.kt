package org.phoenicx.stickermaker

import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** One sticker pack stored in the app's private folder. */
class PackStore(ctx: Context) {

    class Sticker(val file: String, val emoji: String)

    val dir: File = File(ctx.filesDir, "pack").also { it.mkdirs() }
    private val meta = File(dir, "pack.json")

    var name = "My Stickers"
    var version = 1
    val stickers = mutableListOf<Sticker>()

    init {
        load()
    }

    fun load() {
        stickers.clear()
        if (!meta.exists()) return
        try {
            val j = JSONObject(meta.readText())
            name = j.optString("name", name)
            version = j.optInt("version", 1)
            val a = j.optJSONArray("stickers") ?: JSONArray()
            for (i in 0 until a.length()) {
                val s = a.getJSONObject(i)
                if (File(dir, s.getString("file")).exists()) {
                    stickers.add(Sticker(s.getString("file"), s.optString("emoji", "😀")))
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun save() {
        val a = JSONArray()
        for (s in stickers) a.put(JSONObject().put("file", s.file).put("emoji", s.emoji))
        meta.writeText(
            JSONObject().put("name", name).put("version", version).put("stickers", a).toString()
        )
    }

    fun rename(newName: String) {
        if (newName == name) return
        name = newName
        version++
        save()
    }

    fun add(src: File, emoji: String, thumb: Bitmap?) {
        val id = "s" + System.currentTimeMillis()
        src.copyTo(File(dir, "$id.webp"), overwrite = true)
        if (thumb != null) {
            FileOutputStream(File(dir, "$id.png")).use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        stickers.add(Sticker("$id.webp", emoji))
        version++
        refreshTray()
        save()
    }

    fun remove(index: Int) {
        val s = stickers.getOrNull(index) ?: return
        File(dir, s.file).delete()
        File(dir, s.file.removeSuffix(".webp") + ".png").delete()
        stickers.removeAt(index)
        version++
        refreshTray()
        save()
    }

    private fun refreshTray() {
        val tray = File(dir, TRAY)
        val first = stickers.firstOrNull()
        if (first == null) {
            tray.delete()
            return
        }
        val png = File(dir, first.file.removeSuffix(".webp") + ".png")
        if (png.exists()) png.copyTo(tray, overwrite = true)
    }

    fun isReady(): Boolean = stickers.size >= MIN && File(dir, TRAY).exists()

    companion object {
        const val ID = "phoenicx_my_stickers"
        const val TRAY = "tray.png"
        const val MIN = 3
        const val MAX = 30
    }
}
