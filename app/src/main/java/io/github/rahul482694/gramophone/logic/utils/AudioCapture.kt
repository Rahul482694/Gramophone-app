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

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import io.github.rahul482694.gramophone.BuildConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

/**
 * Records what the app actually plays into a WAV file, so a test can assert on the audio instead of
 * trusting log lines. Debug builds only: [CaptureAudioProcessor] is inert in a release build.
 *
 * Two players are involved in a crossfade and each has its own audio sink, so samples arrive from
 * two threads. They are mixed by wall clock: every block is placed at the position its arrival time
 * implies and summed, which is enough to reproduce the overlap the listener hears, and it is what
 * the crossfade and beat mixing tests are checked against.
 *
 * Everything is written to the app's cache directory and pulled off the device after the run; no
 * audio is written in a release build.
 */
object AudioCapture {

    /** Long enough for any test stretch, and bounded so a forgotten capture cannot fill the disk. */
    private const val MAX_SECONDS = 120

    private val lock = Any()
    private var enabled = false
    private var sampleRate = 44100
    private var file: File? = null
    private var out: RandomAccessFile? = null
    private var mix = FloatArray(0)
    private val cursors = HashMap<String, Int>()
    private var flushedFrames = 0
    private var highWater = 0
    private var startMillis = 0L
    private var capSeconds = MAX_SECONDS
    private var clippedSamples = 0L
    private var submittedBlocks = 0L

    val isEnabled: Boolean
        get() = enabled && BuildConfig.DEBUG

    fun start(target: File, rate: Int = 44100, maxSeconds: Int = MAX_SECONDS) {
        if (!BuildConfig.DEBUG) return
        synchronized(lock) {
            stopLocked()
            sampleRate = rate
            capSeconds = maxSeconds.coerceAtMost(MAX_SECONDS)
            file = target
            out = RandomAccessFile(target, "rw").apply {
                setLength(0)
                write(ByteArray(44)) // header, filled in on stop
            }
            mix = FloatArray(rate * 10)
            cursors.clear()
            flushedFrames = 0
            highWater = 0
            startMillis = SystemClock.elapsedRealtime()
            clippedSamples = 0
            submittedBlocks = 0
            enabled = true
        }
    }

    fun stop(): File? {
        synchronized(lock) {
            if (!enabled) return null
            flushLocked(Int.MAX_VALUE)
            writeHeaderLocked()
            stopLocked()
            return file
        }
    }

    val clippedSampleCount: Long
        get() = synchronized(lock) { clippedSamples }

    val blockCount: Long
        get() = synchronized(lock) { submittedBlocks }

    /** How far into the recording the capture has got, in seconds. */
    val positionSeconds: Double
        get() = synchronized(lock) { highWater / sampleRate.toDouble() }

    /**
     * Called from the audio thread with the PCM a player is about to render. [format] describes the
     * bytes: 16-bit integer or 32-bit float, any channel count. Everything is mixed down to mono.
     */
    fun submit(pcm: ByteArray, format: AudioProcessor.AudioFormat, nowMillis: Long, source: String) {
        if (!isEnabled || pcm.isEmpty()) return
        val channels = max(1, format.channelCount)
        val mono = toMono(pcm, format.encoding, channels)
        if (mono.isEmpty()) return
        synchronized(lock) {
            if (!enabled) return
            // Each player has its own stream: the first block of a stream is placed by the wall
            // clock, and after that its blocks follow one another. Placing every block by the wall
            // clock instead let a player that renders in bursts pile blocks on top of each other,
            // which summed past full scale and clipped.
            val offset = cursors.getOrPut(source) {
                val byClock = ((nowMillis - startMillis) * sampleRate / 1000L).toInt()
                // A stream never starts far behind what has already been written: on a loaded
                // emulator the audio thread can be starved, and a start placed by that stretched
                // clock would leave a minute of silence in the file. Half a second is enough to
                // absorb that without letting a stalled thread run the file out to its cap, which
                // is what made two captures of the same stretch different lengths.
                byClock.coerceIn(0, highWater + sampleRate / 2)
            }
            if (offset < 0) return
            val needed = offset + mono.size
            if (needed > sampleRate * capSeconds) return
            if (needed > mix.size) {
                val grown = FloatArray(max(needed, mix.size * 2))
                System.arraycopy(mix, 0, grown, 0, mix.size)
                mix = grown
            }
            for (i in mono.indices) {
                val value = mix[offset + i] + mono[i]
                if (value > 1f || value < -1f) clippedSamples++
                mix[offset + i] = value
            }
            cursors[source] = offset + mono.size
            highWater = max(highWater, offset + mono.size)
            submittedBlocks++
            // Keep the file roughly current so a killed run still leaves usable audio behind.
            val completeUpTo = offset - sampleRate / 2
            if (completeUpTo > flushedFrames + sampleRate) {
                flushLocked(completeUpTo)
            }
        }
    }

    private fun toMono(pcm: ByteArray, encoding: Int, channels: Int): FloatArray {
        val buffer = ByteBuffer.wrap(pcm).order(ByteOrder.nativeOrder())
        val frames = when (encoding) {
            C.ENCODING_PCM_16BIT -> pcm.size / 2 / channels
            C.ENCODING_PCM_FLOAT -> pcm.size / 4 / channels
            else -> return FloatArray(0)
        }
        if (frames <= 0) return FloatArray(0)
        val out = FloatArray(frames)
        for (frame in 0 until frames) {
            var sum = 0f
            for (channel in 0 until channels) {
                sum += when (encoding) {
                    C.ENCODING_PCM_16BIT -> buffer.getShort() / 32768f
                    else -> buffer.getFloat()
                }
            }
            out[frame] = sum / channels
        }
        return out
    }

    private fun flushLocked(upToFrame: Int) {
        // Only up to the last frame a player actually wrote: the buffer is grown in steps, and
        // writing the whole of it would leave seconds of silence at the end of every capture.
        val target = min(upToFrame, min(mix.size, highWater))
        if (target <= flushedFrames) return
        val raf = out ?: return
        val frames = target - flushedFrames
        val bytes = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val value = mix[flushedFrames + i].coerceIn(-1f, 1f)
            val sample = (value * 32767f).toInt()
            bytes[i * 2] = (sample and 0xFF).toByte()
            bytes[i * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
            mix[flushedFrames + i] = 0f
        }
        raf.seek(44L + flushedFrames.toLong() * 2)
        raf.write(bytes)
        flushedFrames = target
    }

    private fun writeHeaderLocked() {
        val raf = out ?: return
        val dataBytes = flushedFrames * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray())
        header.putInt(36 + dataBytes)
        header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray())
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(1) // mono
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray())
        header.putInt(dataBytes)
        raf.seek(0)
        raf.write(header.array())
        raf.close()
        out = null
    }

    private fun stopLocked() {
        enabled = false
        cursors.clear()
        out = null
        mix = FloatArray(0)
    }
}

/**
 * Sits in the audio chain and hands a copy of every block to [AudioCapture]. It disables itself
 * when no capture is running or this is not a debug build, so it costs nothing in a release.
 */
class CaptureAudioProcessor : BaseAudioProcessor() {

    /**
     * Tells the two players apart: each has its own processor instance, and the capture keeps a
     * separate write cursor per stream so they can be mixed against each other.
     */
    private val source = "player-" + System.identityHashCode(this)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // It has to stay in the chain even while no capture is running: the chain is built once,
        // when the player is created, and a processor that refuses the format there is dropped for
        // the life of the player. It just does nothing until a capture starts.
        if (!BuildConfig.DEBUG) return AudioProcessor.AudioFormat.NOT_SET
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val size = inputBuffer.remaining()
        val output = replaceOutputBuffer(size)
        output.put(inputBuffer)
        output.flip()
        val copy = ByteArray(size)
        output.duplicate().get(copy)
        AudioCapture.submit(copy, inputAudioFormat, SystemClock.elapsedRealtime(), source)
    }

    override fun onReset() {
        // nothing buffered across a flush
    }
}
