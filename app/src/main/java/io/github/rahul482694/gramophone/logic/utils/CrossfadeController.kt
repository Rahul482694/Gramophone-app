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
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.exoplayer.ExoPlayer

/**
 * Drives a crossfade between two ExoPlayers.
 *
 * [primary] is the player the MediaSession is attached to and keeps the queue; [createSecondary]
 * builds a second, independent player that plays the tail of the song that is ending.
 *
 * The secondary player is kept loaded with the current song but silent and paused, so when the
 * fade begins it can start the tail immediately instead of waiting for a prepare. At the fade
 * point the primary seeks to the next song and both volumes are ramped by [CrossfadeEngine] over
 * the configured fade length.
 */
class CrossfadeController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val primary: ExoPlayer,
    private val createSecondary: () -> ExoPlayer
) {
    companion object {
        const val KEY_ENABLED = "crossfade_enabled"
        const val KEY_DURATION = "crossfade_duration"
        const val KEY_BEAT_MIXING = "beat_mixing_enabled"
        const val DEFAULT_DURATION_SECONDS = 6

        private const val TICK_MS = 50L
        /** How long to let the new song start before measuring how late it was. */
        private const val START_SETTLE_MS = 150L
        private const val START_GIVE_UP_MS = 1_500L
        private const val MIN_START_CORRECTION_MS = 20L
        private const val MAX_START_CORRECTION_MS = 400L
        private const val TAG = "Crossfade"
    }

    private val engine = CrossfadeEngine()
    private val handler = Handler(Looper.getMainLooper())

    private var secondary: ExoPlayer? = null
    private var mirroredItem: MediaItem? = null
    private var running = false
    private var enabled = false
    private var fadeMs = DEFAULT_DURATION_SECONDS * 1000L
    private var beatMixing = false
    private var switchAtMs = 0L
    private var pendingSkipMs = 0L
    private var correctingStart = false

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                tick()
            } catch (e: RuntimeException) {
                Log.e(TAG, "crossfade tick failed", e)
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                startTicker()
            } else {
                stopTicker()
                if (engine.isFading) cancelFade()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!engine.isFading) mirrorCurrentItem()
        }
    }

    fun start() {
        reloadPrefs()
        primary.addListener(listener)
        if (primary.playWhenReady) startTicker()
        mirrorCurrentItem()
    }

    fun stop() {
        stopTicker()
        primary.removeListener(listener)
        engine.reset()
        secondary?.let {
            it.pause()
            it.setVolume(1f)
        }
        releaseSecondary()
    }

    fun reloadPrefs() {
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        fadeMs = prefs.getInt(KEY_DURATION, DEFAULT_DURATION_SECONDS)
            .coerceIn(1, 30) * 1000L
        beatMixing = prefs.getBoolean(KEY_BEAT_MIXING, false)
        if (!enabled) {
            stopTicker()
            if (engine.isFading) cancelFade()
        } else if (primary.playWhenReady) {
            startTicker()
            mirrorCurrentItem()
        }
    }

    private fun tick() {
        if (!enabled) return
        if (engine.isFading && !primary.playWhenReady) {
            cancelFade()
            return
        }
        if (!engine.isFading && !primary.isPlaying) return
        val action = engine.tick(
            nowMs = SystemClock.elapsedRealtime(),
            positionMs = primary.currentPosition,
            durationMs = primary.duration,
            // With repeat-one the "next" item is the same song, which must not be crossfaded
            // into itself.
            hasNext = primary.hasNextMediaItem() && primary.repeatMode != Player.REPEAT_MODE_ONE,
            isPlaying = primary.isPlaying,
            enabled = enabled,
            configuredFadeMs = fadeMs
        )
        if (correctingStart) applyStartCorrection()
        when (action) {
            is CrossfadeEngine.Action.Start -> beginFade(action.fadeMs)
            is CrossfadeEngine.Action.Ramp -> {
                // The primary player carries the song that is starting and the secondary the one
                // that is ending, so the engine's two gains go the other way round from its names:
                // the ending song fades out on the secondary while the starting one fades in on the
                // primary.
                primary.setVolume(action.secondaryGain)
                secondary?.setVolume(action.primaryGain)
            }

            CrossfadeEngine.Action.Finish -> endFade()
            CrossfadeEngine.Action.None -> Unit
        }
    }

    private fun beginFade(fadeLengthMs: Long) {
        val p = secondaryPlayer()
        if (p == null) {
            // The second player is still being built. Let the song change on its own rather than
            // hold the transition; the next handover gets the fade.
            engine.reset()
            return
        }
        if (p.mediaItemCount == 0) {
            engine.reset()
            return
        }
        val position = primary.currentPosition
        // The ending song carries on at full on the secondary player, which is the one that fades
        // out; the primary goes to the song that is starting and comes up from silence.
        p.setVolume(1f)
        p.seekTo(position)
        p.play()
        primary.setVolume(0f)

        // Beat mixing, when both tracks have a beat grid: the fade becomes a whole number of beats
        // of the song that is ending, and the incoming song starts at the offset that puts its own
        // beats on that grid, so the two run beat on beat instead of drifting past each other.
        var usedFadeMs = fadeLengthMs
        var incomingSkipMs = 0L
        if (beatMixing) {
            val outgoing = primary.currentMediaItem?.localConfiguration?.uri?.let { TempoProbe.cached(it) }
            val incoming = nextItem()?.localConfiguration?.uri?.let { TempoProbe.cached(it) }
            if (outgoing != null && incoming != null && outgoing.isUsable() && incoming.isUsable()) {
                val beats = Math.round(fadeLengthMs / outgoing.beatIntervalMs).toInt().coerceIn(2, 16)
                usedFadeMs = Math.round(beats * outgoing.beatIntervalMs)
                engine.overrideFadeLength(usedFadeMs)
                // Where the ending song's beat line is at this moment, and where the incoming
                // song's first beat sits inside its own: starting it that far in puts its beats on
                // the same line, so the two run beat on beat.
                incomingSkipMs = engine.beatMixSkipMs(
                    positionMs = position,
                    outgoingFirstBeatMs = outgoing.firstBeatMs,
                    incomingFirstBeatMs = incoming.firstBeatMs,
                    intervalMs = outgoing.beatIntervalMs
                )
                Log.i(
                    TAG,
                    "beat mix: ${outgoing.bpm} into ${incoming.bpm} BPM, $beats beats " +
                            "(${usedFadeMs} ms), incoming starts ${incomingSkipMs} ms in " +
                            "(ending song ${position - outgoing.beatNear(position)} ms past its beat, " +
                            "incoming first beat at ${incoming.firstBeatMs} ms)"
                )
            }
        }

        switchAtMs = SystemClock.elapsedRealtime()
        pendingSkipMs = incomingSkipMs
        correctingStart = beatMixing
        if (primary.hasNextMediaItem() && primary.repeatMode != Player.REPEAT_MODE_ONE) {
            primary.seekToNextMediaItem()
            if (incomingSkipMs > 0) primary.seekTo(incomingSkipMs)
        }
        if (!primary.playWhenReady) primary.play()
        Log.i(TAG, "crossfade started at $position ms, ${usedFadeMs} ms long")
    }

    /**
     * Puts the incoming song where the beat grid says it should be, measured rather than assumed.
     *
     * The player reports a seek as done before the new song's audio reaches the speaker: the sink
     * still holds what was already queued for the old one, so the new song starts up to a beat
     * late, and every beat of it lands that much off the ending song's grid. Once it is really
     * running, the wall clock since the seek and the position it has covered since then say how
     * late it was; the one correction moves it back onto the grid.
     */
    private fun applyStartCorrection() {
        if (!engine.isFading) {
            correctingStart = false
            return
        }
        val elapsed = SystemClock.elapsedRealtime() - switchAtMs
        if (elapsed < START_SETTLE_MS) return
        if (elapsed > START_GIVE_UP_MS) {
            correctingStart = false
            return
        }
        val position = primary.currentPosition
        if (position < pendingSkipMs) return
        val late = (elapsed - (position - pendingSkipMs)).coerceIn(0L, MAX_START_CORRECTION_MS)
        correctingStart = false
        if (late < MIN_START_CORRECTION_MS) return
        primary.seekTo(pendingSkipMs + late)
        Log.i(TAG, "beat mix: the new song started $late ms late, moved that far in to land on the beat")
    }

    private fun endFade() {
        secondary?.let {
            it.pause()
            it.setVolume(0f)
        }
        primary.setVolume(1f)
        mirroredItem = null
        mirrorCurrentItem()
        Log.i(TAG, "crossfade finished")
    }

    private fun cancelFade() {
        engine.reset()
        correctingStart = false
        secondary?.let {
            it.pause()
            it.setVolume(0f)
        }
        primary.setVolume(1f)
        mirroredItem = null
        mirrorCurrentItem()
    }

    /** The item after the one playing, or null at the end of the queue. */
    private fun nextItem(): MediaItem? {
        val index = primary.nextMediaItemIndex
        if (index == androidx.media3.common.C.INDEX_UNSET) return null
        if (index < 0 || index >= primary.mediaItemCount) return null
        return primary.getMediaItemAt(index)
    }

    /** Keeps the silent secondary player ready on the song the primary is playing. */
    private fun mirrorCurrentItem() {
        if (!enabled) return
        val item = primary.currentMediaItem ?: return
        if (mirroredItem == item) return
        val p = secondaryPlayer() ?: return
        p.setMediaItem(item)
        p.setVolume(0f)
        p.prepare()
        mirroredItem = item
        // Read the tempos while the song plays, so the transition has them when it needs them.
        if (beatMixing) {
            item.localConfiguration?.uri?.let { TempoProbe.prefetch(context, it) }
            nextItem()?.localConfiguration?.uri?.let { TempoProbe.prefetch(context, it) }
        }
    }

    /**
     * The second player, built on first use.
     *
     * It has to be built on the thread that calls it, because an ExoPlayer only accepts calls from
     * the looper it was created on. Every call here comes from the main thread (the ticker and the
     * player listeners), so it is built here too; its playback thread is the service's existing
     * one, so the audio work still happens off the main thread.
     */
    private fun secondaryPlayer(): ExoPlayer? {
        secondary?.let { return it }
        val built = try {
            createSecondary()
        } catch (e: RuntimeException) {
            Log.e(TAG, "could not build the fade player", e)
            return null
        }
        secondary = built
        return built
    }

    private fun releaseSecondary() {
        secondary?.release()
        secondary = null
        mirroredItem = null
    }

    private fun startTicker() {
        if (running) return
        running = true
        handler.post(ticker)
    }

    private fun stopTicker() {
        running = false
        handler.removeCallbacks(ticker)
    }
}
