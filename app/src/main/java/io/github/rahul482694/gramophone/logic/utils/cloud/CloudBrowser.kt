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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One thing on a drive: a folder he can open, or a file he can play.
 *
 * The row carries the drive it came from, because the screen shows every drive in one list and a
 * row has to say where it lives: Pixeldrain, GoFile, Google Drive.
 */
data class CloudEntry(
    val accountId: String,
    val accountLabel: String,
    val provider: CloudProvider,
    val id: String,
    val name: String,
    val isFolder: Boolean,
    val url: String,
    val size: Long
)

/** One drive's contents in one place, with what it said if it could not answer. */
data class CloudSection(
    val accountId: String,
    val accountLabel: String,
    val provider: CloudProvider,
    val folderId: String?,
    val folderName: String?,
    val entries: List<CloudEntry>,
    val error: String?
) {
    val isRoot: Boolean get() = folderId == null
}

/**
 * What is inside each drive, folder by folder.
 *
 * The library lists the music itself; this is the browsable shape of the same drives, so the Folders
 * tab can offer a Cloud drive entry the way a phone's file manager does. Pixeldrain has no folders at
 * all, so its section is its files; GoFile and Drive answer with folders and files together.
 *
 * Every file it hands out records the credential the player needs, exactly as the library does, so a
 * track played from this screen streams the same way one played from the Songs list does.
 */
object CloudBrowser {

    private const val TAG = "CloudBrowser"

    /** Every drive's root, in the order he added the accounts. */
    suspend fun roots(context: Context, prefs: SharedPreferences): List<CloudSection> =
        withContext(Dispatchers.IO) {
            CloudAccounts(prefs).all().map { account ->
                section(context, account, folderId = null, folderName = null)
            }
        }

    /** One drive's folder, or its root when [folderId] is null. */
    suspend fun folder(
        context: Context,
        prefs: SharedPreferences,
        accountId: String,
        folderId: String,
        folderName: String
    ): CloudSection? = withContext(Dispatchers.IO) {
        val account = CloudAccounts(prefs).all().firstOrNull { it.id == accountId } ?: return@withContext null
        section(context, account, folderId, folderName)
    }

    private fun section(
        context: Context,
        account: DriveAccount,
        folderId: String?,
        folderName: String?
    ): CloudSection {
        val entries = try {
            when (account.provider) {
                CloudProvider.PIXELDRAIN -> pixeldrain(account, folderId)
                CloudProvider.GOOGLE_DRIVE -> drive(context, account, folderId)
                CloudProvider.DRIVE_FOLDER -> saf(context, account)
                CloudProvider.GOFILE -> gofile(account, folderId)
                CloudProvider.MEGA -> mega(account, folderId)
                CloudProvider.MEGA_LINK -> megaLink(account)
            }
        } catch (e: Exception) {
            Log.w(TAG, "the ${account.label} account did not answer", e)
            return CloudSection(
                accountId = account.id,
                accountLabel = account.label,
                provider = account.provider,
                folderId = folderId,
                folderName = folderName,
                entries = emptyList(),
                error = e.message ?: e.javaClass.simpleName
            )
        }
        return CloudSection(
            accountId = account.id,
            accountLabel = account.label,
            provider = account.provider,
            folderId = folderId,
            folderName = folderName,
            entries = entries,
            error = null
        )
    }

    /** Pixeldrain keeps no folders: its section is the audio on the account. */
    private fun pixeldrain(account: DriveAccount, folderId: String?): List<CloudEntry> {
        if (folderId != null) return emptyList()
        val key = account.apiKey.orEmpty()
        if (key.isEmpty()) throw IllegalStateException("no key")
        val client = PixeldrainClient(key)
        return client.audioFiles().map { file ->
            val url = client.streamUrl(file)
            CloudAuth.remember(
                CloudProvider.PIXELDRAIN,
                file.id,
                CloudAuth.Credential(CloudAuth.Scheme.BASIC, key, account.id)
            )
            entry(account, file, url)
        }
    }

    private fun drive(context: Context, account: DriveAccount, folderId: String?): List<CloudEntry> {
        var token = account.accessToken.orEmpty()
        if (token.isEmpty()) token = DriveSession.refresh(context, account.id)?.secret.orEmpty()
        if (token.isEmpty()) throw IllegalStateException("not signed in")
        fun read(client: GoogleDriveClient): List<CloudFile> =
            client.folders(folderId) + client.audioFiles(folderId)
        val files = try {
            read(GoogleDriveClient(token))
        } catch (expired: DriveTokenExpired) {
            val renewed = DriveSession.refresh(context, account.id) ?: throw expired
            token = renewed.secret
            read(GoogleDriveClient(token))
        }
        return files.map { file ->
            val url = if (file.isFolder) "" else file.directUrl ?: GoogleDriveClient.mediaUrl(file.id)
            if (!file.isFolder) {
                CloudAuth.remember(
                    CloudProvider.GOOGLE_DRIVE,
                    file.id,
                    CloudAuth.Credential(CloudAuth.Scheme.BEARER, token, account.id)
                )
            }
            entry(account, file, url)
        }
    }

    private fun gofile(account: DriveAccount, folderId: String?): List<CloudEntry> {
        val id = account.accountId.orEmpty()
        val token = account.token.orEmpty()
        if (id.isEmpty() || token.isEmpty()) throw IllegalStateException("no account")
        val client = GoFileClient(id, token)
        val parent = folderId ?: client.account()?.rootFolder ?: id
        return client.entries(parent).mapNotNull { file ->
            if (file.isFolder) {
                entry(account, file, "")
            } else {
                val url = file.directUrl.orEmpty()
                if (url.isEmpty()) {
                    Log.w(TAG, "${file.name} has no link yet, left out")
                    null
                } else {
                    CloudAuth.remember(
                        CloudProvider.GOFILE,
                        file.id,
                        CloudAuth.Credential(CloudAuth.Scheme.COOKIE, token, account.id)
                    )
                    entry(account, file, url)
                }
            }
        }
    }

    /** Mega's own tree: folders and files, by the folder they sit in. */
    private fun mega(account: DriveAccount, folderId: String?): List<CloudEntry> {
        val email = account.email.orEmpty()
        val password = account.password.orEmpty()
        if (email.isEmpty() || password.isEmpty()) throw IllegalStateException("no account")
        val client = MegaClient(email, password)
        MegaSessions.remember(account.id, client)
        val nodes = client.nodes()
        // The root folder is the node that sits inside itself.
        val root = nodes.firstOrNull { it.type == MegaNode.TYPE_ROOT }?.handle
            ?: nodes.firstOrNull { it.type == MegaNode.TYPE_ROOT }?.parent
        val parent = folderId ?: root
        if (parent == null) return emptyList()
        return nodes.filter { it.parent == parent && it.handle != parent }.mapNotNull { node ->
            val file = CloudFile(
                id = node.handle,
                name = node.name,
                size = node.size,
                mimeType = "",
                isFolder = node.isFolder
            )
            if (node.isFolder) {
                entry(account, file, "")
            } else if (!PixeldrainClient.isAudio(node.name, "")) {
                null
            } else {
                MegaKeys.remember(node.handle, node.key, node.nonce, account.id)
                entry(account, file, MegaDataSource.uri(node.handle))
            }
        }
    }

    /** A Mega link's contents, which come with their keys inside the link. */
    private fun megaLink(account: DriveAccount): List<CloudEntry> {
        val parsed = MegaShare.parse(account.link.orEmpty())
            ?: throw IllegalStateException("that does not look like a Mega link")
        val files = when (parsed.kind) {
            MegaLink.Kind.FILE -> listOf(MegaShare.fileEntry(parsed))
            MegaLink.Kind.FOLDER -> MegaShare.folderEntries(parsed)
        }
        return files.mapNotNull { file ->
            if (file.isFolder) {
                entry(account, file, "")
            } else if (!PixeldrainClient.isAudio(file.name, "")) {
                null
            } else {
                entry(account, file, MegaDataSource.uri(file.id))
            }
        }
    }

    private fun saf(context: Context, account: DriveAccount): List<CloudEntry> {
        val tree = account.treeUri ?: return emptyList()
        val uri = android.net.Uri.parse(tree)
        if (!SafDrive.hasPermission(context, uri)) return emptyList()
        return SafDrive.audioFiles(context, uri).map { file ->
            entry(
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

    private fun entry(account: DriveAccount, file: CloudFile, url: String) = CloudEntry(
        accountId = account.id,
        accountLabel = account.label,
        provider = account.provider,
        id = file.id,
        name = file.name,
        isFolder = file.isFolder,
        url = url,
        size = file.size
    )
}
