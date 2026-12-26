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

package io.github.rahul482694.gramophone

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rahul482694.gramophone.logic.utils.BassSwapAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The bass swap, measured through the processor the app itself runs.
 *
 * A capture of the speakers has failed to carry this proof three times for reasons that had nothing
 * to do with the feature - a corrupt WAV, captures that never reached the runner, two tours at once.
 * This is the same class the audio chain builds, fed the two songs of a mix directly: the ending
 * song's 60 Hz and the incoming song's 900 Hz, with the swap's amount opening over the middle of the
 * render the way the crossfade opens it. What the test asserts is the feature: the ending song's low
 * tone falls away, the incoming song's tone is left alone, and with the swap off neither moves.
 */
@RunWith(AndroidJUnit4::class)
class BassSwapPipelineTest {

    private val rate = 44100
    private val format = AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_16BIT)
    private val endingHz = 60.0
    private val incomingHz = 900.0

    /**
     * Renders [seconds] of the two tones through the processor, with the swap's amount going from 0
     * to 1 between [rampStart] and [rampEnd]. The incoming song is there from the start, which is
     * the worst case for the filter: its tone must survive while the other one goes.
     */
    private fun render(seconds: Double, rampStart: Double, rampEnd: Double): DoubleArray {
        val processor = BassSwapAudioProcessor()
        processor.configure(format)
        processor.flush()
        val total = (rate * seconds).toInt()
        val out = DoubleArray(total)
        val block = rate / 10
        var produced = 0
        var fed = 0
        while (produced < total) {
            val count = minOf(block, total - fed)
            val buffer = ByteBuffer.allocateDirect(count * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until count) {
                val t = (fed + i).toDouble() / rate
                processor.amount = when {
                    t <= rampStart -> 0f
                    t >= rampEnd -> 1f
                    else -> ((t - rampStart) / (rampEnd - rampStart)).toFloat()
                }
                val value = 0.5 * sin(2 * PI * endingHz * t) + 0.25 * sin(2 * PI * incomingHz * t)
                buffer.putShort((value * 32767.0).toInt().toShort())
            }
            buffer.flip()
            processor.queueInput(buffer)
            fed += count
            val processed = processor.output
            while (processed.hasRemaining() && produced < total) {
                out[produced++] = processed.getShort() / 32768.0
            }
        }
        return out
    }

    /** The magnitude of one frequency in a stretch of the render. */
    private fun magnitude(data: DoubleArray, fromSeconds: Double, seconds: Double, hz: Double): Double {
        val first = (fromSeconds * rate).toInt()
        val count = (seconds * rate).toInt()
        var real = 0.0
        var imaginary = 0.0
        for (i in 0 until count) {
            val t = (first + i).toDouble() / rate
            real += data[first + i] * cos(2 * PI * hz * t)
            imaginary += data[first + i] * sin(2 * PI * hz * t)
        }
        return hypot(real, imaginary) / count
    }

    private fun db(after: Double, before: Double) = 20.0 * kotlin.math.log10(after / before)

    @Test
    fun theSwapTakesTheEndingSongsLowEndOutAndLeavesTheIncomingSongAlone() {
        val data = render(seconds = 4.0, rampStart = 1.0, rampEnd = 3.0)
        val endingBefore = magnitude(data, 0.2, 0.6, endingHz)
        val endingAfter = magnitude(data, 3.2, 0.6, endingHz)
        val incomingBefore = magnitude(data, 0.2, 0.6, incomingHz)
        val incomingAfter = magnitude(data, 3.2, 0.6, incomingHz)
        val endingChange = db(endingAfter, endingBefore)
        val incomingChange = db(incomingAfter, incomingBefore)
        println(
            "swap on: the ending song's 60 Hz moved ${"%.1f".format(endingChange)} dB, " +
                    "the incoming song's 900 Hz moved ${"%.1f".format(incomingChange)} dB"
        )
        assertTrue(
            "the swap took only ${"%.1f".format(-endingChange)} dB out of the ending song's low end",
            endingChange <= -6.0
        )
        assertTrue(
            "the swap moved the incoming song's tone by ${"%.1f".format(incomingChange)} dB",
            kotlin.math.abs(incomingChange) <= 2.0
        )
    }

    @Test
    fun withTheSwapOffNeitherSongMoves() {
        val data = render(seconds = 4.0, rampStart = 10.0, rampEnd = 11.0)
        val endingChange = db(magnitude(data, 3.2, 0.6, endingHz), magnitude(data, 0.2, 0.6, endingHz))
        val incomingChange =
            db(magnitude(data, 3.2, 0.6, incomingHz), magnitude(data, 0.2, 0.6, incomingHz))
        println(
            "swap off: the ending song's 60 Hz moved ${"%.1f".format(endingChange)} dB, " +
                    "the incoming song's 900 Hz moved ${"%.1f".format(incomingChange)} dB"
        )
        assertTrue(
            "with the swap off the ending song's low end moved ${"%.1f".format(endingChange)} dB",
            kotlin.math.abs(endingChange) <= 2.0
        )
        assertTrue(
            "with the swap off the incoming song's tone moved ${"%.1f".format(incomingChange)} dB",
            kotlin.math.abs(incomingChange) <= 2.0
        )
    }
}
