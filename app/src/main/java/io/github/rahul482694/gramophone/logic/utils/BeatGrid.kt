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

/**
 * The beat of one track: how fast it goes and where its beats fall.
 *
 * [bpm] is the tempo found from the audio, [firstBeatMs] the time of the first beat the detector is
 * sure of, and [confidence] how strongly the audio agreed with that tempo (0..1). A track the
 * detector cannot read has a null grid, and the player then does exactly what it did before: the
 * ordinary time-based crossfade.
 */
data class BeatGrid(
    val bpm: Double,
    val firstBeatMs: Long,
    val confidence: Double
) {
    val beatMs: Double get() = 60_000.0 / bpm

    /** The beat nearest to [timeMs]. */
    fun beatNear(timeMs: Long): Long {
        val offset = timeMs - firstBeatMs
        val beats = Math.round(offset / beatMs)
        return firstBeatMs + Math.round(beats * beatMs)
    }

    /**
     * Where in the incoming track to start so that its beats land on the outgoing track's beats.
     *
     * [incomingFirstBeatMs] is the incoming track's own first beat. Starting the incoming track
     * [skipMs] into itself moves that beat to the transition, so the skip is what makes the two
     * grids line up rather than merely overlap.
     */
    fun alignmentSkipMs(incomingFirstBeatMs: Long, toleranceMs: Long = 40): Long {
        if (incomingFirstBeatMs <= toleranceMs) return 0
        // Move the incoming track's first beat back onto the nearest whole beat of this grid, so the
        // two keep the same phase for the whole overlap.
        val phase = ((incomingFirstBeatMs % beatMs) + beatMs) % beatMs
        val skip = if (phase <= beatMs / 2) phase else phase - beatMs
        return Math.round(skip).coerceAtLeast(0L)
    }

    companion object {
        /** Below this the audio did not agree on a tempo, and no beat mixing is attempted. */
        const val MIN_CONFIDENCE = 0.35

        /** Tempos outside this range are not music as far as this player is concerned. */
        const val MIN_BPM = 60.0
        const val MAX_BPM = 190.0
    }
}

/**
 * Finds the tempo and the beat positions in a stretch of audio.
 *
 * The method is the plain one, chosen because its result can be checked: the signal is cut into
 * short frames, each frame's energy is compared with the one before it to get an onset strength,
 * and that onset train is correlated with itself at every lag that a plausible tempo allows. The
 * lag with the strongest agreement is the beat period; how much stronger it is than the average lag
 * is the confidence. The first beat is then the strongest onset within one beat of the start.
 *
 * It works on mono samples and knows nothing about Android, so the unit tests can feed it clicks at
 * a known tempo and check both numbers.
 */
object TempoDetector {

    private const val FRAME_MS = 10.0
    private const val MIN_WINDOW_MS = 3_000

    /**
     * [samples] must be mono, in the range -1..1, at [sampleRate]. Returns null when the audio is
     * too short, silent, or has no clear pulse.
     */
    fun detect(samples: FloatArray, sampleRate: Int): BeatGrid? {
        if (sampleRate <= 0) return null
        val durationMs = samples.size * 1000.0 / sampleRate
        if (durationMs < MIN_WINDOW_MS) return null

        val frameSize = (sampleRate * FRAME_MS / 1000.0).toInt().coerceAtLeast(1)
        val frames = samples.size / frameSize
        if (frames < 32) return null

        // Onset strength: how much louder this frame is than the one before it.
        val energy = DoubleArray(frames)
        for (frame in 0 until frames) {
            var sum = 0.0
            val start = frame * frameSize
            for (i in 0 until frameSize) {
                val value = samples[start + i].toDouble()
                sum += value * value
            }
            energy[frame] = kotlin.math.sqrt(sum / frameSize)
        }
        val onset = DoubleArray(frames)
        for (frame in 1 until frames) {
            onset[frame] = (energy[frame] - energy[frame - 1]).coerceAtLeast(0.0)
        }
        val onsetMean = onset.average()
        if (onsetMean <= 1e-6) return null
        for (frame in onset.indices) onset[frame] -= onsetMean

        // The onset strength is scaled to unit variance, so the correlation below is a real
        // correlation coefficient between -1 and 1 rather than a raw energy, and a confidence
        // threshold means the same thing whatever the track's loudness is.
        var variance = 0.0
        for (frame in onset.indices) variance += onset[frame] * onset[frame]
        variance /= onset.size
        if (variance <= 0.0) return null

        // Autocorrelation over the lags a tempo can have, in frames.
        val minLag = (60_000.0 / BeatGrid.MAX_BPM / FRAME_MS).toInt().coerceAtLeast(1)
        val maxLag = (60_000.0 / BeatGrid.MIN_BPM / FRAME_MS).toInt().coerceAtMost(frames - 1)
        if (maxLag <= minLag) return null

        var bestLag = minLag
        var confidence = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            var sum = 0.0
            for (i in 0 until frames - lag) sum += onset[i] * onset[i + lag]
            val score = sum / (frames - lag) / variance
            if (score > confidence) {
                confidence = score
                bestLag = lag
            }
        }
        if (confidence < BeatGrid.MIN_CONFIDENCE) return null

        // A lag of two beats can win when the pulse is strong on every other beat; halve it while
        // the result stays a musical tempo.
        var lagFrames = bestLag
        val bpmAtLag = 60_000.0 / (lagFrames * FRAME_MS)
        if (bpmAtLag < 70.0 && lagFrames / 2 >= minLag) lagFrames /= 2

        val bpm = 60_000.0 / (lagFrames * FRAME_MS)
        if (bpm < BeatGrid.MIN_BPM || bpm > BeatGrid.MAX_BPM) return null

        // First beat: the strongest onset within the first beat period.
        var firstFrame = 0
        var strongest = Double.NEGATIVE_INFINITY
        for (frame in 0 until minOf(lagFrames, frames)) {
            if (onset[frame] > strongest) {
                strongest = onset[frame]
                firstFrame = frame
            }
        }
        return BeatGrid(
            bpm = bpm,
            firstBeatMs = Math.round(firstFrame * FRAME_MS),
            confidence = confidence
        )
    }
}
