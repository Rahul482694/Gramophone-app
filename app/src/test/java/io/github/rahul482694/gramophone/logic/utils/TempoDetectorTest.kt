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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The tempo detector, checked against audio whose tempo is known because it was built that way.
 *
 * Each case is a click track: a short burst every beat, with a little noise between the clicks so
 * the detector has to find the pulse rather than being handed a clean silence. That is the same
 * shape of evidence the emulator capture gives it, minus the music.
 */
class TempoDetectorTest {

    private val sampleRate = 44_100

    /** A click track at [bpm] for [seconds], with [offsetMs] before the first click. */
    private fun clickTrack(bpm: Double, seconds: Int, offsetMs: Int = 0): FloatArray {
        val total = sampleRate * seconds
        val samples = FloatArray(total)
        val beatSamples = (60.0 / bpm * sampleRate).toInt()
        val clickSamples = (sampleRate * 0.012).toInt()
        // A quiet bed so the gaps are not digital silence, as they never are in real music.
        for (i in 0 until total) {
            samples[i] = (0.01 * sin(2 * PI * 55.0 * i / sampleRate)).toFloat()
        }
        var start = (offsetMs / 1000.0 * sampleRate).toInt()
        while (start + clickSamples < total) {
            for (i in 0 until clickSamples) {
                val envelope = 1.0 - i.toDouble() / clickSamples
                samples[start + i] += (0.8 * envelope * sin(2 * PI * 1200.0 * i / sampleRate)).toFloat()
            }
            start += beatSamples
        }
        return samples
    }

    @Test
    fun findsOneHundredAndTwenty() {
        val grid = TempoDetector.detect(clickTrack(120.0, 12), sampleRate)
        assertNotNull("120 BPM click track should give a grid", grid)
        assertTrue(
            "expected about 120 BPM, got ${grid!!.bpm}",
            abs(grid.bpm - 120.0) < 2.0
        )
        assertTrue("confidence should be usable, was ${grid.confidence}", grid.confidence >= BeatGrid.MIN_CONFIDENCE)
    }

    @Test
    fun findsNinety() {
        val grid = TempoDetector.detect(clickTrack(90.0, 14), sampleRate)
        assertNotNull(grid)
        assertTrue("expected about 90 BPM, got ${grid!!.bpm}", abs(grid.bpm - 90.0) < 2.0)
    }

    @Test
    fun findsOneHundredAndForty() {
        val grid = TempoDetector.detect(clickTrack(140.0, 12), sampleRate)
        assertNotNull(grid)
        assertTrue("expected about 140 BPM, got ${grid!!.bpm}", abs(grid.bpm - 140.0) < 2.0)
    }

    @Test
    fun refusesSilence() {
        assertNull(TempoDetector.detect(FloatArray(sampleRate * 5), sampleRate))
    }

    @Test
    fun refusesAStretchTooShortToJudge() {
        assertNull(TempoDetector.detect(clickTrack(120.0, 1), sampleRate))
    }

    /** Two grids that start on the same beat line up, so nothing is skipped. */
    @Test
    fun alignmentSkipsNothingWhenTheBeatsAlreadyAgree() {
        val outgoing = BeatGrid(bpm = 120.0, firstBeatMs = 0, confidence = 0.8)
        assertEquals(0L, outgoing.alignmentSkipMs(incomingFirstBeatMs = 0))
        assertEquals(0L, outgoing.alignmentSkipMs(incomingFirstBeatMs = 500))
    }

    /** A beat a quarter of the way through the bar is skipped so the two land together. */
    @Test
    fun alignmentSkipsTheOffsetThatWouldPutTheBeatsApart() {
        val outgoing = BeatGrid(bpm = 120.0, firstBeatMs = 0, confidence = 0.8)
        val skip = outgoing.alignmentSkipMs(incomingFirstBeatMs = 125)
        assertTrue("skip should be 125 ms, was $skip", abs(skip - 125L) <= 1L)
        val incomingBeatAfterSkip = 125 - skip
        assertTrue(
            "after the skip the incoming beat should sit on the outgoing grid",
            abs(incomingBeatAfterSkip) <= 40
        )
    }
}
