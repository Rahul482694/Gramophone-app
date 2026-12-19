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
import android.provider.MediaStore
import androidx.core.net.toUri
import uk.akane.libphonograph.manipulator.ItemManipulator
import uk.akane.libphonograph.manipulator.PlaylistSerializer
import java.io.File

/** One song a smart playlist picked. */
data class SmartTrack(
    val id: Long,
    val title: String,
    val artist: String,
    val path: String,
    val durationMs: Long,
    val addedAt: Long
)

/** A playlist worked out from the library and the listening history, not typed by hand. */
data class SmartPlaylist(
    val id: String,
    val name: String,
    val description: String,
    val tracks: List<SmartTrack>
)

/**
 * The playlists the app works out for itself.
 *
 * Three rules, each answering a question he would otherwise answer by scrolling: what has been on
 * repeat lately, what has not been touched in months, and what arrived most recently. The rules only
 * read the library and the listening history. Saving one writes an ordinary playlist file beside the
 * others, so it appears in Playlists like any other and can be edited, shared or deleted with the
 * app's own tools.
 */
object SmartPlaylists {

    private const val LIMIT = 50

    fun build(context: Context, history: PlayHistory): List<SmartPlaylist> {
        val songs = librarySongs(context)
        val now = System.currentTimeMillis()
        val monthAgo = now - 30L * 24 * 60 * 60 * 1000
        val quarterAgo = now - 90L * 24 * 60 * 60 * 1000

        // One file per song: the first one MediaStore hands back for that title and artist.
        val byKey = LinkedHashMap<String, SmartTrack>()
        songs.forEach { song -> byKey.putIfAbsent(Duplicates.key(song.title, song.artist), song) }

        val mostPlayed = history.topTracks(monthAgo, now + 1, LIMIT).mapNotNull { (title, _) ->
            val wanted = normalise(title)
            byKey.entries.firstOrNull { it.key.substringBefore('\u0000') == wanted }?.value
        }.distinctBy { it.id }

        val playedTitles = history.titlesSince(quarterAgo).map { normalise(it) }.toSet()
        val forgotten = songs
            .filter { normalise(it.title) !in playedTitles }
            .sortedByDescending { it.addedAt }
            .distinctBy { Duplicates.key(it.title, it.artist) }
            .take(LIMIT)

        val recent = songs
            .sortedByDescending { it.addedAt }
            .distinctBy { Duplicates.key(it.title, it.artist) }
            .take(LIMIT)

        return listOf(
            SmartPlaylist(
                id = "repeat",
                name = "On repeat this month",
                description = "The songs played most in the last 30 days.",
                tracks = mostPlayed
            ),
            SmartPlaylist(
                id = "forgotten",
                name = "Not played in three months",
                description = "Songs in the library with no play since three months ago.",
                tracks = forgotten
            ),
            SmartPlaylist(
                id = "recent",
                name = "Recently added",
                description = "The newest files in the library, newest first.",
                tracks = recent
            )
        )
    }

    /**
     * Writes a smart playlist as a real playlist file. Saving the same one again refreshes it, so
     * pressing save twice does not leave "On repeat this month (1)" behind.
     */
    fun save(context: Context, playlist: SmartPlaylist): String {
        val file = ItemManipulator.getDefaultPlaylistFile(playlist.name)
        val uri = if (file.exists()) {
            playlistUriFor(context, playlist.name) ?: ItemManipulator.createPlaylist(context, file)
        } else {
            ItemManipulator.createPlaylist(context, file)
        }
        val entries = playlist.tracks.map { track ->
            PlaylistSerializer.Entry.ofM3u(
                listOf(File(track.path).toURI().toString().toUri()),
                track.durationMs / 1000,
                null,
                track.title,
                null
            )
        }
        ItemManipulator.setPlaylistContent(
            context,
            uri,
            PlaylistSerializer.Playlist(
                entries = entries,
                title = playlist.name,
                generator = "Gramophone"
            ),
            needToFinishCreate = false
        )
        return playlist.name
    }

    private fun playlistUriFor(context: Context, name: String): android.net.Uri? {
        context.contentResolver.query(
            MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Playlists._ID, MediaStore.Audio.Playlists.NAME),
            "${MediaStore.Audio.Playlists.NAME} = ?",
            arrayOf(name),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return android.content.ContentUris.withAppendedId(
                    MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI,
                    cursor.getLong(0)
                )
            }
        }
        return null
    }

    private fun normalise(title: String): String =
        Duplicates.key(title, "").substringBefore('\u0000')

    private fun librarySongs(context: Context): List<SmartTrack> {
        val out = mutableListOf<SmartTrack>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATA
        )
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
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val addedCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val dataCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
            while (cursor.moveToNext()) {
                val path = cursor.getString(dataCol)?.takeIf { it.isNotBlank() } ?: continue
                val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: continue
                out.add(
                    SmartTrack(
                        id = cursor.getLong(idCol),
                        title = title,
                        artist = cursor.getString(artistCol) ?: "",
                        path = path,
                        durationMs = cursor.getLong(durationCol),
                        addedAt = cursor.getLong(addedCol) * 1000
                    )
                )
            }
        }
        return out
    }
}
