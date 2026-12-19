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
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Applies a headphone correction, one biquad per filter, to whatever is playing.
 *
 * The maths is the standard cookbook set: a peaking filter for [ParametricEq.Type.PEAKING], and the
 * shelving pair for the two ends. The preamp is applied first, because every published profile
 * assumes its boosts are paid for out of headroom: a profile with +6 dB somewhere and no preamp
 * would clip on loud music, and the file says what that preamp should be.
 *
 * Like the normaliser, it stays in the chain with no profile loaded and copies its input through, so
 * loading a profile later takes effect without rebuilding the player.
 */
class ParametricEqProcessor : BaseAudioProcessor() {

    /** One biquad's coefficients, normalised so a0 is 1. */
    internal class Coefficients(
        val b0: Float, val b1: Float, val b2: Float,
        val a1: Float, val a2: Float
    )

    /** One filter's state for one channel, in direct form I. */
    private class State {
        var x1 = 0f
        var x2 = 0f
        var y1 = 0f
        var y2 = 0f

        fun process(c: Coefficients, x: Float): Float {
            val y = c.b0 * x + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            return y
        }

        fun reset() {
            x1 = 0f; x2 = 0f; y1 = 0f; y2 = 0f
        }
    }

    private var coefficients: List<Coefficients> = emptyList()
    private var preamp = 1f
    private var states: Array<Array<State>> = emptyArray()
    private var sampleRate = 0

    /** The profile the coefficients were built from, so a change is noticed once. */
    private var builtFor: ParametricEq? = null

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        states = Array(inputAudioFormat.channelCount) { Array(10) { State() } }
        rebuild()
        return inputAudioFormat
    }

    private fun rebuild() {
        val eq = AutoEq.profile
        if (eq == null || sampleRate <= 0) {
            coefficients = emptyList()
            preamp = 1f
            return
        }
        preamp = 10.0.pow(eq.preampDb / 20.0).toFloat()
        coefficients = eq.filters.mapNotNull { filter ->
            when (filter.type) {
                ParametricEq.Type.PEAKING -> peaking(filter, sampleRate)
                ParametricEq.Type.LOW_SHELF -> shelf(filter, sampleRate, high = false)
                ParametricEq.Type.HIGH_SHELF -> shelf(filter, sampleRate, high = true)
            }
        }
        states.forEach { channel -> channel.forEach { it.reset() } }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frameCount = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frameCount <= 0) return
        // The listener can change the profile while audio is running, so the coefficients are
        // rebuilt here when the chosen one is not the one they were built from.
        val chosen = AutoEq.profile
        if (chosen !== builtFor) {
            builtFor = chosen
            rebuild()
        }
        // A profile with no filters still carries a preamp, so only no profile at all is a
        // pass-through.
        if (chosen == null) {
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
            return
        }
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val channels = inputAudioFormat.channelCount
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val coefficients = this.coefficients
        for (frame in 0 until frameCount) {
            for (channel in 0 until channels) {
                val input =
                    if (isFloat) inputBuffer.getFloat() else inputBuffer.getShort() / 32768f
                var value = input * preamp
                val channelStates = states.getOrNull(channel)
                if (channelStates != null) {
                    for (i in coefficients.indices) {
                        value = channelStates[i].process(coefficients[i], value)
                    }
                }
                val clamped = value.coerceIn(-1f, 1f)
                if (isFloat) output.putFloat(clamped)
                else output.putShort((clamped * 32767f).toInt().toShort())
            }
        }
        output.flip()
    }

    override fun onReset() {
        states.forEach { channel -> channel.forEach { it.reset() } }
    }

    companion object {

        /** Peaking filter, cookbook form: a bell of [ParametricEq.Filter.gainDb] at its centre. */
        internal fun peaking(filter: ParametricEq.Filter, sampleRate: Int): Coefficients? {
            val a = 10.0.pow(filter.gainDb / 40.0)
            val w0 = 2.0 * Math.PI * filter.frequencyHz / sampleRate
            val alpha = sin(w0) / (2.0 * filter.q)
            val cosw0 = cos(w0)
            val a0 = 1 + alpha / a
            return Coefficients(
                b0 = ((1 + alpha * a) / a0).toFloat(),
                b1 = ((-2 * cosw0) / a0).toFloat(),
                b2 = ((1 - alpha * a) / a0).toFloat(),
                a1 = ((-2 * cosw0) / a0).toFloat(),
                a2 = ((1 - alpha / a) / a0).toFloat()
            )
        }

        /** Low or high shelf, cookbook form with slope S = 1. */
        internal fun shelf(
            filter: ParametricEq.Filter,
            sampleRate: Int,
            high: Boolean
        ): Coefficients? {
            val a = 10.0.pow(filter.gainDb / 40.0)
            val w0 = 2.0 * Math.PI * filter.frequencyHz / sampleRate
            val cosw0 = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val a0: Double
            val b0: Double
            val b1: Double
            val b2: Double
            val a1: Double
            val a2: Double
            if (high) {
                b0 = a * ((a + 1) + (a - 1) * cosw0 + twoSqrtAAlpha)
                b1 = -2 * a * ((a - 1) + (a + 1) * cosw0)
                b2 = a * ((a + 1) + (a - 1) * cosw0 - twoSqrtAAlpha)
                a0 = (a + 1) - (a - 1) * cosw0 + twoSqrtAAlpha
                a1 = 2 * ((a - 1) - (a + 1) * cosw0)
                a2 = (a + 1) - (a - 1) * cosw0 - twoSqrtAAlpha
            } else {
                b0 = a * ((a + 1) - (a - 1) * cosw0 + twoSqrtAAlpha)
                b1 = 2 * a * ((a - 1) - (a + 1) * cosw0)
                b2 = a * ((a + 1) - (a - 1) * cosw0 - twoSqrtAAlpha)
                a0 = (a + 1) + (a - 1) * cosw0 + twoSqrtAAlpha
                a1 = -2 * ((a - 1) + (a + 1) * cosw0)
                a2 = (a + 1) + (a - 1) * cosw0 - twoSqrtAAlpha
            }
            return Coefficients(
                b0 = (b0 / a0).toFloat(),
                b1 = (b1 / a0).toFloat(),
                b2 = (b2 / a0).toFloat(),
                a1 = (a1 / a0).toFloat(),
                a2 = (a2 / a0).toFloat()
            )
        }
    }
}
