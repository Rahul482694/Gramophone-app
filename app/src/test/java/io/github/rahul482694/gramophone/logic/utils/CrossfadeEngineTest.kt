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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeEngineTest {

    private val engine = CrossfadeEngine()

    @Test
    fun doesNotStartWhenDisabled() {
        assertFalse(engine.shouldStart(95_000, 100_000, true, true, false, 6_000))
    }

    @Test
    fun doesNotStartWithoutNextSong() {
        assertFalse(engine.shouldStart(95_000, 100_000, false, true, true, 6_000))
    }

    @Test
    fun doesNotStartWhilePaused() {
        assertFalse(engine.shouldStart(95_000, 100_000, true, false, true, 6_000))
    }

    @Test
    fun startsExactlyAtTheFadePoint() {
        // 100 s song, 6 s fade: the fade must begin at 94 s and not a tick earlier.
        assertFalse(engine.shouldStart(93_950, 100_000, true, true, true, 6_000))
        assertTrue(engine.shouldStart(94_000, 100_000, true, true, true, 6_000))
    }

    @Test
    fun fadeLengthIsCappedAtHalfTheSong() {
        assertEquals(1_500, engine.fadeLengthFor(6_000, 3_000))
        assertEquals(6_000, engine.fadeLengthFor(6_000, 300_000))
    }

    @Test
    fun veryShortSongsAreNotCrossfaded() {
        // 800 ms song: half of it is 400 ms, below the minimum fade length.
        assertFalse(engine.shouldStart(500, 800, true, true, true, 6_000))
    }

    @Test
    fun gainsAreEqualPowerAndMonotonic() {
        var lastPrimary = 1.01f
        var lastSecondary = -0.01f
        var progress = 0.0
        while (progress <= 1.0) {
            val primary = engine.primaryGainAt(progress)
            val secondary = engine.secondaryGainAt(progress)
            // Equal power: the summed power stays constant through the fade.
            assertEquals(1.0, (primary * primary + secondary * secondary).toDouble(), 0.0001)
            assertTrue("primary gain must fall", primary <= lastPrimary)
            assertTrue("secondary gain must rise", secondary >= lastSecondary)
            lastPrimary = primary
            lastSecondary = secondary
            progress += 0.05
        }
        assertEquals(1f, engine.primaryGainAt(0.0), 0.0001f)
        assertEquals(0f, engine.secondaryGainAt(0.0), 0.0001f)
        assertEquals(0f, engine.primaryGainAt(1.0), 0.0001f)
        assertEquals(1f, engine.secondaryGainAt(1.0), 0.0001f)
    }

    @Test
    fun fullSongTimelineStartsOnceAndFinishesOnce() {
        val duration = 200_000L
        val fade = 6_000L
        var position = 0L
        var now = 0L
        var starts = 0
        var finishes = 0
        var lastPrimary = 1f
        var lastSecondary = 0f
        var ramps = 0

        // Run a little past the end of the song so the fade gets the chance to finish.
        while (position <= duration + 1_000) {
            when (val action = engine.tick(now, position, duration, true, true, true, fade)) {
                is CrossfadeEngine.Action.Start -> starts++
                is CrossfadeEngine.Action.Ramp -> {
                    ramps++
                    lastPrimary = action.primaryGain
                    lastSecondary = action.secondaryGain
                }

                CrossfadeEngine.Action.Finish -> finishes++
                CrossfadeEngine.Action.None -> Unit
            }
            position += 50
            now += 50
        }

        assertEquals("the fade must start exactly once", 1, starts)
        assertEquals("the fade must finish exactly once", 1, finishes)
        assertTrue("the fade must ramp while it runs", ramps > 100)
        // The last ramp before Finish is one tick short of the end of the fade.
        assertTrue("outgoing song must be nearly silent", lastPrimary <= 0.02f)
        assertTrue("incoming song must be nearly full", lastSecondary >= 0.98f)
        assertFalse(engine.isFading)
    }

    @Test
    fun fadeRunsForTheConfiguredLength() {
        val duration = 200_000L
        val fade = 6_000L
        val fadeStart = duration - fade
        var now = 0L
        var elapsedWhenFinished = -1L

        engine.tick(now, fadeStart, duration, true, true, true, fade)
        assertTrue(engine.isFading)
        while (engine.isFading && now <= fade + 1_000) {
            now += 50
            if (engine.tick(now, duration - 1, duration, true, true, true, fade)
                is CrossfadeEngine.Action.Finish
            ) {
                // the fade started at now = 0, so now is the elapsed fade time
                elapsedWhenFinished = now
            }
        }
        assertEquals(fade, elapsedWhenFinished)
    }

    @Test
    fun beatMixStartsTheIncomingSongOnTheEndingSongsBeat() {
        // The ending song's beat line is at 0 + whole 500s, and the fade begins 13 ms after one of
        // its beats. The incoming song's first beat is 300 ms into its file, so it has to start
        // 313 ms in for its next beat to land on the ending song's line at 800 - 313 = 487.
        val skip = engine.beatMixSkipMs(
            positionMs = 24_013,
            outgoingFirstBeatMs = 0,
            incomingFirstBeatMs = 300,
            intervalMs = 500.0
        )
        assertEquals(313L, skip)
    }

    @Test
    fun beatMixNeverSkipsBackwards() {
        // The same two songs, but the incoming one's beat already sits where the ending song's next
        // beat is: waiting a whole beat is right, a negative seek is not possible.
        val skip = engine.beatMixSkipMs(
            positionMs = 24_000,
            outgoingFirstBeatMs = 0,
            incomingFirstBeatMs = 0,
            intervalMs = 500.0
        )
        assertEquals(0L, skip)
        assertTrue(skip >= 0)
    }

    @Test
    fun beatMixPutsEveryIncomingBeatOnTheEndingSongsGrid() {
        // Whatever the two grids and the fade point are, applying the skip has to leave the
        // incoming song's beats on the ending song's line, never more than half a millisecond off.
        val interval = 499.75
        var checked = 0
        for (outgoingFirst in listOf(0L, 37L, 211L, 480L)) {
            for (incomingFirst in listOf(0L, 90L, 300L, 460L)) {
                for (position in listOf(24_013L, 24_500L, 24_999L, 25_480L)) {
                    val skip = engine.beatMixSkipMs(position, outgoingFirst, incomingFirst, interval)
                    assertTrue(skip in 0..interval.toLong())
                    // The two songs are on one clock at the fade: the ending song's position is
                    // that clock's zero, and so is the incoming song's starting point. Its next beat
                    // after the fade point and the ending song's next beat have to be the same
                    // moment on it.
                    val outgoingNext = nextBeat(outgoingFirst, position, interval) - position
                    val incomingNext = nextBeat(incomingFirst, skip, interval) - skip
                    val gap = Math.abs(outgoingNext - incomingNext) % interval
                    assertTrue(
                        "beats do not line up: gap $gap ms for position $position, " +
                                "outgoing first $outgoingFirst, incoming first $incomingFirst",
                        Math.min(gap, interval - gap) <= 0.51
                    )
                    checked++
                }
            }
        }
        assertEquals(64, checked)
    }

    /** The first beat at or after [from], in the grid that starts at [first]. */
    private fun nextBeat(first: Long, from: Long, interval: Double): Double {
        val beats = Math.ceil((from - first) / interval)
        return first + beats * interval
    }
}
