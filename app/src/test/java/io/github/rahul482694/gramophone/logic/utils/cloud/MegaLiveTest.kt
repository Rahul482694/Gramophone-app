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
     * It runs now: the sign-in that Mega answered with 402 for a year was re-checked from a server
     * on 26 December and the account path is being opened again, so this test is the thing that says
     * whether it really works rather than whether it once did.
     */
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
        // A name comes out of an encrypted attribute blob, so any name that decrypted at all is
        // proof that the key unwrapping was right. The CI's account can be empty, and an empty
        // account is still a listing that answered: the sign-in above is the part it proves.
        assertTrue(
            "not one node had a readable name",
            nodes.isEmpty() || nodes.any { it.name.isNotEmpty() }
        )
    }
}
