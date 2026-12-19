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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Decides when a crossfade starts, how far along it is and how loud each of the two players should
 * be at that moment.
 *
 * The fade itself is done by two players: the primary one keeps playing the song that is ending
 * (it is the one the MediaSession is attached to) and a secondary one starts the next song. Both
 * are audible at the same time for the whole fade, the primary ramping down while the secondary
 * ramps up, so this is a real overlap and not a fade to silence followed by a fade in.
 *
 * The gains are equal power (sin/cos), not linear: a linear ramp dips in perceived loudness in the
 * middle of the fade, the equal power curve keeps the summed power constant, which is what makes a
 * crossfade sound smooth.
 *
 * This class deliberately contains no Android API, so the timing and the ramp can be unit tested
 * on the JVM (see CrossfadeEngineTest).
 */
class CrossfadeEngine {

    companion object {
        /** Below this a fade is not worth doing, so very short songs are not crossfaded at all. */
        const val MIN_FADE_MS = 500L
    }

    sealed class Action {
        /** Start the secondary player; the fade will last [fadeMs]. */
        data class Start(val fadeMs: Long) : Action()

        /** Set the two player volumes for this moment of the fade. */
        data class Ramp(val primaryGain: Float, val secondaryGain: Float) : Action()

        /** The fade is over: stop the secondary and restore the primary's volume. */
        object Finish : Action()

        object None : Action()
    }

    var isFading: Boolean = false
        private set

    private var fadeStartedAtMs = 0L
    private var fadeLengthMs = 0L

    /**
     * The fade length actually used for a song. It is capped at half the song so a song shorter
     * than the configured fade still plays on its own for a while before the fade begins.
     */
    fun fadeLengthFor(configuredFadeMs: Long, durationMs: Long): Long {
        if (durationMs <= 0 || configuredFadeMs <= 0) return 0
        return minOf(configuredFadeMs, durationMs / 2)
    }

    fun shouldStart(
        positionMs: Long,
        durationMs: Long,
        hasNext: Boolean,
        isPlaying: Boolean,
        enabled: Boolean,
        configuredFadeMs: Long
    ): Boolean {
        if (!enabled || !hasNext || !isPlaying) return false
        if (durationMs <= 0 || positionMs < 0) return false
        val fade = fadeLengthFor(configuredFadeMs, durationMs)
        if (fade < MIN_FADE_MS) return false
        return positionMs >= durationMs - fade && positionMs < durationMs
    }

    /**
     * Call this regularly (the controller does it every 50 ms) with the current state of the
     * primary player. Returns what the caller should do next.
     */
    fun tick(
        nowMs: Long,
        positionMs: Long,
        durationMs: Long,
        hasNext: Boolean,
        isPlaying: Boolean,
        enabled: Boolean,
        configuredFadeMs: Long
    ): Action {
        if (isFading) {
            val elapsed = nowMs - fadeStartedAtMs
            if (elapsed >= fadeLengthMs) {
                reset()
                return Action.Finish
            }
            val progress = (elapsed.toDouble() / fadeLengthMs.toDouble()).coerceIn(0.0, 1.0)
            return Action.Ramp(
                primaryGain = primaryGainAt(progress),
                secondaryGain = secondaryGainAt(progress)
            )
        }
        if (shouldStart(positionMs, durationMs, hasNext, isPlaying, enabled, configuredFadeMs)) {
            fadeLengthMs = fadeLengthFor(configuredFadeMs, durationMs)
            fadeStartedAtMs = nowMs
            isFading = true
            return Action.Start(fadeLengthMs)
        }
        return Action.None
    }

    /**
     * Changes the length of the fade that is already running, which is how a transition becomes a
     * whole number of bars once the two tempos are known.
     */
    fun overrideFadeLength(lengthMs: Long) {
        if (!isFading) return
        fadeLengthMs = lengthMs.coerceAtLeast(MIN_FADE_MS)
    }

    /**
     * How far into the incoming song to start so its beats land on the beats the ending song has
     * left. That is what makes a transition sound mixed rather than stitched: both songs are on one
     * beat line, so the handover does not drift.
     *
     * [positionMs] is where the ending song is at the moment the fade begins, and its beats are at
     * [outgoingFirstBeatMs] plus whole [intervalMs]. The incoming song's beats are at
     * [incomingFirstBeatMs] plus whole intervals from the start of its own file. Starting it that
     * far in moves its next beat onto the ending song's line.
     *
     * The answer is always in [0, intervalMs): a beat is never skipped backwards, only waited for.
     * Returns 0 when there is no interval to work with, which leaves the song starting where it is.
     */
    fun beatMixSkipMs(
        positionMs: Long,
        outgoingFirstBeatMs: Long,
        incomingFirstBeatMs: Long,
        intervalMs: Double
    ): Long {
        if (intervalMs <= 0.0) return 0L
        // How long since the ending song's last beat, and where the incoming song's first beat
        // sits inside its own beat: together they say how far into the incoming song its next beat
        // lands on the ending song's line.
        val sinceOutgoingBeat = (((positionMs - outgoingFirstBeatMs) % intervalMs) + intervalMs) % intervalMs
        val incomingBeatOffset = ((incomingFirstBeatMs % intervalMs) + intervalMs) % intervalMs
        val skip = (sinceOutgoingBeat + incomingBeatOffset) % intervalMs
        val rounded = Math.round(skip)
        // Rounding can reach a whole interval, which is the same as starting at the top of the song.
        return if (rounded >= intervalMs) 0L else rounded
    }

    fun reset() {
        isFading = false
        fadeStartedAtMs = 0L
        fadeLengthMs = 0L
    }

    /** Gain of the song that is ending, at [progress] (0 = fade start, 1 = fade end). */
    fun primaryGainAt(progress: Double): Float =
        cos(progress.coerceIn(0.0, 1.0) * PI / 2.0).toFloat()

    /** Gain of the song that is starting, at [progress] (0 = fade start, 1 = fade end). */
    fun secondaryGainAt(progress: Double): Float =
        sin(progress.coerceIn(0.0, 1.0) * PI / 2.0).toFloat()
}
