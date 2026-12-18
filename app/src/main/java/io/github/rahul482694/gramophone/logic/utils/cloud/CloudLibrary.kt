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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The drive's music, as rows in the ordinary song list.
 *
 * He wanted the drives in the library itself, next to Folders and Files, not behind a file browser:
 * every account he adds feeds this one list, so the Songs tab and its count are the whole library
 * whether a track sits on his phone or on a drive. Each row carries the account that owns it in its
 * media id, so two accounts holding the same file are two rows that never merge into one, and one
 * account's music can never be read through another's key.
 *
 * A drive that fails to answer is left out of the list rather than breaking it: the rest of the
 * library still plays.
 */
object CloudLibrary {

    private const val TAG = "CloudLibrary"

    /** Every drive's audio, one row per file, in account order. */
    suspend fun songs(prefs: SharedPreferences): List<MediaItem> = withContext(Dispatchers.IO) {
        val accounts = try {
            CloudAccounts(prefs).all()
        } catch (e: Exception) {
            Log.w(TAG, "could not read the accounts", e)
            return@withContext emptyList<MediaItem>()
        }
        val out = ArrayList<MediaItem>()
        val seen = HashSet<String>()
        for (account in accounts) {
            val items = try {
                when (account.provider) {
                    CloudProvider.PIXELDRAIN -> {
                        val key = account.apiKey.orEmpty()
                        if (key.isEmpty()) emptyList() else {
                            val client = PixeldrainClient(key)
                            client.audioFiles().map { file ->
                                item(
                                    account = account,
                                    file = file,
                                    url = client.streamUrl(file)
                                )
                            }
                        }
                    }
                    CloudProvider.GOOGLE_DRIVE -> {
                        val token = account.accessToken.orEmpty()
                        if (token.isEmpty()) emptyList() else {
                            val client = GoogleDriveClient(token)
                            client.audioFiles().map { file ->
                                // The player needs the account's token to stream this file, and it
                                // only knows the URL, so the token is remembered against the file id.
                                DriveTokens.remember(file.id, token)
                                item(
                                    account = account,
                                    file = file,
                                    url = file.directUrl ?: GoogleDriveClient.mediaUrl(file.id)
                                )
                            }
                        }
                    }
                    CloudProvider.GOFILE -> {
                        val id = account.accountId.orEmpty()
                        val token = account.token.orEmpty()
                        if (id.isEmpty() || token.isEmpty()) emptyList() else {
                            val client = GoFileClient(id, token)
                            val gofile = client.account()
                            if (gofile == null) emptyList() else {
                                client.audioFiles(gofile).map { file ->
                                    item(
                                        account = account,
                                        file = file,
                                        url = file.directUrl ?: ""
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "the ${account.label} account did not answer", e)
                emptyList()
            }
            for (mediaItem in items) {
                if (seen.add(mediaItem.mediaId)) out.add(mediaItem)
            }
        }
        Log.i(TAG, "the drives hold ${out.size} song(s) across ${accounts.size} account(s)")
        out
    }

    private fun item(account: DriveAccount, file: CloudFile, url: String): MediaItem {
        val title = file.name.substringBeforeLast('.', file.name)
        return MediaItem.Builder()
            .setUri(url)
            .setMediaId("cloud:${account.id}:${file.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(account.label)
                    .setAlbumTitle(account.label)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build()
            )
            .build()
    }
}
