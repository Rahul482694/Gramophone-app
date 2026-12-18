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

import android.app.Activity
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task

/**
 * Asks Google, through Google's own sign-in, for permission to read the account's Drive.
 *
 * This is the route Google supports for an Android app: the Android OAuth client the app was
 * registered with is what Google checks, the account picker and the consent page are Google's own,
 * and what comes back is an access token the app uses directly. There is no local server and no
 * client secret in the app, which is what the earlier loopback attempt got wrong: Google documents
 * loopback redirects as deprecated for Android.
 *
 * When the token has run out, the same call is made again. If he has already agreed, Google answers
 * without showing anything; if he has revoked the app, it asks him again, which is the right thing
 * to do rather than failing silently.
 */
object DriveSignIn {

    private val driveScope = Scope(GoogleDriveClient.SCOPE)

    fun request(): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(driveScope))
        .build()

    fun authorize(context: Context): Task<AuthorizationResult> =
        Identity.getAuthorizationClient(context).authorize(request())

    /**
     * A finished sign-in: the access token, and whether Google needs him to look at a page first.
     * When a resolution is needed, the caller starts it and comes back with the same result shape.
     */
    data class Outcome(val accessToken: String?, val needsResolution: Boolean)

    fun outcomeOf(result: AuthorizationResult): Outcome =
        if (result.hasResolution()) {
            Outcome(accessToken = null, needsResolution = true)
        } else {
            Outcome(accessToken = result.accessToken, needsResolution = false)
        }

    /** True when the account granted the Drive scope, which is what the library needs. */
    fun grantedDriveScope(result: AuthorizationResult): Boolean =
        result.grantedScopes.contains(GoogleDriveClient.SCOPE)

    /** Some devices hand back an activity-shaped result; this keeps the cast in one place. */
    fun activityFor(context: Context): Activity? = context as? Activity
}
