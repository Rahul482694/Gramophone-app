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
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lyrics for the tracks that carry none of their own.
 *
 * Most of his music has no lyrics in the file, and the lyrics page then says so and sits empty.
 * LRCLIB is a public database keyed by the artist, the title and the length of the track, which is
 * exactly what the app already knows about what it is playing. What comes back is either timed
 * lyrics, which the page can follow line by line, or plain ones, which it can still show.
 *
 * The answer is cached on the phone, so a track is asked for once and its lyrics survive a restart
 * and work offline afterwards.
 */
class LrcLibClient(
    private val baseUrl: String = "https://lrclib.net",
    private val cacheDir: File? = null,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000
) {

    companion object {
        /** LRCLIB asks callers to say who they are. */
        const val USER_AGENT = "Gramophone/1.1 (https://github.com/Rahul482694/Gramophone-app)"

        /** Parses one lookup. Prefers timed lyrics; falls back to plain ones. */
        fun parse(json: String): Result? {
            val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
            // LRCLIB sends "syncedLyrics": null for a track it only has plain words for, and
            // optString turns that JSON null into the four letters "null", which the page then drew
            // as a lyric line. isNull is the only way to tell the two apart.
            val synced = if (root.isNull("syncedLyrics")) null
            else root.optString("syncedLyrics").takeIf { it.isNotBlank() }
            val plain = if (root.isNull("plainLyrics")) null
            else root.optString("plainLyrics").takeIf { it.isNotBlank() }
            if (synced == null && plain == null) return null
            return Result(
                synced = synced,
                plain = plain,
                trackName = root.optString("trackName"),
                artistName = root.optString("artistName"),
                instrumental = root.optBoolean("instrumental", false)
            )
        }

        /** What LRCLIB knew about the track. */
        data class Result(
            val synced: String?,
            val plain: String?,
            val trackName: String,
            val artistName: String,
            val instrumental: Boolean
        ) {
            /** The text the page shows: timed when it exists, otherwise plain. */
            val text: String? get() = synced ?: plain
        }

        /** A stable file name for one track, so the cache survives restarts. */
        fun cacheKey(artist: String, title: String, durationSeconds: Int): String {
            val raw = "${artist.lowercase()}\u0000${title.lowercase()}\u0000$durationSeconds"
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(40)
        }
    }

    /** Looks a track up, from the cache when it has been asked before. */
    fun lyrics(artist: String, title: String, durationSeconds: Int): Result? {
        if (artist.isBlank() || title.isBlank()) return null
        val cached = readCache(artist, title, durationSeconds)
        if (cached != null) return cached
        val fetched = fetch(artist, title, durationSeconds) ?: return null
        writeCache(artist, title, durationSeconds, fetched)
        return fetched
    }

    /**
     * Asks LRCLIB for the track. The length is sent first because it is what tells two recordings of
     * the same song apart, and if the database has no entry at that length the lookup is repeated
     * without it: a file whose tags carry a different length than the database's entry is still the
     * same song, and a person would rather see the lyrics than a blank page over a few seconds.
     */
    private fun fetch(artist: String, title: String, durationSeconds: Int): Result? {
        val withLength = request(artist, title, durationSeconds)
        if (withLength != null || durationSeconds <= 0) return withLength
        return request(artist, title, 0)
    }

    private fun request(artist: String, title: String, durationSeconds: Int): Result? {
        val query = StringBuilder("/api/get")
            .append("?artist_name=").append(URLEncoder.encode(artist, "UTF-8"))
            .append("&track_name=").append(URLEncoder.encode(title, "UTF-8"))
        if (durationSeconds > 0) query.append("&duration=").append(durationSeconds)
        val connection = URL("$baseUrl$query").openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        return try {
            when (connection.responseCode) {
                200 -> parse(connection.inputStream.bufferedReader().use { it.readText() })
                // 404 means LRCLIB has never heard of the track, which is an answer, not a failure.
                else -> null
            }
        } catch (e: IOException) {
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun file(artist: String, title: String, durationSeconds: Int): File? {
        val dir = cacheDir ?: return null
        if (!dir.exists()) dir.mkdirs()
        return File(dir, cacheKey(artist, title, durationSeconds) + ".lrc")
    }

    private fun readCache(artist: String, title: String, durationSeconds: Int): Result? {
        val file = file(artist, title, durationSeconds) ?: return null
        if (!file.exists() || file.length() == 0L) return null
        val text = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return Result(synced = text, plain = null, trackName = title, artistName = artist, instrumental = false)
    }

    private fun writeCache(artist: String, title: String, durationSeconds: Int, result: Result) {
        val text = result.text ?: return
        val file = file(artist, title, durationSeconds) ?: return
        runCatching { file.writeText(text) }
    }
}
