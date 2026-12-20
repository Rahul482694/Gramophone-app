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
import android.os.Build
import android.provider.MediaStore
import java.text.Normalizer
import java.util.Locale

/** One file of a song that exists more than once. */
data class DuplicateFile(
    val id: Long,
    val path: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val bitrate: Int
)

/** Every file of the same song, biggest first, so the best copy is the one listed first. */
data class DuplicateGroup(
    val title: String,
    val artist: String,
    val album: String?,
    val files: List<DuplicateFile>
) {
    /** True when two of the files look like the very same recording, not just the same song. */
    val identical: Boolean
        get() = files.size != files.distinctBy { it.sizeBytes to it.durationMs }.size

    /** What deleting every copy but the first would give back. */
    val wastedBytes: Long
        get() = files.drop(1).sumOf { it.sizeBytes }
}

/**
 * Finds the songs that are in the library more than once.
 *
 * Two files are the same song when their title and artist match after a light normalisation:
 * case, accents, punctuation and a trailing "(Remastered 2011)" style note are ignored, because
 * that is exactly how a second copy of the same recording usually arrives. Files are only read
 * here; nothing is deleted by this class, and the screen that shows the result does not delete
 * anything either.
 */
object Duplicates {

    fun find(context: Context): List<DuplicateGroup> {
        val buckets = LinkedHashMap<String, MutableList<DuplicateFile>>()
        val labels = HashMap<String, Triple<String, String, String?>>()

        // The projection is built for the Android version it runs on. BITRATE only exists in
        // MediaStore from Android 11 (API 30); asking an older phone for it is not a missing value
        // but an invalid column, and the whole query throws - which is how this screen took the app
        // down on an Android 10 phone. Anything below 30 simply has no bitrate to show.
        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.BITRATE)
            }
        }.toTypedArray()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            projection,
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            null,
            null
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
            // -1 below Android 11, where the column was not asked for; the file simply has no
            // bitrate there.
            val bitrateCol = cursor.getColumnIndex(MediaStore.Audio.Media.BITRATE)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (cursor.moveToNext()) {
                val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: continue
                val artist = cursor.getString(artistCol) ?: ""
                val key = key(title, artist)
                buckets.getOrPut(key) { mutableListOf() }.add(
                    DuplicateFile(
                        id = cursor.getLong(idCol),
                        path = cursor.getString(dataCol) ?: "",
                        sizeBytes = cursor.getLong(sizeCol),
                        durationMs = cursor.getLong(durationCol),
                        bitrate = if (bitrateCol >= 0) cursor.getInt(bitrateCol) else 0
                    )
                )
                if (key !in labels) {
                    labels[key] = Triple(title, artist, cursor.getString(albumCol))
                }
            }
        }

        return buckets
            .filterValues { it.size >= 2 }
            .map { (key, files) ->
                val label = labels[key] ?: Triple("", "", null)
                DuplicateGroup(
                    title = label.first,
                    artist = label.second,
                    album = label.third,
                    files = files.sortedWith(
                        compareByDescending<DuplicateFile> { it.sizeBytes }
                            .thenByDescending { it.durationMs }
                    )
                )
            }
            .sortedWith(compareByDescending<DuplicateGroup> { it.wastedBytes })
    }

    /** Title and artist, reduced to what makes two files the same song. */
    fun key(title: String, artist: String): String = normalise(title) + "\u0000" + normalise(artist)

    private fun normalise(value: String): String {
        var text = value.lowercase(Locale.ROOT).trim()
        // A bracketed tail is nearly always a reissue note, not a different recording.
        text = text.replace(Regex("\\([^()]*\\)\\s*$"), "")
        text = text.replace(Regex("\\[[^\\[\\]]*]\\s*$"), "")
        text = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        text = text.replace(Regex("[^a-z0-9 ]"), " ")
        return text.replace(Regex("\\s+"), " ").trim()
    }
}
