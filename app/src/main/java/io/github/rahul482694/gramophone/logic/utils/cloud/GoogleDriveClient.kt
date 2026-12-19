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
import java.net.URLEncoder

/**
 * Talks to Google's own Drive API.
 *
 * Drive has no key that can read a person's own files: an API key only reaches files shared with
 * everyone, and his music is not going to be made public for this. So the account is a signed-in
 * Google account, and the app holds the tokens that sign-in produced: an access token that lasts an
 * hour, and a refresh token that is used to get the next one without asking him again.
 *
 * The files are found by asking for audio by its type, which is how Drive knows a file is music even
 * when it sits in a folder of its own. Each one streams from its own media URL with the access token
 * attached, which is the same request shape his phone makes in any browser.
 */
class GoogleDriveClient(
    private val accessToken: String,
    private val baseUrl: String = "https://www.googleapis.com",
    private val connectTimeoutMs: Int = 20_000,
    private val readTimeoutMs: Int = 30_000
) {

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"

        /** The query Drive answers with the music in the account. */
        const val AUDIO_QUERY = "mimeType contains 'audio/' and trashed = false"

        /** The query Drive answers with the account's folders. */
        const val FOLDER_QUERY = "mimeType = 'application/vnd.google-apps.folder' and trashed = false"

        /** Parses `files.list`. Every entry carries the id the media URL is built from. */
        fun parseFiles(json: String): List<CloudFile> {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
            val files = root.optJSONArray("files") ?: return emptyList()
            val out = ArrayList<CloudFile>()
            for (index in 0 until files.length()) {
                val file = files.optJSONObject(index) ?: continue
                val id = file.optString("id")
                if (id.isEmpty()) continue
                val name = file.optString("name", id)
                out.add(
                    CloudFile(
                        id = id,
                        name = name,
                        size = file.optString("size").toLongOrNull() ?: 0L,
                        mimeType = file.optString("mimeType", ""),
                        directUrl = mediaUrl(id)
                    )
                )
            }
            return out
        }

        /** The URL a file streams from. The access token is sent as a header, never in the URL. */
        fun mediaUrl(fileId: String, baseUrl: String = "https://www.googleapis.com"): String =
            "$baseUrl/drive/v3/files/$fileId?alt=media"

        /** Only the files the player can play, of a list of anything. */
        fun audioOnly(files: List<CloudFile>): List<CloudFile> =
            files.filter { PixeldrainClient.isAudio(it.name, it.mimeType) }
    }

    private fun get(path: String): String {
        val connection = URL("$baseUrl$path").openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "GET"
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code == 401) throw DriveTokenExpired()
            if (code !in 200..299) throw IOException("drive answered $code for $path")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Every audio file in the account, a page at a time. Drive answers a hundred at a time and says
     * whether there is more, so the whole library is collected rather than the first page.
     */
    fun audioFiles(parentId: String? = null): List<CloudFile> = audioOnly(list(AUDIO_QUERY, parentId))

    /** The folders in one place: the account's root, or inside another folder. */
    fun folders(parentId: String? = null): List<CloudFile> =
        list(FOLDER_QUERY, parentId).map { it.copy(isFolder = true) }

    /** Everything Drive answers for one query, a page at a time. */
    private fun list(condition: String, parentId: String?): List<CloudFile> {
        val out = ArrayList<CloudFile>()
        var pageToken: String? = null
        val scope = if (parentId.isNullOrEmpty()) condition else "$condition and '$parentId' in parents"
        do {
            val query = StringBuilder("/drive/v3/files?pageSize=200")
                .append("&fields=").append(URLEncoder.encode("files(id,name,mimeType,size),nextPageToken", "UTF-8"))
                .append("&q=").append(URLEncoder.encode(scope, "UTF-8"))
            pageToken?.let { query.append("&pageToken=").append(URLEncoder.encode(it, "UTF-8")) }
            val json = get(query.toString())
            out.addAll(parseFiles(json))
            pageToken = runCatching { JSONObject(json).optString("nextPageToken") }.getOrNull()
                ?.takeIf { it.isNotEmpty() }
        } while (pageToken != null)
        return out
    }
}

/** The access token has run out; the account's refresh token has to be used to get a new one. */
class DriveTokenExpired : IOException("the drive token has expired")
