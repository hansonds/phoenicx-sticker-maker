package org.phoenicx.stickermaker

import java.io.ByteArrayOutputStream

/**
 * Builds an animated WebP file out of several single-frame WebP files.
 * Android can only write still WebP images, so we wrap each still frame in an
 * ANMF chunk ourselves (pure Kotlin, no native libraries needed).
 */
object WebpMuxer {

    private class Parsed(val chunks: List<Pair<String, ByteArray>>, val hasAlpha: Boolean)

    private fun u32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun tag(b: ByteArray, o: Int): String = String(b, o, 4, Charsets.US_ASCII)

    private fun parse(data: ByteArray): Parsed {
        require(data.size > 20 && tag(data, 0) == "RIFF" && tag(data, 8) == "WEBP") { "Not a WebP image" }
        val out = ArrayList<Pair<String, ByteArray>>()
        var alpha = false
        var p = 12
        while (p + 8 <= data.size) {
            val id = tag(data, p)
            val len = u32(data, p + 4)
            val start = p + 8
            if (len < 0 || start + len > data.size) break
            when (id) {
                "ALPH" -> {
                    alpha = true
                    out.add(id to data.copyOfRange(start, start + len))
                }
                "VP8 " -> out.add(id to data.copyOfRange(start, start + len))
                "VP8L" -> {
                    alpha = true
                    out.add(id to data.copyOfRange(start, start + len))
                }
            }
            p = start + len + (len and 1)
        }
        require(out.any { it.first == "VP8 " || it.first == "VP8L" }) { "No image data in frame" }
        return Parsed(out, alpha)
    }

    private fun put16(o: ByteArrayOutputStream, v: Int) {
        o.write(v and 0xFF)
        o.write((v shr 8) and 0xFF)
    }

    private fun put24(o: ByteArrayOutputStream, v: Int) {
        put16(o, v)
        o.write((v shr 16) and 0xFF)
    }

    private fun put32(o: ByteArrayOutputStream, v: Int) {
        put24(o, v)
        o.write((v shr 24) and 0xFF)
    }

    private fun chunk(o: ByteArrayOutputStream, id: String, data: ByteArray) {
        o.write(id.toByteArray(Charsets.US_ASCII))
        put32(o, data.size)
        o.write(data)
        if (data.size and 1 == 1) o.write(0)
    }

    /**
     * @param frames still WebP files, all of size width x height
     * @param frameDurationMs how long each frame is shown
     */
    fun build(frames: List<ByteArray>, frameDurationMs: Int, width: Int, height: Int): ByteArray {
        require(frames.isNotEmpty()) { "No frames" }
        val parsed = frames.map { parse(it) }
        val alpha = parsed.any { it.hasAlpha }

        val body = ByteArrayOutputStream()
        body.write("WEBP".toByteArray(Charsets.US_ASCII))

        // VP8X: feature flags + canvas size
        val vp8x = ByteArrayOutputStream()
        vp8x.write(0x02 or (if (alpha) 0x10 else 0)) // animation (+ alpha) flag
        vp8x.write(0); vp8x.write(0); vp8x.write(0)   // reserved
        put24(vp8x, width - 1)
        put24(vp8x, height - 1)
        chunk(body, "VP8X", vp8x.toByteArray())

        // ANIM: background colour (transparent) + loop count 0 = forever
        val anim = ByteArrayOutputStream()
        put32(anim, 0)
        put16(anim, 0)
        chunk(body, "ANIM", anim.toByteArray())

        for (p in parsed) {
            val f = ByteArrayOutputStream()
            put24(f, 0)               // x / 2
            put24(f, 0)               // y / 2
            put24(f, width - 1)
            put24(f, height - 1)
            put24(f, frameDurationMs)
            f.write(if (alpha) 0x01 else 0x00) // dispose to background, alpha-blend
            for ((id, data) in p.chunks) chunk(f, id, data)
            chunk(body, "ANMF", f.toByteArray())
        }

        val bodyBytes = body.toByteArray()
        val out = ByteArrayOutputStream(bodyBytes.size + 8)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        put32(out, bodyBytes.size)
        out.write(bodyBytes)
        return out.toByteArray()
    }
}
