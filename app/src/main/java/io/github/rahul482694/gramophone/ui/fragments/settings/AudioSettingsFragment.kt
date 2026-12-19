/*
 *     Copyright (C) 2024 Akane Foundation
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

import android.os.Bundle
import androidx.preference.Preference
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.AutoEq
import io.github.rahul482694.gramophone.logic.utils.PostAmpAudioOutputProvider
import io.github.rahul482694.gramophone.ui.fragments.BasePreferenceFragment
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity

class AudioSettingsActivity : BaseSettingsActivity(
    R.string.settings_player_options,
    { AudioSettingsFragment() })

class AudioSettingsFragment : BasePreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_audio, rootKey)
        findPreference<Preference>("rg_boost_gain_category")!!.isVisible =
            PostAmpAudioOutputProvider.isVolumeAvailable || PostAmpAudioOutputProvider.isDpeAvailable
    }

    override fun onResume() {
        super.onResume()
        updateAutoEqSummary()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "replaygain" -> {
                startActivity(ReplayGainSettingsActivity::class.java)
            }

            "autoeq_profile" -> {
                showAutoEqDialog()
                return true
            }
        }
        return super.onPreferenceTreeClick(preference)
    }

    private fun updateAutoEqSummary() {
        val row = findPreference<Preference>("autoeq_profile") ?: return
        row.summary = AutoEq.profileName ?: getString(R.string.settings_autoeq_summary)
    }

    /**
     * Asks for the headphone's name and fetches its profile. The name has to be the collection's
     * own spelling, which is why the row says so rather than offering a list of everything AutoEQ
     * has ever measured.
     */
    private fun showAutoEqDialog() {
        val input = android.widget.EditText(requireContext()).apply {
            hint = getString(R.string.settings_autoeq_hint)
            setSingleLine()
            setText(AutoEq.profileName.orEmpty())
        }
        val padding = (20 * resources.displayMetrics.density).toInt()
        val container = android.widget.FrameLayout(requireContext()).apply {
            addView(input, android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(padding, padding / 2, padding, 0) })
        }
        androidx.appcompat.app.AlertDialog.Builder(requireContext())
            .setTitle(R.string.settings_autoeq)
            .setView(container)
            .setPositiveButton(R.string.settings_autoeq_apply) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) applyAutoEq(name)
            }
            .setNeutralButton(R.string.settings_autoeq_clear) { _, _ ->
                AutoEq.clear(androidx.preference.PreferenceManager
                    .getDefaultSharedPreferences(requireContext()))
                updateAutoEqSummary()
                android.widget.Toast.makeText(
                    requireContext(), R.string.settings_autoeq_cleared,
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.settings_autoeq_cancel, null)
            .show()
    }

    /** Downloads one profile off the main thread and applies it when it arrives. */
    private fun applyAutoEq(name: String) {
        val context = requireContext().applicationContext
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        android.widget.Toast.makeText(
            context, context.getString(R.string.settings_autoeq_working, name),
            android.widget.Toast.LENGTH_SHORT
        ).show()
        Thread {
            val text = AutoEq.download(name)
            val applied = text != null && AutoEq.apply(prefs, name, text)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!isAdded) return@post
                updateAutoEqSummary()
                android.widget.Toast.makeText(
                    requireContext(),
                    if (applied) getString(R.string.settings_autoeq_applied, name)
                    else getString(R.string.settings_autoeq_missing, name),
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }.start()
    }
}
