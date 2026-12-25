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

import android.app.Activity
import android.content.IntentSender
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.rahul482694.gramophone.R
import uk.akane.libphonograph.manipulator.ItemManipulator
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
 * It says where each copy lives, how big it is and how long it plays, and which copy is the biggest,
 * and it can remove the extras: the first copy of a group is the one kept, every other one goes, and
 * the question before it names each file and what it frees. On Android 10 and later the system asks
 * its own question as well, so a wrong delete takes two taps and a dialog that lists the files.
 */
class DuplicatesFragment : Fragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_duplicates, container, false)

    private lateinit var summary: TextView
    private lateinit var list: LinearLayout
    private var note: String? = null

    private val deleteRequest =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                note = null
                reload()
            } else if (result.resultCode != Activity.RESULT_CANCELED) {
                note = getString(R.string.duplicates_delete_failed)
                reload()
            }
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.keepClearOfSystemBars()
        summary = view.findViewById(R.id.duplicates_summary)
        list = view.findViewById(R.id.duplicates_list)
        reload()
    }

    /** Reads the library again, so the screen always shows what is on the phone right now. */
    private fun reload() {
        scope.launch {
            val groups = withContext(Dispatchers.IO) { Duplicates.find(requireContext()) }
            if (!isAdded) return@launch
            list.removeAllViews()
            summary.text = if (groups.isEmpty()) {
                getString(R.string.duplicates_none)
            } else {
                resources.getQuantityString(
                    R.plurals.duplicates_found,
                    groups.size,
                    groups.size,
                    megabytes(groups.sumOf { it.wastedBytes })
                )
            }
            note?.let { message ->
                list.addView(
                    TextView(requireContext()).apply {
                        text = message
                        textSize = 14f
                        setPadding(0, dp(4), 0, dp(12))
                    }
                )
            }
            groups.forEach { list.addView(groupView(it)) }
        }
    }

    /**
     * Deletes every copy of a group but the first. The dialog names each file and what it frees, so
     * the list he is agreeing to is the list that goes; on Android 10 and later the system then asks
     * its own question before anything leaves the phone.
     */
    private fun deleteExtras(group: DuplicateGroup) {
        val extras = group.files.drop(1)
        if (extras.isEmpty()) return
        val names = extras.joinToString("\n") { "${megabytes(it.sizeBytes)} · ${it.path}" }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.duplicates_delete, extras.size))
            .setMessage(
                getString(
                    R.string.duplicates_delete_question,
                    names,
                    megabytes(group.wastedBytes)
                )
            )
            .setPositiveButton(R.string.duplicates_confirm) { _, _ ->
                scope.launch {
                    val freed = group.wastedBytes
                    val done = withContext(Dispatchers.IO) {
                        ItemManipulator.deleteFilesFromScreen(
                            requireContext(),
                            { sender: IntentSender ->
                                deleteRequest.launch(
                                    IntentSenderRequest.Builder(sender).build()
                                )
                            },
                            extras.map { it.id }
                        )
                    }
                    if (done) {
                        note = resources.getQuantityString(
                            R.plurals.duplicates_deleted,
                            extras.size,
                            extras.size,
                            megabytes(freed)
                        )
                        reload()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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
        if (group.files.size > 1) {
            block.addView(
                MaterialButton(requireContext()).apply {
                    text = getString(R.string.duplicates_delete, group.files.size - 1)
                    setOnClickListener { deleteExtras(group) }
                }
            )
        }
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
