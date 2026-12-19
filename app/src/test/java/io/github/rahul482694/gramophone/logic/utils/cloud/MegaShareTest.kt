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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Reading a Mega link, which is the whole of what a share needs before any request is made.
 *
 * The handles and keys here are invented: a public repo must not carry a real share link.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MegaShareTest {

    @Test
    fun readsAFileLink() {
        val link = MegaShare.parse("https://mega.nz/file/AbCdEf12#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkLmMnN")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FILE, link!!.kind)
        assertEquals("AbCdEf12", link.handle)
        assertEquals(32, link.key.size)
    }

    @Test
    fun readsAFolderLink() {
        val link = MegaShare.parse("https://mega.nz/folder/ZzYyXx99#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkLmMnN")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FOLDER, link!!.kind)
        assertEquals("ZzYyXx99", link.handle)
    }

    @Test
    fun refusesSomethingThatIsNotALink() {
        assertNull(MegaShare.parse("https://example.com/file/abc#def"))
        assertNull(MegaShare.parse(""))
        assertNull(MegaShare.parse("https://mega.nz/file/AbCdEf12"))
    }

    @Test
    fun readsTheUrlSafeAlphabet() {
        // Mega writes its keys with - and _ instead of + and /, and without padding.
        val withUrlSafe = MegaShare.decodeKey("Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkLmMnN")
        val withStandard = MegaShare.decodeKey("Kk3+/xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkLmMnN")
        assertEquals(withStandard!!.toList(), withUrlSafe!!.toList())
    }

    @Test
    fun writesALinkBackInTheFormThePlayerNeeds() {
        val link = MegaShare.parse("https://mega.nz/file/AbCdEf12#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkLmMnN")!!
        val text = MegaShare.linkText(link)
        assert(text.startsWith("mega:file:AbCdEf12:"))
    }
}
