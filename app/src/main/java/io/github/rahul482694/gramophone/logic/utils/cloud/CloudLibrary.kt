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
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The drive's music, as rows in the ordinary song list.
 *
 * He wanted the drives in the library itself, next to Folders and Files, not behind a file browser:
 * every account he adds feeds this one list, so the Songs tab and its count are the whole library
 * whether a track sits on his phone or on a drive. Each row carries the account that owns it in its
 * media id, so two accounts holding the same file are two rows that never merge into one, and one
 * account's music can never be read through another's key.
 *
 * Every row also records the credential the player needs to stream it, because the player only ever
 * has a URL by the time it asks for bytes. A Drive token that has run out is renewed here, before
 * the list is built, so an account does not go quiet an hour after it was added.
 *
 * A drive that fails to answer is left out of the list rather than breaking it: the rest of the
 * library still plays. What each one said is kept in [failure] so a screen can say it out loud
 * instead of showing an empty drive that looks like a bug.
 */
object CloudLibrary {

    private const val TAG = "CloudLibrary"

    private val failures = ConcurrentHashMap<String, String>()

    /** What this account said the last time the list was built, or null when it answered. */
    fun failure(accountId: String): String? = failures[accountId]

    /** Every drive's audio, one row per file, in account order. */
    suspend fun songs(context: Context, prefs: SharedPreferences): List<MediaItem> =
        withContext(Dispatchers.IO) {
            failures.clear()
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
                                client.audioFiles().mapNotNull { file ->
                                    val url = client.streamUrl(file)
                                    CloudAuth.remember(
                                        CloudProvider.PIXELDRAIN,
                                        file.id,
                                        CloudAuth.Credential(CloudAuth.Scheme.BASIC, key, account.id)
                                    )
                                    item(account = account, file = file, url = url)
                                }
                            }
                        }
                        CloudProvider.GOOGLE_DRIVE -> driveRows(context, account)
                        CloudProvider.DRIVE_FOLDER -> safRows(context, account)
                        CloudProvider.MEGA -> {
                            val email = account.email.orEmpty()
                            val password = account.password.orEmpty()
                            if (email.isEmpty() || password.isEmpty()) emptyList() else {
                                val client = MegaClient(email, password)
                                MegaSessions.remember(account.id, client)
                                client.nodes().mapNotNull { node ->
                                    if (!node.isFile || !PixeldrainClient.isAudio(node.name, "")) {
                                        null
                                    } else {
                                        MegaKeys.remember(node.handle, node.key, node.nonce, account.id)
                                        item(
                                            account = account,
                                            file = CloudFile(
                                                id = node.handle,
                                                name = node.name,
                                                size = node.size,
                                                mimeType = ""
                                            ),
                                            url = MegaDataSource.uri(node.handle)
                                        )
                                    }
                                }
                            }
                        }
                        CloudProvider.MEGA_LINK -> {
                            val link = account.link.orEmpty()
                            val parsed = MegaShare.parse(link)
                            if (parsed == null) emptyList() else {
                                val files = when (parsed.kind) {
                                    MegaLink.Kind.FILE -> listOf(MegaShare.fileEntry(parsed))
                                    MegaLink.Kind.FOLDER -> MegaShare.folderEntries(parsed)
                                }
                                files.filter { !it.isFolder && PixeldrainClient.isAudio(it.name, "") }
                                    .mapNotNull { file ->
                                        MegaKeys.forHandle(file.id)?.let { key ->
                                            // A share link's files are remembered under the link, so the
                                            // player can find the account that can mint their link.
                                            MegaKeys.remember(file.id, key.key, key.nonce, "share:${parsed.handle}")
                                        }
                                        item(account = account, file = file, url = MegaDataSource.uri(file.id))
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
                                    client.audioFiles(gofile).mapNotNull { file ->
                                        // A file with no link cannot be played at all; a row for it
                                        // would sit in the list and do nothing when tapped.
                                        val url = file.directUrl.orEmpty()
                                        if (url.isEmpty()) {
                                            Log.w(TAG, "${file.name} has no link yet, left out")
                                            null
                                        } else {
                                            CloudAuth.remember(
                                                CloudProvider.GOFILE,
                                                file.id,
                                                CloudAuth.Credential(
                                                    CloudAuth.Scheme.COOKIE,
                                                    token,
                                                    account.id
                                                )
                                            )
                                            item(account = account, file = file, url = url)
                                        }
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "the ${account.label} account did not answer", e)
                    failures[account.id] = e.message ?: e.javaClass.simpleName
                    emptyList()
                }
                for (mediaItem in items) {
                    if (seen.add(mediaItem.mediaId)) out.add(mediaItem)
                }
            }
            Log.i(TAG, "the drives hold ${out.size} song(s) across ${accounts.size} account(s)")
            out
        }

    /**
     * Drive's audio, with the account's token renewed first when Google says it has run out.
     *
     * Google's token lasts about an hour. Without this the account's songs vanished from the list
     * and every one of its tracks answered 401, which is the drive looking broken for no reason he
     * could see.
     */
    private fun driveRows(context: Context, account: DriveAccount): List<MediaItem> {
        var token = account.accessToken.orEmpty()
        if (token.isEmpty()) {
            token = DriveSession.refresh(context, account.id)?.secret.orEmpty()
        }
        if (token.isEmpty()) {
            failures[account.id] = "not signed in"
            return emptyList()
        }
        val files = try {
            GoogleDriveClient(token).audioFiles()
        } catch (expired: DriveTokenExpired) {
            val renewed = DriveSession.refresh(context, account.id) ?: throw expired
            token = renewed.secret
            GoogleDriveClient(token).audioFiles()
        }
        return files.mapNotNull { file ->
            val url = file.directUrl ?: GoogleDriveClient.mediaUrl(file.id)
            CloudAuth.remember(
                CloudProvider.GOOGLE_DRIVE,
                file.id,
                CloudAuth.Credential(CloudAuth.Scheme.BEARER, token, account.id)
            )
            item(account = account, file = file, url = url)
        }
    }

    /**
     * A folder he picked, read through Android's own document provider.
     *
     * A track here plays from its content:// URI, which the Drive app answers. It is the one path in
     * the app whose seeking is not the app's to promise: whether the provider hands back a seekable
     * descriptor is up to it.
     */
    private fun safRows(context: Context, account: DriveAccount): List<MediaItem> {
        val tree = account.treeUri
        if (tree.isNullOrEmpty()) {
            failures[account.id] = "no folder picked"
            return emptyList()
        }
        val uri = android.net.Uri.parse(tree)
        if (!SafDrive.hasPermission(context, uri)) {
            failures[account.id] = "the folder grant is gone; pick the folder again"
            return emptyList()
        }
        return SafDrive.audioFiles(context, uri).mapNotNull { file ->
            item(
                account = account,
                file = CloudFile(
                    id = file.documentUri,
                    name = file.name,
                    size = file.size,
                    mimeType = file.mimeType
                ),
                url = file.documentUri
            )
        }
    }

    private fun item(account: DriveAccount, file: CloudFile, url: String): MediaItem? {
        if (url.isEmpty()) return null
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
