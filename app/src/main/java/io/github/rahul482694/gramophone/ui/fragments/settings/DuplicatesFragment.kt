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
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.DuplicateGroup
import io.github.rahul482694.gramophone.logic.utils.Duplicates
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class DuplicatesActivity : BaseSettingsActivity(
    R.string.settings_duplicates,
    { DuplicatesFragment() }
)

/**
 * The songs that are in the library more than once, with every file of each one.
 *
 * This screen only reads: it says where each copy lives, how big it is and how long it plays, and
 * which copy is the biggest. Nothing is deleted from here, because a wrong delete takes a file off
 * the phone for good; the files are named so he can remove the one he does not want in his own file
 * manager, or ask for a delete button once he has seen how it groups his library.
 */
class DuplicatesFragment : Fragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_duplicates, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.keepClearOfSystemBars()
        val summary = view.findViewById<TextView>(R.id.duplicates_summary)
        val list = view.findViewById<LinearLayout>(R.id.duplicates_list)
        scope.launch {
            val groups = withContext(Dispatchers.IO) { Duplicates.find(requireContext()) }
            if (!isAdded) return@launch
            summary.text = if (groups.isEmpty()) {
                getString(R.string.duplicates_none)
            } else {
                getString(
                    R.string.duplicates_found,
                    groups.size,
                    megabytes(groups.sumOf { it.wastedBytes })
                )
            }
            groups.forEach { list.addView(groupView(it)) }
        }
    }

    private fun groupView(group: DuplicateGroup): View {
        val block = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(20))
        }
        block.addView(
            TextView(requireContext()).apply {
                text = if (group.artist.isBlank()) group.title
                else "${group.title} — ${group.artist}"
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        block.addView(
            TextView(requireContext()).apply {
                text = getString(
                    R.string.duplicates_group_line,
                    group.files.size,
                    megabytes(group.wastedBytes),
                    if (group.identical) getString(R.string.duplicates_same_recording)
                    else getString(R.string.duplicates_different_files)
                )
                textSize = 13f
                setPadding(0, dp(2), 0, dp(6))
            }
        )
        group.files.forEachIndexed { index, file ->
            block.addView(
                TextView(requireContext()).apply {
                    text = buildString {
                        append(if (index == 0) "★ " else "· ")
                        append(megabytes(file.sizeBytes))
                        append(" · ")
                        append(duration(file.durationMs))
                        if (file.bitrate > 0) {
                            append(" · ")
                            append(file.bitrate / 1000)
                            append(" kbps")
                        }
                        append("\n")
                        append(file.path)
                    }
                    textSize = 12f
                    setPadding(0, dp(2), 0, dp(4))
                }
            )
        }
        return block
    }

    private fun megabytes(bytes: Long): String =
        String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))

    private fun duration(ms: Long): String {
        val total = ms / 1000
        return String.format(Locale.ROOT, "%d:%02d", total / 60, total % 60)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        scope.cancel()
        super.onDestroyView()
    }
}
