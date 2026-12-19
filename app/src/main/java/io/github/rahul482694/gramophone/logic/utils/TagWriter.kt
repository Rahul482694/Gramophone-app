/*
 *     Copyright (C) 2026 Rahul Bishnoi
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.github.rahul482694.gramophone.logic.utils

import java.io.File
import java.io.RandomAccessFile

/**
 * Writes a track's tags into the file itself, so a fix survives a rescan and shows up in any other
 * player. Nothing here reads from or writes to the app's database.
 *
 * Two formats are handled, because they are the ones that can be written correctly without a
 * third-party library: MP3 through an ID3v2.3 tag, and FLAC through its Vorbis comment and picture
 * blocks. Anything else says so instead of half-writing the file.
 */
object TagWriter {

    /** What to write. A null field is left out rather than cleared. */
    class Tags(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val artwork: ByteArray? = null,
    )

    /**
     * [written] is the only thing worth checking. [format] names what the file is, so the screen can
     * say why a file it cannot write was refused.
     */
    data class Result(val written: Boolean, val format: String, val message: String? = null)

    private const val ID3_PADDING = 1024

    fun write(file: File, tags: Tags): Result {
        if (!file.isFile || !file.canRead()) {
            return Result(false, "missing", "the file is not readable")
        }
        val head = ByteArray(4)
        try {
            RandomAccessFile(file, "r").use { it.readFully(head) }
        } catch (e: Exception) {
            return Result(false, "unreadable", e.message)
        }
        return try {
            when {
                file.extension.equals("mp3", true) || startsWithId3(head) -> writeMp3(file, tags)
                startsWithFlac(head) -> writeFlac(file, tags)
                else -> Result(false, file.extension.lowercase(), "this format is not written yet")
            }
        } catch (e: Exception) {
            Result(false, file.extension.lowercase(), e.message ?: e::class.java.simpleName)
        }
    }

    // ---------------------------------------------------------------- MP3 / ID3v2.3

    private fun writeMp3(file: File, tags: Tags): Result {
        val bytes = file.readBytes()
        var audioStart = 0
        if (startsWithId3(bytes)) {
            val size = syncSafe(bytes, 6)
            audioStart = 10 + size
            if (bytes[5].toInt() and 0x10 != 0) audioStart += 10
            if (audioStart > bytes.size) audioStart = bytes.size
        }
        // A trailing ID3v1 tag would still carry the old title in players that read it.
        var audioEnd = bytes.size
        if (audioEnd >= 128 && String(bytes, audioEnd - 128, 3, Charsets.ISO_8859_1) == "TAG") {
            audioEnd -= 128
        }

        val frames = ArrayList<ByteArray>(4)
        tags.title?.let { frames.add(textFrame("TIT2", it)) }
        tags.artist?.let { frames.add(textFrame("TPE1", it)) }
        tags.album?.let { frames.add(textFrame("TALB", it)) }
        tags.artwork?.let { frames.add(pictureFrame(it)) }

        val body = frames.sumOf { it.size } + ID3_PADDING
        val audio = audioEnd - audioStart
        val out = ByteArray(10 + body + audio)
        out[0] = 'I'.code.toByte()
        out[1] = 'D'.code.toByte()
        out[2] = '3'.code.toByte()
        out[3] = 3 // ID3v2.3, which every reader in the wild understands
        out[4] = 0
        out[5] = 0
        putSyncSafe(out, 6, body)
        var p = 10
        for (frame in frames) {
            frame.copyInto(out, p)
            p += frame.size
        }
        bytes.copyInto(out, 10 + body, audioStart, audioEnd)
        replace(file, out)
        return Result(true, "mp3")
    }

    private fun textFrame(id: String, value: String): ByteArray {
        // Encoding 1 is UTF-16 with a byte-order mark, so any script he types survives.
        val text = value.toByteArray(Charsets.UTF_16)
        val size = 1 + text.size
        val out = ByteArray(10 + size)
        id.toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        putBeInt(out, 4, size)
        out[10] = 1
        text.copyInto(out, 11)
        return out
    }

    private fun pictureFrame(image: ByteArray): ByteArray {
        val mime = if (isPng(image)) "image/png" else "image/jpeg"
        val mimeBytes = mime.toByteArray(Charsets.ISO_8859_1)
        val size = 1 + mimeBytes.size + 1 + 1 + 1 + image.size
        val out = ByteArray(10 + size)
        "APIC".toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        putBeInt(out, 4, size)
        var p = 10
        out[p++] = 0 // the description below is ISO-8859-1, so its terminator is one byte
        mimeBytes.copyInto(out, p)
        p += mimeBytes.size
        out[p++] = 0
        out[p++] = 3 // front cover
        out[p++] = 0 // empty description
        image.copyInto(out, p)
        return out
    }

    // ---------------------------------------------------------------- FLAC

    private fun writeFlac(file: File, tags: Tags): Result {
        val bytes = file.readBytes()
        var pos = 4
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        var audioStart = bytes.size
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val last = header and 0x80 != 0
            val type = header and 0x7F
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 3].toInt() and 0xFF)
            if (pos + 4 + length > bytes.size) break
            blocks.add(type to bytes.copyOfRange(pos + 4, pos + 4 + length))
            pos += 4 + length
            if (last) {
                audioStart = pos
                break
            }
        }
        if (blocks.isEmpty()) return Result(false, "flac", "no metadata blocks in the file")

        val rebuilt = ArrayList<Pair<Int, ByteArray>>(blocks.size + 2)
        // STREAMINFO has to stay first; everything else keeps its order.
        rebuilt.add(blocks[0])
        rebuilt.add(4 to vorbisComment(tags))
        tags.artwork?.let { rebuilt.add(6 to pictureBlock(it)) }
        for (i in 1 until blocks.size) {
            val type = blocks[i].first
            if (type == 4 || type == 6) continue // the old words and picture are replaced
            rebuilt.add(blocks[i])
        }

        val headerSize = rebuilt.sumOf { 4 + it.second.size }
        val out = ByteArray(4 + headerSize + (bytes.size - audioStart))
        "fLaC".toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        var p = 4
        for ((index, block) in rebuilt.withIndex()) {
            val last = if (index == rebuilt.size - 1) 0x80 else 0
            out[p] = (last or block.first).toByte()
            val length = block.second.size
            out[p + 1] = ((length shr 16) and 0xFF).toByte()
            out[p + 2] = ((length shr 8) and 0xFF).toByte()
            out[p + 3] = (length and 0xFF).toByte()
            block.second.copyInto(out, p + 4)
            p += 4 + length
        }
        bytes.copyInto(out, p, audioStart, bytes.size)
        replace(file, out)
        return Result(true, "flac")
    }

    private fun vorbisComment(tags: Tags): ByteArray {
        val vendor = "Gramophone".toByteArray(Charsets.UTF_8)
        val entries = ArrayList<ByteArray>(3)
        tags.title?.let { entries.add("TITLE=$it".toByteArray(Charsets.UTF_8)) }
        tags.artist?.let { entries.add("ARTIST=$it".toByteArray(Charsets.UTF_8)) }
        tags.album?.let { entries.add("ALBUM=$it".toByteArray(Charsets.UTF_8)) }
        var size = 4 + vendor.size + 4
        for (entry in entries) size += 4 + entry.size
        val out = ByteArray(size)
        putLeInt(out, 0, vendor.size)
        vendor.copyInto(out, 4)
        var p = 4 + vendor.size
        putLeInt(out, p, entries.size)
        p += 4
        for (entry in entries) {
            putLeInt(out, p, entry.size)
            entry.copyInto(out, p + 4)
            p += 4 + entry.size
        }
        return out
    }

    private fun pictureBlock(image: ByteArray): ByteArray {
        val mime = (if (isPng(image)) "image/png" else "image/jpeg").toByteArray(Charsets.ISO_8859_1)
        val (width, height) = imageSize(image)
        val out = ByteArray(4 + 4 + mime.size + 4 + 4 * 4 + 4 + image.size)
        var p = 0
        putBeInt(out, p, 3) // front cover
        p += 4
        putBeInt(out, p, mime.size)
        mime.copyInto(out, p + 4)
        p += 4 + mime.size
        putBeInt(out, p, 0) // no description
        p += 4
        putBeInt(out, p, width)
        putBeInt(out, p + 4, height)
        putBeInt(out, p + 8, 24) // colour depth
        putBeInt(out, p + 12, 0) // not indexed colour
        p += 16
        putBeInt(out, p, image.size)
        image.copyInto(out, p + 4)
        return out
    }

    /** The picture block wants the pixel size, which is in the image's own header. */
    private fun imageSize(image: ByteArray): Pair<Int, Int> {
        if (isPng(image) && image.size >= 24) {
            return beInt(image, 16) to beInt(image, 20)
        }
        var p = 2
        while (p + 9 < image.size) {
            if (image[p].toInt() and 0xFF != 0xFF) {
                p++
                continue
            }
            val marker = image[p + 1].toInt() and 0xFF
            val length = ((image[p + 2].toInt() and 0xFF) shl 8) or (image[p + 3].toInt() and 0xFF)
            // Every start-of-frame marker except the four that are not frames.
            val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isFrame && p + 9 < image.size) {
                val height = ((image[p + 5].toInt() and 0xFF) shl 8) or (image[p + 6].toInt() and 0xFF)
                val width = ((image[p + 7].toInt() and 0xFF) shl 8) or (image[p + 8].toInt() and 0xFF)
                return width to height
            }
            p += 2 + length
        }
        return 0 to 0
    }

    // ---------------------------------------------------------------- helpers

    private fun replace(file: File, content: ByteArray) {
        // Written beside the original and moved into place, so a failed write cannot leave a
        // half-written song behind.
        val temp = File(file.parentFile, file.name + ".writing")
        temp.writeBytes(content)
        if (!temp.renameTo(file)) {
            file.writeBytes(content)
            temp.delete()
        }
    }

    private fun startsWithId3(head: ByteArray) =
        head.size >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() &&
                head[2] == '3'.code.toByte()

    private fun startsWithFlac(head: ByteArray) =
        head.size >= 4 && head[0] == 'f'.code.toByte() && head[1] == 'L'.code.toByte() &&
                head[2] == 'a'.code.toByte() && head[3] == 'C'.code.toByte()

    private fun isPng(image: ByteArray) =
        image.size >= 8 && image[0] == 0x89.toByte() && image[1] == 'P'.code.toByte() &&
                image[2] == 'N'.code.toByte() && image[3] == 'G'.code.toByte()

    private fun syncSafe(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0x7F) shl 21) or ((bytes[at + 1].toInt() and 0x7F) shl 14) or
                ((bytes[at + 2].toInt() and 0x7F) shl 7) or (bytes[at + 3].toInt() and 0x7F)

    private fun putSyncSafe(out: ByteArray, at: Int, value: Int) {
        out[at] = ((value shr 21) and 0x7F).toByte()
        out[at + 1] = ((value shr 14) and 0x7F).toByte()
        out[at + 2] = ((value shr 7) and 0x7F).toByte()
        out[at + 3] = (value and 0x7F).toByte()
    }

    private fun putBeInt(out: ByteArray, at: Int, value: Int) {
        out[at] = ((value shr 24) and 0xFF).toByte()
        out[at + 1] = ((value shr 16) and 0xFF).toByte()
        out[at + 2] = ((value shr 8) and 0xFF).toByte()
        out[at + 3] = (value and 0xFF).toByte()
    }

    private fun putLeInt(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xFF).toByte()
        out[at + 1] = ((value shr 8) and 0xFF).toByte()
        out[at + 2] = ((value shr 16) and 0xFF).toByte()
        out[at + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun beInt(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
}
