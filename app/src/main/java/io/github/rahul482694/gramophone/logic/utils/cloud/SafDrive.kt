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
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/**
 * A folder he picked with Android's own folder picker, instead of signing the app in.
 *
 * The picker hands back a tree URI, and the app takes a persistable grant on it: that grant lasts
 * across restarts and app updates until he revokes it, so a picked folder needs no token and has no
 * expiry. What it does not give is worth saying out loud, because the row that says "folder picked"
 * has to be honest about it: there is no account-wide listing or search, no storage quota and no
 * Drive metadata, and the files are read through the Drive app's own provider, so a track streams as
 * a content:// URI whose seeking depends on that provider rather than on the app.
 */
object SafDrive {

    private const val TAG = "SafDrive"

    /** Enough for a library, few enough that a folder of everything does not stall the list. */
    private const val MAX_FILES = 5000
    private const val MAX_DEPTH = 12

    /** A file inside the picked folder, as the provider describes it. */
    data class TreeFile(
        val documentUri: String,
        val name: String,
        val size: Long,
        val mimeType: String
    )

    /** True when the app still holds the grant for this folder. */
    fun hasPermission(context: Context, treeUri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission
        }

    /** Keeps the grant across restarts and updates. True when it was taken. */
    fun takePermission(context: Context, treeUri: Uri): Boolean = runCatching {
        context.contentResolver.takePersistableUriPermission(
            treeUri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        true
    }.getOrElse {
        Log.w(TAG, "could not keep the grant for $treeUri", it)
        false
    }

    /** The picked folder's own name, which is what the account row is called. */
    fun folderName(context: Context, treeUri: Uri): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return ""
        return nameOf(context, DocumentsContract.buildDocumentUriUsingTree(treeUri, id))
    }

    private fun nameOf(context: Context, documentUri: Uri): String = runCatching {
        context.contentResolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull().orEmpty()

    /** Every audio file under the picked folder, walking subfolders up to a sane depth. */
    fun audioFiles(context: Context, treeUri: Uri): List<TreeFile> {
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: return emptyList()
        val out = ArrayList<TreeFile>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootId to 0)
        val seen = HashSet<String>()
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        while (queue.isNotEmpty() && out.size < MAX_FILES) {
            val (parentId, depth) = queue.removeFirst()
            if (!seen.add(parentId)) continue
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            runCatching {
                context.contentResolver.query(children, projection, null, null, null)
                    ?.use { cursor ->
                        while (cursor.moveToNext() && out.size < MAX_FILES) {
                            val id = cursor.getString(0)
                            if (id.isNullOrEmpty()) continue
                            val name = cursor.getString(1).orEmpty()
                            val mime = cursor.getString(2).orEmpty()
                            val size = if (cursor.isNull(3)) 0L else cursor.getLong(3)
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (depth < MAX_DEPTH) queue.add(id to depth + 1)
                            } else if (PixeldrainClient.isAudio(name, mime)) {
                                out.add(
                                    TreeFile(
                                        documentUri = DocumentsContract
                                            .buildDocumentUriUsingTree(treeUri, id).toString(),
                                        name = name,
                                        size = size,
                                        mimeType = mime
                                    )
                                )
                            }
                        }
                    }
            }.onFailure { Log.w(TAG, "could not list $parentId", it) }
        }
        Log.i(TAG, "the picked folder holds ${out.size} audio file(s)")
        return out
    }
}
