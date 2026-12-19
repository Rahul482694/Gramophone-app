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

import java.util.concurrent.ConcurrentHashMap

/**
 * The key and nonce each Mega file is encrypted with.
 *
 * Mega's file bytes are AES-CTR encrypted with a key that only comes out of the account's listing,
 * and the player only has a URL by the time it asks for bytes. So the listing records them here,
 * keyed by the file's handle, and the player's Mega source looks them up when it opens the stream.
 */
object MegaKeys {

    class FileKey(val key: ByteArray, val nonce: ByteArray, val accountId: String)

    private val byHandle = ConcurrentHashMap<String, FileKey>()

    fun remember(handle: String, key: ByteArray?, nonce: ByteArray?, accountId: String) {
        if (handle.isEmpty() || key == null || nonce == null) return
        if (key.size != 16 || nonce.size != 16) return
        byHandle[handle] = FileKey(key, nonce, accountId)
    }

    fun forHandle(handle: String): FileKey? = byHandle[handle]

    fun clear() = byHandle.clear()
}

/**
 * The signed-in Mega accounts, so the player's source can ask for a file's link without signing in
 * again for every track.
 */
object MegaSessions {

    private val byAccount = ConcurrentHashMap<String, MegaClient>()

    fun remember(accountId: String, client: MegaClient) {
        if (accountId.isEmpty()) return
        byAccount[accountId] = client
    }

    fun forAccount(accountId: String): MegaClient? = byAccount[accountId]

    fun clear() = byAccount.clear()
}

/**
 * The share links that have been read, so a file played from one can be asked for again.
 *
 * A share link carries its own key, and the player only has the file's handle, so the link that
 * produced the file is kept here beside it.
 */
object MegaShares {

    private val byHandle = ConcurrentHashMap<String, String>()

    fun remember(handle: String, link: String) {
        if (handle.isEmpty() || link.isEmpty()) return
        byHandle[handle] = link
    }

    fun forHandle(handle: String): String? = byHandle[handle]

    fun clear() = byHandle.clear()
}
