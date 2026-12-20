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

import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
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

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_smart_playlists, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        // The app draws edge to edge, and this screen's last button sat under the navigation bar.
        // The scroll view keeps room for the bar, so the last row can be scrolled clear of it.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()
            )
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bars.bottom + dp(16))
            insets
        }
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        scope.cancel()
        super.onDestroyView()
    }
}
