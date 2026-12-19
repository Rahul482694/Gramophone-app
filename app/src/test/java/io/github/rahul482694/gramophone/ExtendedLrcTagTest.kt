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
package io.github.rahul482694.gramophone

import io.github.rahul482694.gramophone.logic.utils.SemanticLyrics
import io.github.rahul482694.gramophone.logic.utils.parseLrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A file with the extended LRC tags that romanized and translated lyrics carry.
 *
 * The shape is the one he hit on his phone: a Korean track whose file holds its words, a
 * romanization and a translation, with tags like [x-romanized:8240:...] on their own lines. The
 * page drew every one of them as a line of lyrics. The words here are invented; only the tag
 * layout is real.
 */
class ExtendedLrcTagTest {

    private val tagged = """
        [ti:An Invented Song]
        [ar:An Invented Artist]
        [al:An Invented Album]
        [au:Somebody]
        [length:03:21]
        [offset:0]
        [x-romanized:8240:a pa teu a pa teu]
        [x-translated:8240:Apartment, apartment]
        [x-romanized-words:9882:a pa teu a pa teu]
        [00:01.00]First line of the invented song
        [00:05.00]Second line of the invented song
        [00:09.00][x-romanized:9000:romaji of the third line]Third line of the invented song
        [00:13.00]Fourth line of the invented song
    """.trimIndent()

    @Test
    fun tagsAreNotLyrics() {
        val parsed = parseLrc(tagged, trimEnabled = true, multiLineEnabled = true)
        assertNotNull(parsed)
        assertTrue(parsed is SemanticLyrics.SyncedLyrics)
        val lines = (parsed as SemanticLyrics.SyncedLyrics).text.map { it.text.trim() }
        assertEquals(listOf(
            "First line of the invented song",
            "Second line of the invented song",
            "Third line of the invented song",
            "Fourth line of the invented song"
        ), lines)
        assertFalse(lines.any { it.startsWith("[") })
        assertFalse(lines.any { it.contains("x-romanized") })
        assertFalse(lines.any { it.contains("x-translated") })
    }

    @Test
    fun aTagOnATimedLineLeavesTheWords() {
        val parsed = parseLrc(tagged, trimEnabled = true, multiLineEnabled = true)!!
                as SemanticLyrics.SyncedLyrics
        val third = parsed.text.first { it.text.contains("Third line") }
        assertFalse(third.text.contains("romaji"))
    }

    /** The plain words the database sends have no tags at all, and must still come through. */
    @Test
    fun plainWordsAreUnaffected() {
        val parsed = parseLrc(
            "First line of the invented song\nSecond line of the invented song",
            trimEnabled = true, multiLineEnabled = true
        )
        assertTrue(parsed is SemanticLyrics.UnsyncedLyrics)
        assertEquals(2, (parsed as SemanticLyrics.UnsyncedLyrics).unsyncedText.size)
    }
}
