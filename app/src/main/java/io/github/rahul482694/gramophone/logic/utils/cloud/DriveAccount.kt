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

/** The drives the app can read. Google Drive and Mega come later, in that order. */
enum class CloudProvider(val id: String) {
    PIXELDRAIN("pixeldrain"),
    GOFILE("gofile"),
    GOOGLE_DRIVE("google_drive"),
    /** A Drive folder he picked with Android's own picker: no token, no account, just a grant. */
    DRIVE_FOLDER("drive_folder"),
    MEGA("mega"),
    MEGA_LINK("mega_link");

    companion object {
        fun from(id: String?): CloudProvider? = entries.firstOrNull { it.id == id }
    }
}

/**
 * One account on one drive.
 *
 * He can have as many accounts as he wants, two Pixeldrain accounts or two Google accounts, so
 * nothing here is keyed by provider: each account carries its own id, its own label so he can tell
 * them apart, and its own credentials. Every account feeds the same song list, and nothing of one
 * account is ever shown as another's.
 *
 * The credentials are the provider's own fields: Pixeldrain has one (`api_key`), GoFile has two
 * (`account_id` and `token`). They are kept in the app's own preferences, never in the repository.
 */
data class DriveAccount(
    val id: String,
    val provider: CloudProvider,
    val label: String,
    val credentials: Map<String, String>
) {
    val apiKey: String? get() = credentials[KEY_API_KEY]
    val accountId: String? get() = credentials[KEY_ACCOUNT_ID]
    val token: String? get() = credentials[KEY_TOKEN]
    val accessToken: String? get() = credentials[KEY_ACCESS_TOKEN]
    val email: String? get() = credentials[KEY_EMAIL]
    val link: String? get() = credentials[KEY_LINK]
    val password: String? get() = credentials[KEY_PASSWORD]
    val refreshToken: String? get() = credentials[KEY_REFRESH_TOKEN]

    /** The tree URI of a folder he picked, which is the whole of that account's credential. */
    val treeUri: String? get() = credentials[KEY_TREE_URI]

    /** What the settings row shows under the label. Never the credential itself. */
    fun describe(): String = when (provider) {
        CloudProvider.PIXELDRAIN -> if (apiKey.isNullOrEmpty()) "No key yet" else "Key saved"
        CloudProvider.GOFILE ->
            if (accountId.isNullOrEmpty() || token.isNullOrEmpty()) "No account yet"
            else "Account saved"
        CloudProvider.GOOGLE_DRIVE ->
            if (accessToken.isNullOrEmpty() && refreshToken.isNullOrEmpty()) "Not signed in"
            else "Signed in"
        CloudProvider.DRIVE_FOLDER ->
            if (treeUri.isNullOrEmpty()) "No folder picked" else "Folder picked"
        CloudProvider.MEGA ->
            if (email.isNullOrEmpty() || password.isNullOrEmpty()) "No account yet"
            else "Account saved"
        CloudProvider.MEGA_LINK -> if (link.isNullOrEmpty()) "No link yet" else "Link saved"
    }

    companion object {
        const val KEY_API_KEY = "api_key"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_TOKEN = "token"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"
        const val KEY_EMAIL = "email"
        const val KEY_PASSWORD = "password"
        const val KEY_LINK = "link"
        const val KEY_TREE_URI = "tree_uri"
    }
}
