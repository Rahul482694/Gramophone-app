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

import kotlin.math.roundToLong

/**
 * The tempo of a track and where its beats fall, as detected by [BeatDetector].
 *
 * [firstBeatMs] is the first beat at or after the start of the track. Beats repeat every
 * [beatIntervalMs], so any beat can be computed from it. That is all beat mixing needs: a grid to
 * line the incoming track up with the outgoing one.
 */
data class BeatGrid(
    val bpm: Double,
    val firstBeatMs: Long,
    val confidence: Double
) {
    companion object {
        /**
         * Onset energy that has to land on the beats before the grid is trusted. Measured: white
         * noise lands 0.03, real music 0.06-0.11, clean click tracks 0.23-0.59.
         */
        const val MIN_CONFIDENCE = 0.055
    }

    val beatIntervalMs: Double
        get() = 60000.0 / bpm

    /** The beat closest to [positionMs]. */
    fun beatNear(positionMs: Long): Long {
        val interval = beatIntervalMs
        if (interval <= 0.0) return positionMs
        val beats = ((positionMs - firstBeatMs) / interval).roundToLong()
        return (firstBeatMs + beats * interval).roundToLong()
    }

    /**
     * Whether the grid is trustworthy enough to mix with. A wrong grid sounds worse than no
     * mixing at all, so this is deliberately strict; the caller is expected to let the listener
     * nudge the grid by hand when this says no.
     */
    fun isUsable(): Boolean =
        confidence >= MIN_CONFIDENCE && bpm >= 40.0 && bpm <= 220.0 && beatIntervalMs > 0.0

    override fun toString(): String =
        "BeatGrid(bpm=${"%.2f".format(bpm)}, firstBeatMs=$firstBeatMs, confidence=${"%.2f".format(confidence)})"
}
