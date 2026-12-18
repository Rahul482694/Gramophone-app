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

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The list of drive accounts. Every credential in here is invented: a fixture in a public repo must
 * not carry his keys or his account ids.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CloudAccountsTest {

    private fun prefs() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("cloud-accounts-test-${System.nanoTime()}", Context.MODE_PRIVATE)

    @Test
    fun twoAccountsOfOneProviderStayApart() {
        val store = CloudAccounts(prefs())
        val personal = store.add(CloudProvider.PIXELDRAIN, "Personal", mapOf(DriveAccount.KEY_API_KEY to "key-one"))
        val shared = store.add(CloudProvider.PIXELDRAIN, "Shared", mapOf(DriveAccount.KEY_API_KEY to "key-two"))

        assertNotEquals(personal.id, shared.id)
        val all = store.all()
        assertEquals(2, all.size)
        assertEquals(listOf("Personal", "Shared"), all.map { it.label })
        assertEquals("key-one", all.first { it.label == "Personal" }.apiKey)
        assertEquals("key-two", all.first { it.label == "Shared" }.apiKey)
        assertEquals(2, store.forProvider(CloudProvider.PIXELDRAIN).size)
        assertTrue(store.forProvider(CloudProvider.GOFILE).isEmpty())
    }

    @Test
    fun aSecondAccountCannotBorrowTheFirstOnesLabel() {
        val store = CloudAccounts(prefs())
        store.add(CloudProvider.PIXELDRAIN, "Pixeldrain", mapOf(DriveAccount.KEY_API_KEY to "a"))
        val second = store.add(CloudProvider.PIXELDRAIN, "Pixeldrain", mapOf(DriveAccount.KEY_API_KEY to "b"))
        assertEquals("Pixeldrain 2", second.label)
    }

    @Test
    fun removingOneLeavesTheOther() {
        val store = CloudAccounts(prefs())
        val a = store.add(CloudProvider.PIXELDRAIN, "A", mapOf(DriveAccount.KEY_API_KEY to "a"))
        val b = store.add(CloudProvider.GOFILE, "B", mapOf(
            DriveAccount.KEY_ACCOUNT_ID to "account-b",
            DriveAccount.KEY_TOKEN to "token-b"
        ))
        assertTrue(store.remove(a.id))
        assertFalse(store.remove(a.id))
        val left = store.all()
        assertEquals(listOf(b.id), left.map { it.id })
        assertEquals("token-b", left.single().token)
    }

    @Test
    fun theSingleAccountKeysBecomeTheFirstAccountsOnce() {
        val prefs = prefs()
        prefs.edit()
            .putString(CloudAccounts.LEGACY_PIXELDRAIN_KEY, "legacy-key")
            .putString(CloudAccounts.LEGACY_GOFILE_ACCOUNT_ID, "legacy-account")
            .putString(CloudAccounts.LEGACY_GOFILE_TOKEN, "legacy-token")
            .commit()
        val store = CloudAccounts(prefs)

        val first = store.all()
        assertEquals(2, first.size)
        assertEquals(CloudProvider.PIXELDRAIN, first[0].provider)
        assertEquals("legacy-key", first[0].apiKey)
        assertEquals(CloudProvider.GOFILE, first[1].provider)
        assertEquals("legacy-account", first[1].accountId)
        assertEquals("legacy-token", first[1].token)

        // Reading again must not add them a second time.
        assertEquals(2, store.all().size)
        assertEquals(2, CloudAccounts(prefs).all().size)
    }

    @Test
    fun anAccountSaysWhetherItHasWhatItNeedsWithoutPrintingIt() {
        val store = CloudAccounts(prefs())
        val empty = store.add(CloudProvider.PIXELDRAIN, "Empty", emptyMap())
        assertEquals("No key yet", empty.describe())
        val gofile = store.add(CloudProvider.GOFILE, "Half", mapOf(DriveAccount.KEY_ACCOUNT_ID to "only-id"))
        assertEquals("No account yet", gofile.describe())
        assertFalse(empty.describe().contains("key-one"))
    }
}
