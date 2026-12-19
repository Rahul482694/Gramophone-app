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

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * One file or folder on a cloud drive, as the library and the drive screen need it: an id, a name,
 * and for a file the way to stream it.
 */
data class CloudFile(
    val id: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    /** A link the provider hands out for this file, when streaming is not a plain id lookup. */
    val directUrl: String? = null,
    /** True when this is a folder: it has no bytes to play, only things inside it. */
    val isFolder: Boolean = false
) {
    /** What a person reads: "2.4 GB". */
    val readableSize: String
        get() = CloudDriveFormat.readable(size)
}

/** What the account says about itself: who it is and what it is allowed to do. */
data class CloudAccount(
    val username: String,
    val plan: String,
    val fileCount: Int,
    val storageUsed: Long
)

/**
 * Talks to Pixeldrain's own API, no rclone in between: rclone refuses his free account, and a
 * handful of REST calls is all this needs.
 *
 * The API key goes in as the password of basic auth with an empty user name, which is what
 * Pixeldrain documents for its own API.
 */
class PixeldrainClient(
    private val apiKey: String,
    private val baseUrl: String = "https://pixeldrain.com",
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000
) {

    companion object {
        /** Everything the player can play. Pixeldrain reports the type, but not always. */
        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "alac", "aiff", "dsf", "ape"
        )

        /** A URL the player can stream. The id alone is enough, and no key is needed for it. */
        fun streamUrl(file: CloudFile, baseUrl: String = "https://pixeldrain.com"): String =
            "$baseUrl/api/file/${file.id}?download"

        fun isAudio(name: String, mimeType: String): Boolean {
            if (mimeType.startsWith("audio/", ignoreCase = true)) return true
            if (mimeType.equals("application/ogg", ignoreCase = true)) return true
            val extension = name.substringAfterLast('.', "").lowercase()
            return extension in AUDIO_EXTENSIONS
        }

        /** Parses the answer of `/api/user/files`. */
        fun parseFiles(json: String): List<CloudFile> {
            // The endpoint answers either a bare array or an object with a "files" array, depending
            // on the version; accept both. Which one it is has to be decided before parsing, since
            // the wrong parser throws rather than returning null.
            val files = if (json.trimStart().startsWith("[")) {
                JSONArray(json)
            } else {
                JSONObject(json).optJSONArray("files") ?: JSONArray()
            }
            val out = ArrayList<CloudFile>(files.length())
            for (index in 0 until files.length()) {
                val item = files.optJSONObject(index) ?: continue
                val id = item.optString("id")
                if (id.isEmpty()) continue
                out.add(
                    CloudFile(
                        id = id,
                        name = item.optString("name", id),
                        size = item.optLong("size", 0L),
                        mimeType = item.optString("mime_type", "")
                    )
                )
            }
            return out
        }

        fun parseAccount(json: String): CloudAccount? {
            val object0 = JSONObject(json)
            val username = object0.optString("username")
            if (username.isEmpty()) return null
            return CloudAccount(
                username = username,
                plan = object0.optJSONObject("subscription")?.optString("name") ?: "",
                fileCount = object0.optInt("file_count", 0),
                storageUsed = object0.optLong("storage_space_used", 0L)
            )
        }
    }

    private fun request(path: String): String {
        val connection = URL("$baseUrl$path").openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "GET"
        val credentials = Base64.encodeToString(":$apiKey".toByteArray(), Base64.NO_WRAP)
        connection.setRequestProperty("Authorization", "Basic $credentials")
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("pixeldrain answered $code for $path")
            }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun account(): CloudAccount? = parseAccount(request("/api/user"))

    /** Every file on the account, newest first. */
    fun files(): List<CloudFile> = parseFiles(request("/api/user/files?sort=date_upload&order=desc"))

    /** Only the ones the player can play. */
    fun audioFiles(): List<CloudFile> = files().filter { isAudio(it.name, it.mimeType) }

    /** A URL the player can stream, on the host this client was built for. */
    fun streamUrl(file: CloudFile): String = streamUrl(file, baseUrl)
}
