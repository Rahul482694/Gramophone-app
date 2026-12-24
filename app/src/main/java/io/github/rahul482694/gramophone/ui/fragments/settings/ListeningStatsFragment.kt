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

import android.os.Bundle
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButtonToggleGroup
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.PlayHistory
import io.github.rahul482694.gramophone.ui.fragments.BaseSettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class ListeningStatsActivity : BaseSettingsActivity(
    R.string.settings_listening_stats,
    { ListeningStatsFragment() }
)

/**
 * What has actually been played, by period, from the history the player keeps on the device.
 *
 * The numbers come from the same rows the player writes as it plays, so nothing here is estimated:
 * a play is counted once a track has been heard for half its length or four minutes, whichever is
 * shorter, and the time is the time the player spent on it.
 */
class ListeningStatsFragment : Fragment() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var history: PlayHistory
    private var period = Period.TODAY

    enum class Period { TODAY, WEEK, MONTH, ALL }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_listening_stats, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.keepClearOfSystemBars()
        history = PlayHistory(requireContext())
        view.findViewById<MaterialButtonToggleGroup>(R.id.stats_period)
            .addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                period = when (checkedId) {
                    R.id.stats_period_week -> Period.WEEK
                    R.id.stats_period_month -> Period.MONTH
                    R.id.stats_period_all -> Period.ALL
                    else -> Period.TODAY
                }
                load(view)
            }
        view.findViewById<View>(R.id.stats_recap_save).setOnClickListener {
            saveRecap(view.findViewById(R.id.stats_recap_card))
        }
        load(view)
    }

    /** The period's name as the recap heading says it. */
    private fun periodLabel(): String = getString(
        when (period) {
            Period.TODAY -> R.string.stats_recap_period_today
            Period.WEEK -> R.string.stats_recap_period_week
            Period.MONTH -> R.string.stats_recap_period_month
            Period.ALL -> R.string.stats_recap_period_all
        }
    )

    private fun bounds(period: Period): Pair<Long, Long> {
        val now = System.currentTimeMillis()
        val calendar = Calendar.getInstance()
        when (period) {
            Period.TODAY -> {
                calendar.set(Calendar.HOUR_OF_DAY, 0)
                calendar.set(Calendar.MINUTE, 0)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
            }

            Period.WEEK -> {
                calendar.set(Calendar.HOUR_OF_DAY, 0)
                calendar.set(Calendar.MINUTE, 0)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
                // Weeks start on Monday, which is how the app's own date grouping counts them.
                val day = calendar.get(Calendar.DAY_OF_WEEK)
                val back = if (day == Calendar.SUNDAY) 6 else day - Calendar.MONDAY
                calendar.add(Calendar.DAY_OF_MONTH, -back)
            }

            Period.MONTH -> {
                calendar.set(Calendar.DAY_OF_MONTH, 1)
                calendar.set(Calendar.HOUR_OF_DAY, 0)
                calendar.set(Calendar.MINUTE, 0)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
            }

            Period.ALL -> return 0L to now + 1
        }
        return calendar.timeInMillis to now + 1
    }

    private fun load(view: View) {
        val (from, to) = bounds(period)
        val hours = view.findViewById<TextView>(R.id.stats_hours)
        val plays = view.findViewById<TextView>(R.id.stats_plays)
        val artists = view.findViewById<LinearLayout>(R.id.stats_artists)
        val tracks = view.findViewById<LinearLayout>(R.id.stats_tracks)
        val empty = view.findViewById<TextView>(R.id.stats_empty)
        hours.text = getString(R.string.stats_loading)
        scope.launch {
            val listened = withContext(Dispatchers.IO) { history.totalListenedMs(from, to) }
            val topArtists = withContext(Dispatchers.IO) { history.topArtists(from, to) }
            val topTracks = withContext(Dispatchers.IO) { history.topTracks(from, to) }
            val count = withContext(Dispatchers.IO) { history.playCount(from, to) }
            // Not "artists": that name is already the top-artists list's container below.
            val artistCount = withContext(Dispatchers.IO) { history.distinctArtists(from, to) }
            if (!isAdded) return@launch
            hours.text = formatDuration(listened)
            plays.text = resources.getQuantityString(R.plurals.stats_plays, count, count)
            view.findViewById<TextView>(R.id.stats_recap_heading).text =
                getString(R.string.stats_recap_heading, periodLabel())
            view.findViewById<TextView>(R.id.stats_recap_artist).text = namedCount(topArtists.firstOrNull())
            view.findViewById<TextView>(R.id.stats_recap_track).text = namedCount(topTracks.firstOrNull())
            val variety = view.findViewById<TextView>(R.id.stats_recap_artists)
            variety.text = resources.getQuantityString(
                R.plurals.stats_recap_artists, artistCount, artistCount
            )
            // "0 different artists" under a track that simply has no artist tag says nothing
            // useful, so the line stays out until there is a name to count.
            variety.visibility = if (artistCount > 0) View.VISIBLE else View.GONE
            fill(artists, topArtists)
            fill(tracks, topTracks)
            empty.visibility = if (listened <= 0 && topArtists.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun fill(container: LinearLayout, rows: List<Pair<String, Int>>) {
        container.removeAllViews()
        for ((index, row) in rows.withIndex()) {
            val line = TextView(requireContext())
            line.text = getString(R.string.stats_row, index + 1, row.first, row.second)
            line.textSize = 15f
            line.setPadding(0, (8 * resources.displayMetrics.density).toInt(), 0, 0)
            container.addView(line)
        }
    }

    /** "Perry Como · 3 plays", or a plain line when the period has no name to show. */
    private fun namedCount(row: Pair<String, Int>?): String =
        if (row == null) {
            getString(R.string.stats_recap_none)
        } else {
            resources.getQuantityString(R.plurals.stats_recap_named_count, row.second, row.first, row.second)
        }

    /**
     * Writes the recap card itself to Pictures/Gramophone as a PNG, so he can keep it or send it on.
     * The image is drawn from the card he is looking at rather than rebuilt from the numbers, so the
     * two can never say different things.
     */
    private fun saveRecap(card: View) {
        if (card.width <= 0 || card.height <= 0) {
            Toast.makeText(requireContext(), R.string.stats_recap_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        // The button is part of the card on screen but not part of what he wants to keep, so it is
        // taken out for the drawing and put back straight after.
        val saveButton = card.findViewById<View>(R.id.stats_recap_save)
        saveButton.visibility = View.GONE
        val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        card.draw(Canvas(bitmap))
        saveButton.visibility = View.VISIBLE
        val name = "gramophone-recap-" +
                SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
        val ok = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = requireContext().contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/Gramophone"
                    )
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri == null) {
                    false
                } else {
                    resolver.openOutputStream(uri)?.use {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                    } != null
                }
            } else {
                // Before Android 10 there is no relative path on MediaStore, so the file goes
                // straight into the public Pictures folder and is handed to the scanner, which is
                // what makes it show up in a gallery.
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                    "Gramophone"
                ).apply { mkdirs() }
                val file = File(dir, name)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                MediaScannerConnection.scanFile(
                    requireContext(), arrayOf(file.absolutePath), arrayOf("image/png"), null
                )
                true
            }
        } catch (e: Exception) {
            Log.e("ListeningStats", "the recap image could not be saved", e)
            false
        }
        Toast.makeText(
            requireContext(),
            if (ok) R.string.stats_recap_saved else R.string.stats_recap_save_failed,
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * "3 h 12 min", "12 min", or "41 s" for the first minute, so the big number never reads as a
     * flat zero when he has just played something.
     */
    private fun formatDuration(millis: Long): String {
        val minutes = millis / 60_000
        val hoursPart = minutes / 60
        val minutesPart = minutes % 60
        return when {
            hoursPart > 0 -> getString(R.string.stats_hours_minutes, hoursPart, minutesPart)
            minutesPart > 0 -> getString(R.string.stats_minutes, minutesPart)
            else -> getString(R.string.stats_seconds, millis / 1000)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
