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
        val link = MegaShare.parse("https://mega.nz/file/AbCdEf12#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkL")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FILE, link!!.kind)
        assertEquals("AbCdEf12", link.handle)
        assertEquals(32, link.key.size)
    }

    @Test
    fun readsAFolderLink() {
        val link = MegaShare.parse("https://mega.nz/folder/ZzYyXx99#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkL")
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
        val withUrlSafe = MegaShare.decodeKey("Kk3-_xYzQqWw")
        val withStandard = MegaShare.decodeKey("Kk3+/xYzQqWw")
        assertEquals(withStandard!!.toList(), withUrlSafe!!.toList())
    }

    @Test
    fun writesALinkBackInTheFormThePlayerNeeds() {
        val link = MegaShare.parse("https://mega.nz/file/AbCdEf12#Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkL")!!
        val text = MegaShare.linkText(link)
        assert(text.startsWith("mega:file:AbCdEf12:"))
    }

    // ---- every form a Mega share link comes in ----

    private val fileKey = "Kk3-_xYzQqWwEeRrTtYyUuIiOoPpAsSdDfFgGhHjJkL"
    private val folderKey = "Kk3-_xYzQqWwEeRrTtYyUu"

    @Test
    fun readsALegacyFolderLink() {
        val link = MegaShare.parse("https://mega.nz/#F!AbCdEf12!$fileKey")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FOLDER, link!!.kind)
        assertEquals("AbCdEf12", link.handle)
        assertEquals(32, link.key.size)
    }

    @Test
    fun readsALegacyFileLink() {
        val link = MegaShare.parse("https://mega.nz/#!AbCdEf12!$fileKey")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FILE, link!!.kind)
        assertEquals("AbCdEf12", link.handle)
    }

    @Test
    fun readsAFolderLinkWithASubfolderPathAfterTheKey() {
        val link = MegaShare.parse("https://mega.nz/folder/AbCdEf12#$folderKey/folder/ZzYyXx99")
        assertNotNull(link)
        assertEquals(MegaLink.Kind.FOLDER, link!!.kind)
        assertEquals("AbCdEf12", link.handle)
        assertEquals(16, link.key.size)
    }

    @Test
    fun readsAFolderLinkWithATrailingSlashBeforeTheKey() {
        val link = MegaShare.parse("https://mega.nz/folder/AbCdEf12/#$folderKey")
        assertNotNull(link)
        assertEquals("AbCdEf12", link!!.handle)
    }

    @Test
    fun readsAKeyGivenInTheQuery() {
        val link = MegaShare.parse("https://mega.nz/folder/AbCdEf12?key=$folderKey")
        assertNotNull(link)
        assertEquals("AbCdEf12", link!!.handle)
        assertEquals(16, link.key.size)
    }

    @Test
    fun readsALinkWithNoSchemeOrWithMegaIo() {
        assertEquals("AbCdEf12", MegaShare.parse("mega.nz/folder/AbCdEf12#$folderKey")!!.handle)
        assertEquals("AbCdEf12", MegaShare.parse("https://mega.io/file/AbCdEf12#$fileKey")!!.handle)
        assertEquals("AbCdEf12", MegaShare.parse("www.mega.nz/file/AbCdEf12#$fileKey")!!.handle)
    }

    @Test
    fun saysWhichPartOfTheLinkIsMissing() {
        // Something on another site is not a Mega link at all.
        assertEquals(MegaProblem.NOT_A_LINK, MegaShare.problem("https://example.com/folder/AbCdEf12#$folderKey"))
        // A handle is eight characters; anything else cannot be one.
        assertEquals(MegaProblem.NOT_A_LINK, MegaShare.problem("https://mega.nz/folder/abc#$folderKey"))
        // A link copied without its key.
        assertEquals(MegaProblem.NO_KEY, MegaShare.problem("https://mega.nz/folder/AbCdEf12"))
        // A key cut short is not a key Mega can open the share with.
        assertEquals(MegaProblem.BAD_KEY, MegaShare.problem("https://mega.nz/folder/AbCdEf12#Kk3"))
        assertNull(MegaShare.problem("https://mega.nz/folder/AbCdEf12#$folderKey"))
    }
}
