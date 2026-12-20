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
import android.content.SharedPreferences
import android.util.Log
import androidx.preference.PreferenceManager
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/**
 * Renews a drive's credential without him having to open the settings screen.
 *
 * Google hands out an access token that lasts about an hour and nothing in the app asked for the
 * next one, so a Drive account went quiet an hour after it was added: the library dropped its
 * songs and the player got a 401 mid-track. The same Google call that signs in answers silently
 * once he has agreed, which is exactly how an expired token is replaced. It blocks the caller on
 * purpose: the caller is the library or the loading thread, never the main thread.
 */
object DriveSession {

    private const val TAG = "DriveSession"
    private const val TIMEOUT_SECONDS = 30L

    /**
     * What renewing came to.
     *
     * The three cases are different things to a screen: a fresh credential, a token Google will only
     * give once he has looked at its page, and a refusal. Reporting the middle one as "signed out" is
     * what made a reconnect look like a broken account.
     */
    sealed class Renewal {
        data class Ok(val credential: CloudAuth.Credential) : Renewal()
        object NeedsReconnect : Renewal()
        object Failed : Renewal()
    }

    /** A fresh credential, or null: the short form for callers that only need the token. */
    fun refresh(context: Context, accountId: String): CloudAuth.Credential? =
        (renew(context, accountId) as? Renewal.Ok)?.credential

    /** Renews the credential, saying which of the three things happened. */
    fun renew(context: Context, accountId: String): Renewal {
        val prefs: SharedPreferences =
            PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        val accounts = CloudAccounts(prefs)
        val account = accounts.all().firstOrNull { it.id == accountId }
            ?: accounts.forProvider(CloudProvider.GOOGLE_DRIVE).firstOrNull()
            ?: return Renewal.Failed
        if (account.provider != CloudProvider.GOOGLE_DRIVE) return Renewal.Failed
        val result = try {
            Tasks.await(DriveSignIn.authorize(context.applicationContext), TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "Google did not answer for ${account.label}", e)
            return Renewal.Failed
        }
        if (result.hasResolution()) {
            Log.i(TAG, "Google wants him to look at a page before ${account.label} can read the drive")
            return Renewal.NeedsReconnect
        }
        val token = result.accessToken
        if (token.isNullOrEmpty() || !DriveSignIn.grantedDriveScope(result)) {
            Log.w(TAG, "Google gave no token for ${account.label}")
            return Renewal.Failed
        }
        val credentials = LinkedHashMap(account.credentials)
        credentials[DriveAccount.KEY_ACCESS_TOKEN] = token
        accounts.update(account.id, credentials = credentials)
        Log.i(TAG, "renewed the token for ${account.label}")
        return Renewal.Ok(CloudAuth.Credential(CloudAuth.Scheme.BEARER, token, account.id))
    }
}
