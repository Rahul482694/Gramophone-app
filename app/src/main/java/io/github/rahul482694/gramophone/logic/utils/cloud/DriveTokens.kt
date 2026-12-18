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

/**
 * Which token a Google Drive file is played with.
 *
 * Google's servers want the account's token on the request that streams a file, and the player only
 * has the file's URL by the time it asks for the bytes. So the library records the token for each
 * file as it builds the rows, and the player's network source looks it up by file id. Two accounts
 * holding the same file id is not possible on Drive, so one map is enough.
 */
object DriveTokens {

    private val byFileId = HashMap<String, String>()

    fun remember(fileId: String, accessToken: String) {
        if (fileId.isNotEmpty() && accessToken.isNotEmpty()) byFileId[fileId] = accessToken
    }

    /** The token for a Drive media URL, or null when the URL is not one of ours. */
    fun forUrl(url: String?): String? {
        val text = url ?: return null
        if (!text.contains("googleapis.com")) return null
        val id = text.substringAfter("/files/", "").substringBefore('?')
        if (id.isEmpty()) return null
        return byFileId[id]
    }

    fun clear() = byFileId.clear()
}
