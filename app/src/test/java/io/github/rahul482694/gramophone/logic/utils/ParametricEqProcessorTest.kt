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

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * The correction has to do what the profile says: lift the band it names by the gain it names, and
 * leave the rest of the spectrum where it was. Measured, not asserted from the coefficients.
 */
class ParametricEqProcessorTest {

    private val format = AudioProcessor.AudioFormat(44100, 1, C.ENCODING_PCM_16BIT)

    private fun processor(profile: ParametricEq?): ParametricEqProcessor {
        val processor = ParametricEqProcessor()
        processor.configure(format)
        processor.flush()
        processor.profile = profile
        processor.flush()
        return processor
    }

    /** Feeds a tone at [frequency] and returns the peak of what came out, in samples of -1..1. */
    private fun peakThrough(processor: ParametricEqProcessor, frequency: Double): Double {
        val rate = 44100
        val frames = rate
        val buffer = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.nativeOrder())
        for (i in 0 until frames) {
            val value = (sin(2 * PI * frequency * i / rate) * 0.25 * 32767.0).toInt()
            buffer.putShort(value.toShort())
        }
        buffer.flip()
        processor.queueInput(buffer)
        val out = processor.getOutput()
        var peak = 0.0
        // The first fraction of a second is the filter settling; measure the steady part.
        var index = 0
        while (out.hasRemaining()) {
            val sample = out.getShort() / 32768.0
            if (index > rate / 4) peak = maxOf(peak, kotlin.math.abs(sample))
            index++
        }
        return peak
    }

    private fun db(ratio: Double): Double = 20.0 * kotlin.math.log10(ratio)

    @Test
    fun noProfileLeavesTheAudioAlone() {
        val peak = peakThrough(processor(null), 1000.0)
        assertEquals(0.25, peak, 0.005)
    }

    @Test
    fun aPeakLiftsItsOwnBandByTheGainItNames() {
        val profile = ParametricEq(
            preampDb = 0f,
            filters = listOf(
                ParametricEq.Filter(ParametricEq.Type.PEAKING, 1000f, 6f, 1.0f)
            )
        )
        val peak = peakThrough(processor(profile), 1000.0)
        // +6 dB is a factor of about two, and a filter with Q 1 is close enough to its own gain at
        // its centre frequency for a 0.5 dB tolerance.
        assertEquals(6.0, db(peak / 0.25), 0.5)
    }

    @Test
    fun aPeakLeavesBandsFarFromItAlone() {
        val profile = ParametricEq(
            preampDb = 0f,
            filters = listOf(
                ParametricEq.Filter(ParametricEq.Type.PEAKING, 1000f, 6f, 1.0f)
            )
        )
        val peak = peakThrough(processor(profile), 100.0)
        assertEquals(0.0, db(peak / 0.25), 0.5)
    }

    @Test
    fun aLowShelfLiftsTheBassAndNotTheTreble() {
        val profile = ParametricEq(
            preampDb = 0f,
            filters = listOf(
                ParametricEq.Filter(ParametricEq.Type.LOW_SHELF, 200f, 6f, 0.7f)
            )
        )
        val bass = db(peakThrough(processor(profile), 50.0) / 0.25)
        val treble = db(peakThrough(processor(profile), 8000.0) / 0.25)
        assertTrue("bass lifted, was $bass dB", bass > 4.0)
        assertTrue("treble left alone, was $treble dB", kotlin.math.abs(treble) < 1.0)
    }

    @Test
    fun thePreampIsApplied() {
        val profile = ParametricEq(preampDb = -6.0f, filters = emptyList())
        val peak = peakThrough(processor(profile), 1000.0)
        // No filters is a pass-through, so this measures the preamp on its own.
        assertEquals(-6.0, db(peak / 0.25), 0.2)
    }
}
