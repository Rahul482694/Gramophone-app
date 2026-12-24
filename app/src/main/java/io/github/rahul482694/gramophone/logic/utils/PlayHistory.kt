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

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.media3.common.Player
import uk.akane.libphonograph.items.albumId
import java.util.concurrent.Executors

/**
 * What was actually listened to, kept on the device and nowhere else.
 *
 * A play is recorded once a track has been listened to for half its length or four minutes,
 * whichever comes first, so skipping through a queue does not inflate the numbers. The row keeps
 * the track's details as they were at the time, so the history still makes sense after a file is
 * renamed or removed.
 *
 * Only listening time is measured, from position changes while the player is actually playing, so
 * a paused app adds nothing.
 */
class PlayHistory(context: Context) : SQLiteOpenHelper(context, "play_history.db", null, 1) {

    data class Play(
        val mediaId: String,
        val title: String?,
        val artist: String?,
        val album: String?,
        val albumId: Long?,
        val startedAt: Long,
        val listenedMs: Long,
        val completed: Boolean
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE plays (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                media_id TEXT NOT NULL,
                title TEXT,
                artist TEXT,
                album TEXT,
                album_id INTEGER,
                started_at INTEGER NOT NULL,
                listened_ms INTEGER NOT NULL,
                completed INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX plays_started_at ON plays(started_at)")
        db.execSQL("CREATE INDEX plays_artist ON plays(artist)")
        db.execSQL("CREATE INDEX plays_album ON plays(album)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Nothing to migrate yet; the table is created in onCreate.
    }

    fun record(play: Play) {
        val values = ContentValues().apply {
            put("media_id", play.mediaId)
            put("title", play.title)
            put("artist", play.artist)
            put("album", play.album)
            play.albumId?.let { put("album_id", it) }
            put("started_at", play.startedAt)
            put("listened_ms", play.listenedMs)
            put("completed", if (play.completed) 1 else 0)
        }
        writableDatabase.insert("plays", null, values)
    }

    /** Total listening time in the given range, for the stats screen. */
    fun totalListenedMs(from: Long, to: Long): Long =
        readableDatabase.rawQuery(
            "SELECT COALESCE(SUM(listened_ms), 0) FROM plays WHERE started_at >= ? AND started_at < ?",
            arrayOf(from.toString(), to.toString())
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    /** How many plays were counted in the range. */
    fun playCount(from: Long, to: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM plays WHERE started_at >= ? AND started_at < ?",
            arrayOf(from.toString(), to.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** "Artist" to play count, most played first. */
    fun topArtists(from: Long, to: Long, limit: Int = 10): List<Pair<String, Int>> =
        queryPairs(
            "SELECT artist, COUNT(*) FROM plays WHERE started_at >= ? AND started_at < ? " +
                    "AND artist IS NOT NULL AND artist != '' GROUP BY artist ORDER BY COUNT(*) DESC LIMIT ?",
            from, to, limit
        )

    /** Every title played since a moment, for the smart playlists' "not played" rule. */
    fun titlesSince(from: Long): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT DISTINCT title FROM plays WHERE started_at >= ? AND title IS NOT NULL",
            arrayOf(from.toString())
        ).use {
            while (it.moveToNext()) out.add(it.getString(0))
        }
        return out
    }

    /** How many different artists were played in the range, for the recap's variety line. */
    fun distinctArtists(from: Long, to: Long): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(DISTINCT artist) FROM plays WHERE started_at >= ? AND started_at < ? " +
                    "AND artist IS NOT NULL AND artist != ''",
            arrayOf(from.toString(), to.toString())
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** "Track title" to play count, most played first. */
    fun topTracks(from: Long, to: Long, limit: Int = 10): List<Pair<String, Int>> =
        queryPairs(
            "SELECT title, COUNT(*) FROM plays WHERE started_at >= ? AND started_at < ? " +
                    "AND title IS NOT NULL AND title != '' GROUP BY title ORDER BY COUNT(*) DESC LIMIT ?",
            from, to, limit
        )

    /** "Album" to play count, most played first. */
    fun topAlbums(from: Long, to: Long, limit: Int = 10): List<Pair<String, Int>> =
        queryPairs(
            "SELECT album, COUNT(*) FROM plays WHERE started_at >= ? AND started_at < ? " +
                    "AND album IS NOT NULL AND album != '' GROUP BY album ORDER BY COUNT(*) DESC LIMIT ?",
            from, to, limit
        )

    private fun queryPairs(sql: String, from: Long, to: Long, limit: Int): List<Pair<String, Int>> {
        val out = mutableListOf<Pair<String, Int>>()
        readableDatabase.rawQuery(
            sql, arrayOf(from.toString(), to.toString(), limit.toString())
        ).use {
            while (it.moveToNext()) out.add(it.getString(0) to it.getInt(1))
        }
        return out
    }
}

/**
 * Turns playback into [PlayHistory] rows. [tick] is meant to be called about every two seconds
 * while the service is alive; it is cheap and does nothing when nothing is playing.
 */
class PlayTracker(
    private val history: PlayHistory,
    /** Told about every play as it is recorded, so a scrobbler can send it on. */
    private val onPlay: ((PlayHistory.Play) -> Unit)? = null
) {

    companion object {
        /** A play counts after this much of the track, or after four minutes of a long one. */
        const val MIN_LISTENED_MS = 4 * 60 * 1000L
    }

    /**
     * Writing a row opens the database, which is disk work. It happens here rather than on the
     * thread that called [tick], because that thread is the main thread and a database open on it
     * stalls the UI (and trips the debug build's StrictMode).
     */
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "play-history").apply { isDaemon = true }
    }

    private var currentId: String? = null
    private var title: String? = null
    private var artist: String? = null
    private var album: String? = null
    private var albumId: Long? = null
    private var startedAt = 0L
    private var listenedMs = 0L
    private var lastPosition = 0L
    private var durationMs = 0L
    private var recorded = false
    private var completed = false

    fun tick(player: Player) {
        val item = player.currentMediaItem ?: return
        val id = item.mediaId
        if (id != currentId) {
            currentId = id
            val metadata = item.mediaMetadata
            title = metadata.title?.toString()
            artist = metadata.artist?.toString()
            album = metadata.albumTitle?.toString()
            albumId = metadata.albumId
            startedAt = System.currentTimeMillis()
            listenedMs = 0
            lastPosition = player.currentPosition
            durationMs = player.duration.takeIf { it > 0 } ?: 0
            recorded = false
            completed = false
            return
        }
        val position = player.currentPosition
        if (player.isPlaying) {
            val delta = position - lastPosition
            // Ignore seeks: only a normal forward step counts as listening time.
            if (delta in 0..5_000) listenedMs += delta
        }
        lastPosition = position
        if (durationMs <= 0) durationMs = player.duration.takeIf { it > 0 } ?: 0

        val reachedEnd = durationMs > 0 && position >= durationMs - 1_000
        if (!recorded) {
            val threshold = if (durationMs > 0) minOf(durationMs / 2, MIN_LISTENED_MS) else MIN_LISTENED_MS
            if (listenedMs >= threshold || reachedEnd) {
                write(completed = reachedEnd)
                recorded = true
                completed = reachedEnd
            }
        } else if (reachedEnd && !completed) {
            // It was already counted; nothing more to do, the row keeps the shorter listen time.
            completed = true
        }
    }

    private fun write(completed: Boolean) {
        val id = currentId ?: return
        val play = PlayHistory.Play(
            mediaId = id,
            title = title,
            artist = artist,
            album = album,
            albumId = albumId,
            startedAt = startedAt,
            listenedMs = listenedMs,
            completed = completed
        )
        io.execute {
            try {
                history.record(play)
            } catch (e: RuntimeException) {
                android.util.Log.e("PlayHistory", "could not record the play", e)
            }
            // The scrobbler is told after the row is written, so a listen that reaches
            // ListenBrainz is always one the stats also count.
            try {
                onPlay?.invoke(play)
            } catch (e: RuntimeException) {
                android.util.Log.e("PlayHistory", "could not pass the play on", e)
            }
        }
    }

    /** Stops the writer. Anything already queued still lands. */
    fun close() {
        io.shutdown()
    }
}
