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
package io.github.rahul482694.gramophone.logic.utils.cloud

import io.github.rahul482694.gramophone.logic.utils.SemanticLyrics
import io.github.rahul482694.gramophone.logic.utils.parseLrc
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The database's answer has to reach the lyrics page in one piece.
 *
 * LRCLIB answers with timed lyrics when it has them and plain ones when it does not, and the plain
 * ones have never been through the page before: the page has only ever shown lyrics that came out of
 * a file. The JSON here is the shape the API returns, with invented words so nothing copyrighted
 * lands in the repository.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LrcLibClientTest {

    private val plainAnswer = """
        {"id":1,"name":"A Song","trackName":"A Song","artistName":"An Artist",
         "albumName":"An Album","duration":244.0,"instrumental":false,"hasWordSync":false,
         "plainLyrics":"First line of the invented song\nSecond line of the invented song",
         "syncedLyrics":null}
    """.trimIndent()

    private val timedAnswer = """
        {"id":2,"name":"A Song","trackName":"A Song","artistName":"An Artist",
         "albumName":"An Album","duration":244.0,"instrumental":false,"hasWordSync":false,
         "plainLyrics":"First line of the invented song",
         "syncedLyrics":"[00:01.00] First line of the invented song"}
    """.trimIndent()

    @Test
    fun plainLyricsArePreferredOnlyWhenThereAreNoTimedOnes() {
        val plain = LrcLibClient.parse(plainAnswer)
        assertNotNull(plain)
        assertEquals(
            "First line of the invented song\nSecond line of the invented song", plain!!.text
        )

        val timed = LrcLibClient.parse(timedAnswer)
        assertNotNull(timed)
        assertTrue(timed!!.text!!.startsWith("[00:01.00]"))
    }

    @Test
    fun anAnswerWithNoWordsIsNotAnAnswer() {
        assertNull(
            LrcLibClient.parse(
                """{"trackName":"A Song","plainLyrics":null,"syncedLyrics":null}"""
            )
        )
    }

    /** The plain words have to come out of the parser as lines the page can draw. */
    @Test
    fun plainWordsBecomeLines() {
        val text = LrcLibClient.parse(plainAnswer)!!.text!!
        val parsed = parseLrc(text, trimEnabled = true, multiLineEnabled = true)
        assertNotNull(parsed)
        assertTrue(parsed is SemanticLyrics.UnsyncedLyrics)
        val lines = (parsed as SemanticLyrics.UnsyncedLyrics).unsyncedText
        assertEquals(2, lines.size)
        assertEquals("First line of the invented song", lines[0].first)
        assertEquals("Second line of the invented song", lines[1].first)
    }

    /** Timed words have to arrive as lines with times, which is what the page follows. */
    @Test
    fun timedWordsBecomeSyncedLines() {
        val text = LrcLibClient.parse(timedAnswer)!!.text!!
        val parsed = parseLrc(text, trimEnabled = true, multiLineEnabled = true)
        assertNotNull(parsed)
        assertTrue(parsed is SemanticLyrics.SyncedLyrics)
        val lines = (parsed as SemanticLyrics.SyncedLyrics).text
        assertEquals(1, lines.size)
        assertEquals("First line of the invented song", lines[0].text.trim())
    }
}
