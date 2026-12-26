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
 * The password-to-key step, against values computed outside this code.
 *
 * These are the answers an independent PBKDF2-HMAC-SHA512 does with Mega's salt, so a wrong
 * iteration count, a wrong key length or a wrong salt shows up here instead of as a failed sign-in
 * on his phone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MegaCryptoTest {

    @Test
    fun derivesTheUserHashMegaExpects() {
        assertEquals("It68ChqQ6MtSSCAslue8pg==", MegaCrypto.userHash("Test1234"))
    }

    @Test
    fun derivesTheSameHashForALongerPassword() {
        assertEquals(
            "wwkM8GfQt6jaWJLSY29i/A==",
            MegaCrypto.userHash("correct horse battery staple")
        )
    }

    @Test
    fun theKeyIsSixteenBytes() {
        assertEquals(16, MegaCrypto.passwordKey("Test1234").size)
    }

    @Test
    fun readsMegaErrorsOutOfTheAnswer() {
        assertEquals(-3, MegaClient.errorOf("""[-3]"""))
        assertEquals(-16, MegaClient.errorOf("""[{"e":-16}]"""))
        assertNull(MegaClient.errorOf("""[{"k":"abc"}]"""))
        assertTrue(MegaClient.describeError(-3).contains("password"))
    }

    @Test
    fun theCipherRoundTrips() {
        val key = MegaCrypto.passwordKey("Test1234")
        // Mega's blobs are whole blocks, padded with zeros rather than to a padding scheme, which
        // is exactly what the cipher is asked for: nothing that is not a block goes in, and what
        // comes out is trimmed of the zeros rather than of a pad count.
        val text = "the words of a song".toByteArray().copyOf(32)
        val back = MegaCrypto.aesDecrypt(MegaCrypto.aesEncrypt(text, key), key)
        assertEquals("the words of a song", String(MegaCrypto.trimZeros(back)))
    }
}
