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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The answers here follow GoFile's own API shape, and every name, id and link in them is invented:
 * a fixture in a public repo must not carry the account holder's files or his account id.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoFileClientTest {

    private val accountJson = """
        {"status":"ok","data":{"id":"00000000-1111-2222-3333-444444444444",
        "rootFolder":"55555555-6666-7777-8888-999999999999","tier":"standard"}}
    """.trimIndent()

    private val contentsJson = """
        {"status":"ok","data":{"id":"55555555-6666-7777-8888-999999999999","type":"folder",
        "children":{
        "aaa":{"id":"aaa","parentFolder":"55555555-6666-7777-8888-999999999999","name":"Song One.flac",
        "type":"file","size":12000000,"mimeType":"audio/flac",
        "link":"https://store-eu-par-1.gofile.io/download/web/aaa/Song%20One.flac"},
        "bbb":{"id":"bbb","parentFolder":"55555555-6666-7777-8888-999999999999","name":"A Clip.mp4",
        "type":"file","size":900000,"mimeType":"video/mp4",
        "link":"https://store-eu-par-1.gofile.io/download/web/bbb/A%20Clip.mp4"},
        "ccc":{"id":"ccc","parentFolder":"55555555-6666-7777-8888-999999999999","name":"An Old Tape",
        "type":"file","size":7000000,"mimeType":""},
        "ddd":{"id":"ddd","parentFolder":"55555555-6666-7777-8888-999999999999","name":"Nested",
        "type":"folder"}}}}
    """.trimIndent()

    @Test
    fun readsTheAccount() {
        val account = GoFileClient.parseAccount(accountJson)
        assertEquals("00000000-1111-2222-3333-444444444444", account?.id)
        assertEquals("55555555-6666-7777-8888-999999999999", account?.rootFolder)
        assertEquals("standard", account?.tier)
    }

    @Test
    fun refusesAnAnswerThatIsNotOk() {
        assertNull(GoFileClient.parseAccount("""{"status":"error-notPremium"}"""))
        assertTrue(GoFileClient.parseContents("""{"status":"error-notFound"}""").isEmpty())
    }

    @Test
    fun keepsFoldersAndFilesApart() {
        // The parser keeps folders now: the Cloud drive screen shows them. The file list is what
        // drops them, which is what this checks, so a folder can never be handed to the player.
        val entries = GoFileClient.parseContents(contentsJson)
        assertEquals(4, entries.size)
        val folder = entries.first { it.name == "Nested" }
        assertTrue(folder.isFolder)
        val files = entries.filterNot { it.isFolder }
        assertEquals(3, files.size)
        assertEquals("Song One.flac", files[0].name)
        assertEquals(12000000L, files[0].size)
    }

    @Test
    fun keepsTheDownloadLinkTheProviderHandsOut() {
        val files = GoFileClient.parseContents(contentsJson).filterNot { it.isFolder }
        assertEquals(
            "https://store-eu-par-1.gofile.io/download/web/aaa/Song%20One.flac",
            files[0].directUrl
        )
        // A file without a link still lists; the player then has nothing to stream from it.
        assertNull(files.first { it.name == "An Old Tape" }.directUrl)
    }

    @Test
    fun keepsOnlyWhatThePlayerCanPlay() {
        // "An Old Tape" has neither a type nor an extension, so nothing says it is audio and it stays
        // out: guessing from a name like that would put videos in the player as often as songs.
        val audio = GoFileClient.audioOnly(GoFileClient.parseContents(contentsJson))
        assertEquals(listOf("Song One.flac"), audio.map { it.name })
    }
}
