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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The writer is checked by reading the file back with a reader written here, not by asking the
 * writer what it did. The acceptance run then reads the same file with `ffprobe` on the runner,
 * which is a third opinion again.
 */
class TagWriterTest {

    private val png: ByteArray = run {
        // A PNG header carries the pixel size, which the FLAC picture block needs.
        val out = ByteArray(33)
        byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A).copyInto(out, 0)
        putBe(out, 8, 13)
        "IHDR".toByteArray(Charsets.ISO_8859_1).copyInto(out, 12)
        putBe(out, 16, 600)
        putBe(out, 20, 600)
        out
    }

    @Test
    fun `an mp3 gets its words and picture written into the tag`() {
        val file = File.createTempFile("tagwriter", ".mp3")
        try {
            // An old tag with a wrong title in front of a fake frame, which must survive.
            val audio = ByteArray(4096) { (it % 251).toByte() }
            val old = id3Tag("TIT2" to "Wrong Title".toByteArray(Charsets.UTF_16))
            file.writeBytes(old + audio)

            val result = TagWriter.write(
                file,
                TagWriter.Tags(title = "Tenderly", artist = "Chet Baker", album = "Chet Baker Sings",
                    artwork = png)
            )
            assertTrue(result.message ?: "", result.written)

            val bytes = file.readBytes()
            val frames = readId3Frames(bytes)
            assertEquals("Tenderly", frames["TIT2"]?.let { utf16(it) })
            assertEquals("Chet Baker", frames["TPE1"]?.let { utf16(it) })
            assertEquals("Chet Baker Sings", frames["TALB"]?.let { utf16(it) })
            val picture = frames["APIC"]
            assertTrue("no picture frame", picture != null)
            assertTrue("the picture bytes are not in the frame",
                picture!!.toString(Charsets.ISO_8859_1).contains("image/png"))
            // The audio frames are still at the end of the file, unchanged.
            val audioStart = 10 + syncSafe(bytes, 6)
            assertTrue(audioStart in 1 until bytes.size)
            assertEquals(audio.size, bytes.size - audioStart)
            assertTrue(audio.contentEquals(bytes.copyOfRange(audioStart, bytes.size)))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a flac keeps its stream info and gains a comment and a picture`() {
        val file = File.createTempFile("tagwriter", ".flac")
        try {
            val streamInfo = ByteArray(34) { 0x11 }
            val audio = ByteArray(2048) { (it % 97).toByte() }
            file.writeBytes(
                "fLaC".toByteArray(Charsets.ISO_8859_1) +
                        blockHeader(false, 0, streamInfo.size) + streamInfo +
                        blockHeader(false, 4, 0) +
                        blockHeader(true, 1, 0) +
                        audio
            )

            val result = TagWriter.write(
                file,
                TagWriter.Tags(title = "Tenderly", artist = "Chet Baker", album = "Sings",
                    artwork = png)
            )
            assertTrue(result.message ?: "", result.written)

            val bytes = file.readBytes()
            val blocks = readFlacBlocks(bytes)
            assertEquals("stream info moved", 0, blocks.first().first)
            assertTrue("stream info changed", blocks.first().second.contentEquals(streamInfo))
            val comment = blocks.firstOrNull { it.first == 4 }?.second
            assertTrue("no comment block", comment != null)
            val text = comment!!.toString(Charsets.UTF_8)
            assertTrue("title missing: $text", text.contains("TITLE=Tenderly"))
            assertTrue("artist missing: $text", text.contains("ARTIST=Chet Baker"))
            assertTrue("album missing: $text", text.contains("ALBUM=Sings"))
            val picture = blocks.firstOrNull { it.first == 6 }?.second
            assertTrue("no picture block", picture != null)
            assertEquals("front cover", 3, beInt(picture!!, 0))
            assertEquals("the picture width", 600, beInt(picture, 8 + "image/png".length + 4))
            assertTrue("the audio after the metadata was lost",
                bytes.copyOfRange(bytes.size - audio.size, bytes.size).contentEquals(audio))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a format it cannot write is refused instead of damaged`() {
        val file = File.createTempFile("tagwriter", ".m4a")
        try {
            val original = ByteArray(512) { 0x2A }
            file.writeBytes(original)
            val result = TagWriter.write(file, TagWriter.Tags(title = "Tenderly"))
            assertFalse(result.written)
            assertEquals("m4a", result.format)
            assertTrue("the file was changed anyway", original.contentEquals(file.readBytes()))
        } finally {
            file.delete()
        }
    }

    // ---------------------------------------------------------------- readers used only here

    private fun readId3Frames(bytes: ByteArray): Map<String, ByteArray> {
        val frames = HashMap<String, ByteArray>()
        val end = 10 + syncSafe(bytes, 6)
        var p = 10
        while (p + 10 <= end) {
            val id = String(bytes, p, 4, Charsets.ISO_8859_1)
            if (id.isBlank() || id[0] == '\u0000') break
            val size = beInt(bytes, p + 4)
            if (size <= 0 || p + 10 + size > bytes.size) break
            frames[id] = bytes.copyOfRange(p + 10, p + 10 + size)
            p += 10 + size
        }
        return frames
    }

    private fun utf16(frame: ByteArray): String =
        String(frame, 1, frame.size - 1, Charsets.UTF_16)

    private fun readFlacBlocks(bytes: ByteArray): List<Pair<Int, ByteArray>> {
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        var p = 4
        while (p + 4 <= bytes.size) {
            val header = bytes[p].toInt() and 0xFF
            val type = header and 0x7F
            val length = ((bytes[p + 1].toInt() and 0xFF) shl 16) or
                    ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)
            if (p + 4 + length > bytes.size) break
            blocks.add(type to bytes.copyOfRange(p + 4, p + 4 + length))
            p += 4 + length
            if (header and 0x80 != 0) break
        }
        return blocks
    }

    private fun id3Tag(vararg frames: Pair<String, ByteArray>): ByteArray {
        val body = frames.sumOf { 10 + it.second.size } + 64
        val out = ByteArray(10 + body)
        "ID3".toByteArray(Charsets.ISO_8859_1).copyInto(out, 0)
        out[3] = 3
        out[6] = ((body shr 21) and 0x7F).toByte()
        out[7] = ((body shr 14) and 0x7F).toByte()
        out[8] = ((body shr 7) and 0x7F).toByte()
        out[9] = (body and 0x7F).toByte()
        var p = 10
        for ((id, data) in frames) {
            id.toByteArray(Charsets.ISO_8859_1).copyInto(out, p)
            putBe(out, p + 4, data.size)
            data.copyInto(out, p + 10)
            p += 10 + data.size
        }
        return out
    }

    private fun blockHeader(last: Boolean, type: Int, length: Int): ByteArray {
        val out = ByteArray(4)
        out[0] = ((if (last) 0x80 else 0) or type).toByte()
        out[1] = ((length shr 16) and 0xFF).toByte()
        out[2] = ((length shr 8) and 0xFF).toByte()
        out[3] = (length and 0xFF).toByte()
        return out
    }

    private fun syncSafe(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0x7F) shl 21) or ((bytes[at + 1].toInt() and 0x7F) shl 14) or
                ((bytes[at + 2].toInt() and 0x7F) shl 7) or (bytes[at + 3].toInt() and 0x7F)

    private fun putBe(out: ByteArray, at: Int, value: Int) {
        out[at] = ((value shr 24) and 0xFF).toByte()
        out[at + 1] = ((value shr 16) and 0xFF).toByte()
        out[at + 2] = ((value shr 8) and 0xFF).toByte()
        out[at + 3] = (value and 0xFF).toByte()
    }

    private fun beInt(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
}
