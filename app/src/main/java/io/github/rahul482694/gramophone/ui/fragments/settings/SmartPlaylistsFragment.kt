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
package io.github.rahul482694.gramophone.ui.fragments.settings

import android.content.ComponentName
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import com.google.android.material.button.MaterialButton
import com.google.common.util.concurrent.ListenableFuture
import io.github.rahul482694.gramophone.logic.GramophonePlaybackService
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.PlayHistory
import io.github.rahul482694.gramophone.logic.utils.SmartPlaylist
import io.github.rahul482694.gramophone.logic.utils.SmartPlaylists
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class SmartPlaylistsActivity : BaseSettingsActivity(
    R.string.settings_smart_playlists,
    { SmartPlaylistsFragment() }
)

/**
 * The playlists the app works out from the library and the listening history.
 *
 * Each one shows what rule made it and how many songs are in it, and saving it writes a real
 * playlist file beside the others, so it turns up in Playlists and behaves like any playlist he made
 * himself. Saving the same rule again refreshes that playlist instead of adding a second copy.
 */
class SmartPlaylistsFragment : Fragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var browser: ListenableFuture<MediaBrowser>? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_smart_playlists, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // This screen's last button sat under the navigation bar; a plain scroll view has to keep
        // room for the bar itself.
        view.keepClearOfSystemBars()
        val summary = view.findViewById<TextView>(R.id.smart_summary)
        val list = view.findViewById<LinearLayout>(R.id.smart_list)
        val history = PlayHistory(requireContext())
        scope.launch {
            val playlists = withContext(Dispatchers.IO) {
                SmartPlaylists.build(requireContext(), history)
            }
            if (!isAdded) return@launch
            summary.text = getString(R.string.smart_found, playlists.size)
            playlists.forEach { playlist -> list.addView(row(playlist)) }
        }
    }

    private fun row(playlist: SmartPlaylist): View {
        val block = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        block.addView(
            TextView(requireContext()).apply {
                text = playlist.name
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        block.addView(
            TextView(requireContext()).apply {
                text = playlist.description
                textSize = 13f
                setPadding(0, dp(2), 0, dp(4))
            }
        )
        val count = TextView(requireContext()).apply {
            text = resources.getQuantityString(
                R.plurals.smart_song_count, playlist.tracks.size, playlist.tracks.size
            )
            textSize = 13f
        }
        block.addView(count)
        if (playlist.tracks.isNotEmpty()) {
            // What is in it, so the list is not just a number he has to take on trust.
            block.addView(
                TextView(requireContext()).apply {
                    text = getString(
                        R.string.smart_preview,
                        playlist.tracks.take(3).joinToString(", ") { it.title }
                    )
                    textSize = 13f
                    setPadding(0, dp(4), 0, dp(6))
                }
            )
        }
        val feedback = TextView(requireContext()).apply { textSize = 13f }
        val play = MaterialButton(requireContext()).apply {
            text = getString(R.string.smart_play)
            isEnabled = playlist.tracks.isNotEmpty()
            setOnClickListener { play(playlist, feedback) }
        }
        block.addView(play)
        block.addView(feedback)
        val save = MaterialButton(requireContext()).apply {
            text = getString(R.string.smart_save)
            isEnabled = playlist.tracks.isNotEmpty()
            setOnClickListener {
                isEnabled = false
                scope.launch {
                    val name = withContext(Dispatchers.IO) {
                        runCatching { SmartPlaylists.save(requireContext(), playlist) }.getOrNull()
                    }
                    count.text = if (name != null) {
                        getString(R.string.smart_saved, name, playlist.tracks.size)
                    } else {
                        getString(R.string.smart_save_failed)
                    }
                    isEnabled = true
                }
            }
        }
        block.addView(save)
        return block
    }

    /**
     * Plays the list as it stands right now, without saving it first: the point of working it out is
     * to hear it. The same player every other screen uses is asked for the queue, so this screen
     * needs no player of its own.
     */
    private fun play(playlist: SmartPlaylist, feedback: TextView) {
        val context = requireContext().applicationContext
        val items = playlist.tracks.map { track ->
            MediaItem.Builder()
                .setUri(Uri.fromFile(File(track.path)))
                .setMediaId(track.id.toString())
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist)
                        .build()
                )
                .build()
        }
        if (items.isEmpty()) return
        val future = browser ?: run {
            val token = SessionToken(
                context,
                ComponentName(context, GramophonePlaybackService::class.java)
            )
            MediaBrowser.Builder(context, token).buildAsync().also { browser = it }
        }
        future.addListener({
            val player: MediaBrowser? = runCatching { future.get() }.getOrNull()
            if (player == null) {
                feedback.text = getString(R.string.smart_play_failed)
                return@addListener
            }
            player.setMediaItems(items, 0, 0L)
            player.prepare()
            player.play()
            feedback.text = getString(R.string.smart_playing, items.size, playlist.name)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        scope.cancel()
        browser?.let { future -> if (future.isDone) runCatching { future.get().release() } }
        browser = null
        super.onDestroyView()
    }
}
