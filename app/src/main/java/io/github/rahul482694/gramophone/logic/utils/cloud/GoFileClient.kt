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

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** GoFile will not list a free account's files: listing is a premium endpoint there. */
class GoFilePremiumRequired : IOException("gofile needs a premium account to list files")

/** The account behind a GoFile credential: where its files hang from, and what tier it is on. */
data class GoFileAccount(
    val id: String,
    val rootFolder: String,
    val tier: String
)

/**
 * Talks to GoFile's own API.
 *
 * GoFile's credential is two things, not one: an account id and a token. The token alone cannot
 * find its account, which the API itself shows: asking for the account by token is refused, and
 * posting a new account with the token in the header just mints a fresh guest. So the settings
 * screen asks for both, and everything here is built on the pair.
 *
 * The root folder id is what the file tree hangs from, and each file carries its own download link,
 * which is what the player streams: GoFile does not serve a stable per-id URL the way Pixeldrain
 * does.
 */
class GoFileClient(
    private val accountId: String,
    private val token: String,
    private val baseUrl: String = "https://api.gofile.io",
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000
) {

    companion object {
        /** Parses the answer of `/accounts/{id}`. */
        fun parseAccount(json: String): GoFileAccount? {
            val root = JSONObject(json)
            if (!root.optString("status").equals("ok", ignoreCase = true)) return null
            val data = root.optJSONObject("data") ?: return null
            val id = data.optString("id")
            if (id.isEmpty()) return null
            return GoFileAccount(
                id = id,
                rootFolder = data.optString("rootFolder", id),
                tier = data.optString("tier", "")
            )
        }

        /**
         * Parses the answer of `/contents/{id}`. A folder answers with a `children` object keyed by
         * id; a child says whether it is a file or a folder, and a file carries the link it can be
         * downloaded from while that link lasts.
         */
        fun parseContents(json: String): List<CloudFile> {
            val root = JSONObject(json)
            if (!root.optString("status").equals("ok", ignoreCase = true)) return emptyList()
            val data = root.optJSONObject("data") ?: return emptyList()
            val children = data.optJSONObject("children") ?: return emptyList()
            val out = ArrayList<CloudFile>()
            for (key in children.keys()) {
                val child = children.optJSONObject(key) ?: continue
                val type = child.optString("type")
                val isFolder = type.equals("folder", ignoreCase = true)
                if (!isFolder && !type.equals("file", ignoreCase = true)) continue
                val id = child.optString("id", key)
                if (id.isEmpty()) continue
                val link = child.optString("link")
                out.add(
                    CloudFile(
                        id = id,
                        name = child.optString("name", id),
                        size = child.optLong("size", 0L),
                        mimeType = child.optString("mimeType", ""),
                        directUrl = link.ifEmpty { null },
                        isFolder = isFolder
                    )
                )
            }
            return out
        }

        /** Only the files the player can play, of a list of anything: folders are not music. */
        fun audioOnly(files: List<CloudFile>): List<CloudFile> =
            files.filter { !it.isFolder && PixeldrainClient.isAudio(it.name, it.mimeType) }
    }

    private fun request(path: String): String {
        val connection = URL("$baseUrl$path").openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("gofile answered $code for $path")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** The account the pair belongs to, or null when the API refuses the pair. */
    fun account(): GoFileAccount? = parseAccount(request("/accounts/$accountId"))

    /**
     * Every file in the account's root folder, folders skipped.
     *
     * Listing is one of GoFile's premium endpoints: a free account answers error-notPremium, and the
     * app says so instead of showing an empty drive, because an empty drive looks like a bug.
     */
    fun files(account: GoFileAccount = account() ?: throw IOException("no gofile account")): List<CloudFile> =
        entries(account.rootFolder).filterNot { it.isFolder }

    /** Everything inside one folder: the folders in it and the files in it. */
    fun entries(folderId: String): List<CloudFile> {
        val json = request("/contents/$folderId")
        if (JSONObject(json).optString("status") == "error-notPremium") {
            throw GoFilePremiumRequired()
        }
        return parseContents(json)
    }

    /** Only the ones the player can play. */
    fun audioFiles(account: GoFileAccount = account() ?: throw IOException("no gofile account")): List<CloudFile> =
        audioOnly(files(account))
}
