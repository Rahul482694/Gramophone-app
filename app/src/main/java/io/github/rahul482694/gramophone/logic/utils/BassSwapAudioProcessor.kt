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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Takes the low end out of one player while a mix happens, so the two songs' kick drums do not
 * arrive at the same moment and turn the fade into mud. [amount] goes from 0 (the song's own lows,
 * untouched) to 1 (its lows are gone), and the cutoff moves with it from 20 Hz, which is below
 * anything a phone speaker or a pair of headphones will reproduce, up to about 250 Hz.
 *
 * The filter is a second-order high-pass in direct form I, the same shape the equaliser's biquads
 * use, and the buffer is left alone entirely while [amount] is 0, so a song that is not being mixed
 * pays nothing for this being in the chain.
 */
class BassSwapAudioProcessor : BaseAudioProcessor() {

    /** 0 leaves the song's lows alone; 1 removes them. */
    @Volatile
    var amount: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
        }

    private class State {
        var x1 = 0f
        var x2 = 0f
        var y1 = 0f
        var y2 = 0f

        fun reset() {
            x1 = 0f; x2 = 0f; y1 = 0f; y2 = 0f
        }
    }

    private var states: Array<State> = emptyArray()
    private var sampleRate = 0
    private var builtForAmount = -1f
    private var b0 = 1f
    private var b1 = 0f
    private var b2 = 0f
    private var a1 = 0f
    private var a2 = 0f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        sampleRate = inputAudioFormat.sampleRate
        states = Array(inputAudioFormat.channelCount) { State() }
        builtForAmount = -1f
        return inputAudioFormat
    }

    private fun rebuild(amount: Float) {
        if (sampleRate <= 0) return
        val cutoff = 20.0 * Math.pow(12.5, amount.toDouble())
        val w0 = 2.0 * PI * cutoff / sampleRate
        val cosw0 = cos(w0)
        val alpha = sin(w0) / (2.0 * sqrt(0.5))
        val a0 = 1.0 + alpha
        b0 = ((1.0 + cosw0) / 2.0 / a0).toFloat()
        b1 = (-(1.0 + cosw0) / a0).toFloat()
        b2 = ((1.0 + cosw0) / 2.0 / a0).toFloat()
        a1 = (-2.0 * cosw0 / a0).toFloat()
        a2 = ((1.0 - alpha) / a0).toFloat()
        states.forEach { it.reset() }
        builtForAmount = amount
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val amount = amount
        // An empty input is normal: the pipeline asks every processor for output before it has any
        // input. replaceOutputBuffer(0) hands back the shared empty buffer, and copying a buffer
        // into itself throws "The source buffer is this buffer", which is what killed playback in
        // v1.26 the moment a song started. There is nothing to process, so there is nothing to do.
        if (!inputBuffer.hasRemaining()) return
        if (amount <= 0.001f) {
            replaceOutputBuffer(inputBuffer.remaining()).put(inputBuffer).flip()
            return
        }
        if (amount != builtForAmount) rebuild(amount)
        val frameCount = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frameCount <= 0) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val channels = inputAudioFormat.channelCount
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        for (frame in 0 until frameCount) {
            for (channel in 0 until channels) {
                val input = if (isFloat) inputBuffer.getFloat() else inputBuffer.getShort() / 32768f
                val state = states.getOrNull(channel)
                val value = if (state == null) {
                    input
                } else {
                    val y = b0 * input + b1 * state.x1 + b2 * state.x2 -
                            a1 * state.y1 - a2 * state.y2
                    state.x2 = state.x1
                    state.x1 = input
                    state.y2 = state.y1
                    state.y1 = y
                    y
                }
                val clamped = value.coerceIn(-1f, 1f)
                if (isFloat) output.putFloat(clamped)
                else output.putShort((clamped * 32767f).toInt().toShort())
            }
        }
        output.flip()
    }

    override fun onReset() {
        states.forEach { it.reset() }
        builtForAmount = -1f
    }
}
