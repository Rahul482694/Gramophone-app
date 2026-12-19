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
 * What a drive's file is played with, and how a dead one is replaced.
 *
 * The player asks for bytes by URL and knows nothing about accounts. Every drive is different
 * about what it wants on that request: Google wants a token that dies after an hour, Pixeldrain
 * wants its key on a file that is not public, GoFile wants the account's token as a cookie. So the
 * library records one credential per file as it builds the rows, and the player's network source
 * looks it up by the URL it is about to open.
 *
 * A credential that has died is renewed once by [refresher], which the application installs at
 * startup: that is what keeps Drive playing after the first hour instead of going quiet.
 */
object CloudAuth {

    enum class Scheme { BEARER, BASIC, COOKIE }

    data class Credential(
        val scheme: Scheme,
        val secret: String,
        val accountId: String
    )

    private val byFile = ConcurrentHashMap<String, Credential>()

    /**
     * How a dead credential is replaced: given the provider and the account it belongs to, ask the
     * provider again. Null when that provider cannot renew silently.
     */
    @Volatile
    var refresher: ((CloudProvider, String) -> Credential?)? = null

    private fun key(provider: CloudProvider, fileId: String) = "${provider.id}:$fileId"

    fun remember(provider: CloudProvider, fileId: String, credential: Credential) {
        if (fileId.isEmpty() || credential.secret.isEmpty()) return
        byFile[key(provider, fileId)] = credential
    }

    fun forget(provider: CloudProvider, fileId: String) {
        byFile.remove(key(provider, fileId))
    }

    fun clear() = byFile.clear()

    /**
     * The drive and file a streaming URL points at, when it is one of the drives'.
     *
     * Each provider names a file differently in the URL it hands out, so this is the one place
     * that knows the three shapes.
     */
    fun parse(url: String?): Pair<CloudProvider, String>? {
        val text = url?.takeIf { it.isNotEmpty() } ?: return null
        val withoutScheme = text.substringAfter("://", "")
        if (withoutScheme.isEmpty()) return null
        val host = withoutScheme.substringBefore('/').lowercase()
        val path = withoutScheme.substringAfter('/', "").substringBefore('?').substringBefore('#')
        return when {
            host.endsWith("googleapis.com") -> {
                val id = path.substringAfter("/files/", "").substringBefore('/')
                if (id.isEmpty()) null else CloudProvider.GOOGLE_DRIVE to id
            }
            host.endsWith("pixeldrain.com") -> {
                val id = path.substringAfter("/api/file/", "").substringBefore('/')
                if (id.isEmpty()) null else CloudProvider.PIXELDRAIN to id
            }
            host.endsWith("gofile.io") -> {
                val id = path.substringAfter("/download/web/", "").substringBefore('/')
                if (id.isEmpty()) null else CloudProvider.GOFILE to id
            }
            else -> null
        }
    }

    /** The credential this URL was remembered with, or null when it needs none. */
    fun forUrl(url: String?): Credential? {
        val (provider, fileId) = parse(url) ?: return null
        return byFile[key(provider, fileId)]
    }

    /** A renewed credential for this URL's file, remembered for the next request too. */
    fun refresh(url: String?): Credential? {
        val (provider, fileId) = parse(url) ?: return null
        val accountId = byFile[key(provider, fileId)]?.accountId.orEmpty()
        val fresh = refresher?.invoke(provider, accountId) ?: return null
        remember(provider, fileId, fresh)
        return fresh
    }
}
