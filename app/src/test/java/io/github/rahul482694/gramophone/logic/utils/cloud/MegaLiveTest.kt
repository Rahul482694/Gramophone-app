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

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real thing, against the throwaway account the CI owns.
 *
 * Everything else about Mega is checked against values computed outside this code. This one signs
 * in for real and reads the account's own listing, which is the only way to know that the key
 * derivation, the private-key unwrapping and the node decryption agree with Mega itself.
 *
 * It runs only where the account is configured, so a developer's machine without it is not a
 * failure, and a run that has it cannot quietly skip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MegaLiveTest {

    private val email: String = System.getenv("MEGA_EMAIL").orEmpty()
    private val password: String = System.getenv("MEGA_PASSWORD").orEmpty()

    /**
     * Parked, with the reason in the open: Mega's API answers HTTP 402 to the sign-in request from
     * any client that does not send a registered application key, and they no longer hand keys out.
     * Measured from the CI runner and from a plain shell; other actions answer normally, so it is
     * the sign-in call Mega is refusing. The share-link path needs no key and is what ships; this
     * test comes back the moment the account path can sign in.
     */
    @org.junit.Ignore("Mega refuses the sign-in with HTTP 402 without an application key")
    @Test
    fun signsInAndListsTheAccountsOwnDrive() {
        assumeTrue("no Mega account configured for this run", email.isNotEmpty() && password.isNotEmpty())
        val client = MegaClient(email, password)
        // What Mega said, in the failure itself: an IOException's class alone says nothing about
        // whether the password was refused or the answer was not understood.
        val session = try {
            client.login()
        } catch (e: Exception) {
            throw AssertionError("the Mega sign-in failed: ${e.javaClass.simpleName}: ${e.message}", e)
        }
        assertTrue("Mega gave no session id", session.sessionId.isNotEmpty())
        assertTrue("the master key is the wrong size: ${session.masterKey.size}", session.masterKey.size >= 16)
        val nodes = try {
            client.nodes()
        } catch (e: Exception) {
            throw AssertionError("the Mega listing failed: ${e.javaClass.simpleName}: ${e.message}", e)
        }
        println("mega live: ${nodes.size} node(s), ${nodes.count { it.isFolder }} folder(s)")
        // Every node's name comes out of an encrypted attribute blob, so a name that decrypted at
        // all is the proof that the key unwrapping was right.
        assertTrue("not one node had a readable name", nodes.isNotEmpty() && nodes.any { it.name.isNotEmpty() })
    }
}
