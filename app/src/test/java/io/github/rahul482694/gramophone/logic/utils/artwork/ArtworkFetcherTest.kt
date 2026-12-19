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
package io.github.rahul482694.gramophone.logic.utils.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The search answer has to arrive on the screen as covers he can pick from.
 *
 * The JSON is the shape iTunes Search returns, trimmed to the fields that are used; the titles are
 * invented so nothing copyrighted lands in the repository.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArtworkFetcherTest {

    private val answer = """
        {"resultCount":3,"results":[
          {"wrapperType":"track","artistName":"Test Artist","collectionName":"Test Album",
           "trackName":"Tenderly",
           "artworkUrl100":"https://is1.mzstatic.com/image/thumb/Music1/v4/aa/100x100bb.jpg"},
          {"wrapperType":"track","artistName":"Other Artist","collectionName":"Other Album",
           "trackName":"Tenderly",
           "artworkUrl100":"https://is1.mzstatic.com/image/thumb/Music2/v4/bb/100x100bb.png"},
          {"wrapperType":"track","artistName":"No Cover","collectionName":"Nothing",
           "trackName":"Tenderly"}
        ]}
    """.trimIndent()

    @Test
    fun `each result with a cover becomes a candidate at the large size`() {
        val candidates = ArtworkFetcher.parse(answer)
        assertEquals(2, candidates.size)
        assertEquals("Test Artist", candidates[0].artist)
        assertEquals("Test Album", candidates[0].album)
        assertEquals("Tenderly", candidates[0].title)
        assertTrue(
            "the thumbnail was not raised to the cover size: ${candidates[0].artworkUrl}",
            candidates[0].artworkUrl.endsWith("/600x600bb.jpg")
        )
        assertTrue(candidates[0].thumbnailUrl.contains("100x100bb"))
    }

    @Test
    fun `a result without a cover is dropped rather than shown as a blank`() {
        val candidates = ArtworkFetcher.parse(answer)
        assertTrue(candidates.none { it.artist == "No Cover" })
    }

    @Test
    fun `an answer that is not what was expected gives no candidates`() {
        assertTrue(ArtworkFetcher.parse("not json").isEmpty())
        assertTrue(ArtworkFetcher.parse("""{"resultCount":0,"results":[]}""").isEmpty())
    }

    @Test
    fun `the large url keeps the rest of the address`() {
        assertEquals(
            "https://is1.mzstatic.com/image/thumb/Music1/v4/aa/600x600bb.jpg",
            ArtworkFetcher.largeUrl("https://is1.mzstatic.com/image/thumb/Music1/v4/aa/100x100bb.jpg")
        )
    }
}
