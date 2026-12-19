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
package io.github.rahul482694.gramophone.logic.utils

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The headphone correction the listener has chosen, and the one place that fetches it.
 *
 * AutoEQ publishes one parametric profile per headphone, as text. A profile is small, so it is kept
 * as text on the phone: the choice survives a restart and works offline afterwards, which matters
 * because a correction that disappears when the network does is worse than none.
 *
 * Nothing here invents a curve. The text comes from the collection's own files, at
 * `results/<source>/<form>/<Headphone>/<Headphone> ParametricEQ.txt`, and what is stored is exactly
 * what was downloaded.
 */
object AutoEq {

    /** The chosen profile's name, as the collection names it. */
    const val KEY_NAME = "autoeq_profile_name"

    /** The profile text itself, so the correction works with no network. */
    const val KEY_TEXT = "autoeq_profile_text"

    /** Where the profiles live, per source and form. */
    private const val BASE = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results"

    /** The source the app asks first: measurements people can compare against each other. */
    const val DEFAULT_SOURCE = "oratory1990"

    /** Over-ear is the common case; in-ear is offered as well. */
    const val DEFAULT_FORM = "over-ear"

    const val USER_AGENT = "Gramophone/1.1 (https://github.com/Rahul482694/Gramophone-app)"

    /**
     * The profile in force. Read by the audio processor on the audio thread, written when the
     * listener picks one, which is why it is volatile.
     */
    @Volatile
    var profile: ParametricEq? = null
        private set

    /** The name of [profile], for the settings row. */
    @Volatile
    var profileName: String? = null
        private set

    /** Loads the saved choice, once, when the app starts. */
    fun load(prefs: SharedPreferences) {
        val name = prefs.getString(KEY_NAME, null)
        val text = prefs.getString(KEY_TEXT, null)
        if (name.isNullOrBlank() || text.isNullOrBlank()) {
            profile = null
            profileName = null
            return
        }
        profile = ParametricEq.parse(text)
        profileName = name
    }

    /** Applies a profile the caller already has the text of, and remembers it. */
    fun apply(prefs: SharedPreferences, name: String, text: String): Boolean {
        val parsed = ParametricEq.parse(text) ?: return false
        prefs.edit().putString(KEY_NAME, name).putString(KEY_TEXT, text).apply()
        profile = parsed
        profileName = name
        return true
    }

    /** Forgets the profile; the audio is left exactly as it is in the file. */
    fun clear(prefs: SharedPreferences) {
        prefs.edit().remove(KEY_NAME).remove(KEY_TEXT).apply()
        profile = null
        profileName = null
    }

    /** The URL of one headphone's parametric profile. */
    fun profileUrl(name: String, source: String = DEFAULT_SOURCE, form: String = DEFAULT_FORM): String {
        val encoded = URLEncoder.encode(name, "UTF-8").replace("+", "%20")
        return "$BASE/$source/$form/$encoded/$encoded%20ParametricEQ.txt"
    }

    /**
     * Fetches one profile. Returns the text, or null when the collection does not have it, which is
     * an answer rather than an error: a misspelled headphone should say so, not crash.
     */
    fun download(
        name: String,
        source: String = DEFAULT_SOURCE,
        form: String = DEFAULT_FORM,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 20_000
    ): String? {
        val connection = URL(profileUrl(name, source, form)).openConnection() as HttpURLConnection
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("User-Agent", USER_AGENT)
        return try {
            when (connection.responseCode) {
                200 -> connection.inputStream.bufferedReader().use { it.readText() }
                else -> null
            }
        } catch (e: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    /** Sets the profile directly, which is how the unit tests drive the audio chain. */
    internal fun setProfileForTest(eq: ParametricEq?) {
        profile = eq
        profileName = null
    }

    /** Where a downloaded profile is kept when the caller wants a file rather than a preference. */
    fun cacheFile(context: Context, name: String): File =
        File(File(context.cacheDir, "autoeq"), "$name.txt")
}
