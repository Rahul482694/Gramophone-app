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

package io.github.rahul482694.gramophone.logic.utils.scrobble

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Where the listens go, and the token that lets them in.
 *
 * ListenBrainz asks nothing of an app: no key to register, no secret to ship. Each person takes
 * the user token from their own ListenBrainz settings page and pastes it here, and the app sends
 * their listens to their own account. Nothing is forwarded anywhere else, and ListenBrainz does not
 * pass listens on to Last.fm (it only imports from it), so a Last.fm profile is not updated by this.
 *
 * The token is the account's whole credential, so it is kept in the app's own preferences and never
 * logged.
 */
class ListenBrainzStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences("scrobbling", Context.MODE_PRIVATE)

    var token: String?
        get() = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value?.trim()).apply()
        }

    /** The name ListenBrainz gave back when the token was checked, for the settings row. */
    var userName: String?
        get() = prefs.getString(KEY_USER, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_USER, value).apply()
        }

    /** Scrobbling is on when there is a token and the user has not turned it off. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true) && token != null
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    fun forget() {
        prefs.edit().remove(KEY_TOKEN).remove(KEY_USER).apply()
    }

    private companion object {
        const val KEY_TOKEN = "listenbrainz_token"
        const val KEY_USER = "listenbrainz_user"
        const val KEY_ENABLED = "listenbrainz_enabled"
    }
}

/** One listen, as ListenBrainz wants it. */
data class Listen(
    val artist: String,
    val title: String,
    val album: String?,
    /** Seconds since the epoch, when the track started. */
    val listenedAt: Long,
    val durationSeconds: Long?
)

/** What a token check came back with. */
sealed class TokenCheck {
    data class Valid(val userName: String) : TokenCheck()
    data object Invalid : TokenCheck()
    data class Failed(val reason: String) : TokenCheck()
}

/**
 * Talks to ListenBrainz's own API.
 *
 * Two calls matter: checking a token when it is pasted (so the screen can say whose account it is
 * before anything is sent), and submitting a listen. Both are plain JSON over HTTPS, and a submit
 * that fails is reported to the caller rather than swallowed, so a wrong token shows up on the
 * settings screen instead of silently losing listens.
 */
class ListenBrainzClient(
    private val token: String,
    private val baseUrl: String = "https://api.listenbrainz.org"
) {

    /** Whose token this is, or why it is not usable. */
    fun checkToken(): TokenCheck {
        return try {
            val body = get("$baseUrl/1/validate-token")
            val json = JSONObject(body)
            when {
                json.optBoolean("valid", false) -> {
                    val name = json.optString("user_name", "")
                    if (name.isBlank()) TokenCheck.Invalid else TokenCheck.Valid(name)
                }

                json.optInt("code", 0) == 200 -> TokenCheck.Invalid
                else -> TokenCheck.Invalid
            }
        } catch (e: IOException) {
            TokenCheck.Failed(e.message ?: "no answer from ListenBrainz")
        }
    }

    /** Sends one listen. Throws [IOException] with ListenBrainz's own words when it refuses. */
    fun submit(listen: Listen) {
        val metadata = JSONObject().apply {
            put("artist_name", listen.artist)
            put("track_name", listen.title)
            listen.album?.takeIf { it.isNotBlank() }?.let { put("release_name", it) }
            listen.durationSeconds?.takeIf { it > 0 }?.let {
                put(
                    "additional_info",
                    JSONObject().put("duration_ms", it * 1000).put("media_player", "Gramophone")
                )
            }
        }
        val payload = JSONArray().put(
            JSONObject().apply {
                put("listened_at", listen.listenedAt)
                put("track_metadata", metadata)
            }
        )
        val body = JSONObject().apply {
            put("listen_type", "single")
            put("payload", payload)
        }.toString()
        post("$baseUrl/1/submit-listens", body)
    }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Authorization", "Token $token")
            connection.setRequestProperty("Accept", "application/json")
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw IOException("ListenBrainz answered $code $text")
            text
        } finally {
            connection.disconnect()
        }
    }

    private fun post(url: String, body: String) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Token $token")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val text = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw IOException("ListenBrainz answered $code $text")
            }
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * The Last.fm client, kept here but dormant.
 *
 * Last.fm now asks for a paid Pro subscription before it will issue an API key, so this app ships
 * without one and never calls this class. It is left in place for the day a key exists: fill in
 * [apiKey] and [apiSecret], and [submit] starts working against Last.fm's own API. Nothing in the
 * app calls it while [isConfigured] is false.
 */
object LastFm {
    /** Empty on purpose: see the class comment. */
    const val apiKey: String = ""
    const val apiSecret: String = ""

    val isConfigured: Boolean get() = apiKey.isNotBlank() && apiSecret.isNotBlank()

    fun submit(sessionKey: String, listen: Listen) {
        if (!isConfigured) return
        val body = buildString {
            append("method=track.scrobble")
            append("&api_key=").append(apiKey)
            append("&sk=").append(sessionKey)
            append("&artist[0]=").append(encode(listen.artist))
            append("&track[0]=").append(encode(listen.title))
            listen.album?.takeIf { it.isNotBlank() }?.let { append("&album[0]=").append(encode(it)) }
            append("&timestamp[0]=").append(listen.listenedAt)
            append("&format=json")
        }
        val connection = URL("https://ws.audioscrobbler.com/2.0/").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(body.toByteArray()) }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")
}
