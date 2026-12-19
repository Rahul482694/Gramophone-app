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

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Reads the first few seconds of a track and works out its beat grid.
 *
 * Decoding happens here rather than in the player because the player must never wait on it: the
 * probe runs on its own thread while the current song plays, and the transition asks for the grid
 * when it needs it. A track that cannot be decoded, cannot be read fast enough, or has no clear
 * pulse gives no grid, and the transition then falls back to the plain crossfade.
 *
 * Results are cached by URI for the life of the process: a track's tempo does not change, and the
 * second time it comes round the transition is planned instantly.
 */
object TempoProbe {

    private const val TAG = "TempoProbe"
    private const val WINDOW_MS = 12_000
    private const val MAX_DECODE_MS = 6_000L

    private val cache = ConcurrentHashMap<String, BeatGrid>()
    private val tried = ConcurrentHashMap.newKeySet<String>()
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tempo-probe").apply { isDaemon = true }
    }

    /** The grid already known for [uri], or null when it has not been worked out yet. */
    fun cached(uri: Uri): BeatGrid? = cache[uri.toString()]

    /**
     * Works out the grid for [uri] in the background, once. Safe to call every time a track starts:
     * a track already tried is not read again.
     */
    fun prefetch(context: Context, uri: Uri) {
        val key = uri.toString()
        if (cache.containsKey(key) || !tried.add(key)) return
        val app = context.applicationContext
        io.execute {
            val grid = try {
                decodeAndDetect(app, uri)
            } catch (e: Exception) {
                Log.w(TAG, "could not read the tempo of $key: ${e.message}")
                null
            }
            if (grid != null) cache[key] = grid
        }
    }

    private fun decodeAndDetect(context: Context, uri: Uri): BeatGrid? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(i)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            val wantedSamples = (sampleRate.toLong() * WINDOW_MS / 1000).toInt()
            val mono = FloatArray(wantedSamples)
            var written = 0
            val info = MediaCodec.BufferInfo()
            val deadline = System.currentTimeMillis() + MAX_DECODE_MS
            var inputDone = false
            var outputDone = false

            while (!outputDone && written < wantedSamples && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inIndex) ?: continue
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(
                                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    val out = decoder.getOutputBuffer(outIndex)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val shorts = java.nio.ByteBuffer.allocateDirect(info.size)
                            .order(java.nio.ByteOrder.nativeOrder())
                        shorts.put(out)
                        shorts.flip()
                        val asShort = shorts.asShortBuffer()
                        val frames = asShort.remaining() / channels
                        for (frame in 0 until frames) {
                            if (written >= wantedSamples) break
                            var sum = 0f
                            for (channel in 0 until channels) sum += asShort.get() / 32768f
                            mono[written++] = sum / channels
                        }
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // The decoder's own format can differ from the container's; the PCM layout is
                    // what matters and it is already known from the extractor's format.
                }
            }
            if (written < sampleRate) return null
            val slice = if (written == mono.size) mono else mono.copyOf(written)
            TempoDetector.detect(slice, sampleRate)
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            extractor.release()
        }
    }
}
