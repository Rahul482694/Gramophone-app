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
package io.github.rahul482694.gramophone.logic.utils.artwork

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Cover art for the tracks that have none.
 *
 * iTunes Search is public, needs no key and no account, and answers with the artist, the album and
 * a cover for a plain text query, which is all the app has. It returns several candidates, so the
 * screen shows them and he picks, instead of the app guessing and writing the wrong cover into his
 * file.
 */
class ArtworkFetcher(
    private val baseUrl: String = "https://itunes.apple.com",
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) {

    data class Candidate(
        val title: String,
        val artist: String,
        val album: String,
        /** The large cover; the search answer only carries a 100 px thumbnail. */
        val artworkUrl: String,
        val thumbnailUrl: String,
    )

    companion object {
        const val USER_AGENT = "Gramophone/1.1 (https://github.com/Rahul482694/Gramophone-app)"

        /** iTunes hands out a 100 px thumbnail whose name says so; the same name at 600 is the cover. */
        fun largeUrl(thumbnailUrl: String): String =
            thumbnailUrl.replace("/100x100bb", "/600x600bb").replace("100x100bb", "600x600bb")

        /** Parses one search answer. Keeps only results that carry a cover. */
        fun parse(json: String): List<Candidate> {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
            val results = root.optJSONArray("results") ?: return emptyList()
            val out = ArrayList<Candidate>(results.length())
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val thumb = item.optString("artworkUrl100").takeIf { it.isNotBlank() } ?: continue
                out.add(
                    Candidate(
                        title = item.optString("trackName"),
                        artist = item.optString("artistName"),
                        album = item.optString("collectionName"),
                        artworkUrl = largeUrl(thumb),
                        thumbnailUrl = thumb,
                    )
                )
            }
            return out
        }
    }

    /** The covers that match what the file says it is. Empty on any failure, never an exception. */
    fun search(artist: String, title: String, limit: Int = 8): List<Candidate> {
        val term = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
        if (term.isBlank()) return emptyList()
        val query = "term=" + URLEncoder.encode(term, "UTF-8") +
                "&entity=song&limit=" + limit.coerceIn(1, 25)
        return try {
            val json = get("$baseUrl/search?$query") ?: return emptyList()
            parse(json)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The cover's own bytes, ready to be written into the file. */
    fun download(url: String): ByteArray? = try {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
        }
        try {
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.use { it.readBytes() }.takeIf { it.size > 1024 }
        } finally {
            connection.disconnect()
        }
    } catch (e: IOException) {
        null
    }

    private fun get(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            setRequestProperty("User-Agent", USER_AGENT)
        }
        return try {
            if (connection.responseCode !in 200..299) null
            else connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
