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

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The list of drive accounts, kept as one JSON array in the app's own preferences.
 *
 * The app used to hold one Pixeldrain key and one GoFile pair, each under its own preference name.
 * He wants as many accounts as he likes, so they live in a list now, each with an id of its own. The
 * old single-account keys are moved into the list once, on first read, so an account he already set
 * up does not disappear when the app updates.
 */
class CloudAccounts(private val prefs: SharedPreferences) {

    companion object {
        const val KEY = "cloud_accounts"

        /** The preference names the single-account version used. */
        const val LEGACY_PIXELDRAIN_KEY = "pixeldrain_api_key"
        const val LEGACY_GOFILE_ACCOUNT_ID = "gofile_account_id"
        const val LEGACY_GOFILE_TOKEN = "gofile_token"
        private const val LEGACY_MIGRATED = "cloud_accounts_migrated"

        fun decode(json: String?): List<DriveAccount> {
            if (json.isNullOrBlank()) return emptyList()
            val out = ArrayList<DriveAccount>()
            val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
            for (i in 0 until array.length()) {
                val object_ = array.optJSONObject(i) ?: continue
                val provider = CloudProvider.from(object_.optString("provider")) ?: continue
                val id = object_.optString("id")
                if (id.isEmpty()) continue
                val credentials = LinkedHashMap<String, String>()
                object_.optJSONObject("credentials")?.let { creds ->
                    for (key in creds.keys()) credentials[key] = creds.optString(key)
                }
                out.add(
                    DriveAccount(
                        id = id,
                        provider = provider,
                        label = object_.optString("label", provider.id),
                        credentials = credentials
                    )
                )
            }
            return out
        }

        fun encode(accounts: List<DriveAccount>): String {
            val array = JSONArray()
            for (account in accounts) {
                val object_ = JSONObject()
                object_.put("id", account.id)
                object_.put("provider", account.provider.id)
                object_.put("label", account.label)
                object_.put("credentials", JSONObject(account.credentials as Map<*, *>))
                array.put(object_)
            }
            return array.toString()
        }
    }

    /** Every account, in the order they were added. */
    fun all(): List<DriveAccount> {
        migrateLegacyOnce()
        val accounts = decode(prefs.getString(KEY, null))
        // The single-account version's key can be saved after the one-time migration has already
        // run, which leaves a key sitting in the preferences that nothing ever reads again: the
        // app looks connected and shows no files anywhere. An empty list with a key present is
        // exactly that state, so the key is taken over.
        if (accounts.isEmpty() && hasLegacyKeys()) {
            prefs.edit().putBoolean(LEGACY_MIGRATED, false).apply()
            migrateLegacyOnce()
            return decode(prefs.getString(KEY, null))
        }
        return accounts
    }

    /** True when a key the single-account version saved is still in the preferences. */
    private fun hasLegacyKeys(): Boolean =
        !prefs.getString(LEGACY_PIXELDRAIN_KEY, null).isNullOrBlank() ||
                (!prefs.getString(LEGACY_GOFILE_ACCOUNT_ID, null).isNullOrBlank() &&
                        !prefs.getString(LEGACY_GOFILE_TOKEN, null).isNullOrBlank())

    /** The accounts of one provider, which is what a provider's own code asks for. */
    fun forProvider(provider: CloudProvider): List<DriveAccount> =
        all().filter { it.provider == provider }

    /**
     * Adds an account and returns it. A label is never empty and never a duplicate of another
     * account's, because the whole point of the label is telling two accounts of the same provider
     * apart.
     */
    fun add(
        provider: CloudProvider,
        label: String,
        credentials: Map<String, String>,
        id: String = UUID.randomUUID().toString()
    ): DriveAccount {
        val existing = all()
        val account = DriveAccount(
            id = id,
            provider = provider,
            label = uniqueLabel(label.ifBlank { provider.id }, existing, null),
            credentials = credentials
        )
        write(existing + account)
        return account
    }

    fun update(id: String, label: String? = null, credentials: Map<String, String>? = null): DriveAccount? {
        val existing = all()
        val account = existing.firstOrNull { it.id == id } ?: return null
        val updated = account.copy(
            label = label?.let { uniqueLabel(it, existing, id) } ?: account.label,
            credentials = credentials ?: account.credentials
        )
        write(existing.map { if (it.id == id) updated else it })
        return updated
    }

    fun remove(id: String): Boolean {
        val existing = all()
        if (existing.none { it.id == id }) return false
        write(existing.filterNot { it.id == id })
        return true
    }

    /** Where the library gets its remote songs from: every account of every provider, in order. */
    fun providersInUse(): List<CloudProvider> = all().map { it.provider }.distinct()

    private fun uniqueLabel(label: String, existing: List<DriveAccount>, exceptId: String?): String {
        val taken = existing.filter { it.id != exceptId }.map { it.label }.toSet()
        if (label !in taken) return label
        var n = 2
        while ("$label $n" in taken) n++
        return "$label $n"
    }

    private fun write(accounts: List<DriveAccount>) {
        prefs.edit().putString(KEY, encode(accounts)).apply()
    }

    /**
     * The single-account version's keys become the first accounts of the list, once. The old keys are
     * left in place: the drive screens still read them until they are moved over, and a key that is
     * read twice is better than one that disappears.
     */
    private fun migrateLegacyOnce() {
        if (prefs.getBoolean(LEGACY_MIGRATED, false)) return
        val legacy = ArrayList<DriveAccount>()
        prefs.getString(LEGACY_PIXELDRAIN_KEY, null)?.takeIf { it.isNotBlank() }?.let {
            legacy.add(
                DriveAccount(
                    id = UUID.randomUUID().toString(),
                    provider = CloudProvider.PIXELDRAIN,
                    label = "Pixeldrain",
                    credentials = mapOf(DriveAccount.KEY_API_KEY to it)
                )
            )
        }
        val gofileId = prefs.getString(LEGACY_GOFILE_ACCOUNT_ID, null)
        val gofileToken = prefs.getString(LEGACY_GOFILE_TOKEN, null)
        if (!gofileId.isNullOrBlank() && !gofileToken.isNullOrBlank()) {
            legacy.add(
                DriveAccount(
                    id = UUID.randomUUID().toString(),
                    provider = CloudProvider.GOFILE,
                    label = "GoFile",
                    credentials = mapOf(
                        DriveAccount.KEY_ACCOUNT_ID to gofileId,
                        DriveAccount.KEY_TOKEN to gofileToken
                    )
                )
            )
        }
        if (legacy.isEmpty()) {
            prefs.edit().putBoolean(LEGACY_MIGRATED, true).apply()
            return
        }
        val existing = decode(prefs.getString(KEY, null))
        write(existing + legacy)
        prefs.edit().putBoolean(LEGACY_MIGRATED, true).apply()
    }
}
