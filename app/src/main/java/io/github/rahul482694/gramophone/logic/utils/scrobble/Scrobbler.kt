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
import android.util.Log
import io.github.rahul482694.gramophone.logic.utils.PlayHistory
import java.util.concurrent.Executors

/**
 * Sends the plays the player already counts to ListenBrainz.
 *
 * A play reaches this class from [PlayHistory]'s tracker, so the rule for what counts as a listen
 * is the same one the listening stats use: half the track or four minutes, whichever comes first.
 * A skipped track is never sent, which is what ListenBrainz and Last.fm both ask for.
 *
 * Sending happens on its own thread and a failure is only logged: the app is a player first, and a
 * scrobbler that cannot reach the network must never interrupt the music or hold the UI.
 */
class Scrobbler(context: Context) {

    private val store = ListenBrainzStore(context)
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "scrobbler").apply { isDaemon = true }
    }

    /** Where the listens go, for the settings row: the account name, or null when not connected. */
    val connectedAs: String? get() = store.userName

    val isOn: Boolean get() = store.enabled

    fun submit(play: PlayHistory.Play) {
        val token = store.token ?: return
        if (!store.enabled) return
        val artist = play.artist?.takeIf { it.isNotBlank() } ?: return
        val title = play.title?.takeIf { it.isNotBlank() } ?: return
        val listen = Listen(
            artist = artist,
            title = title,
            album = play.album,
            listenedAt = play.startedAt / 1000,
            durationSeconds = null
        )
        io.execute {
            try {
                ListenBrainzClient(token).submit(listen)
            } catch (e: Exception) {
                Log.w("Scrobbler", "ListenBrainz refused the listen: ${e.message}")
            }
        }
    }

    fun close() {
        io.shutdown()
    }
}
