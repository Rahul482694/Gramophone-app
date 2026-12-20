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
package io.github.rahul482694.gramophone.debug

import android.app.Activity
import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.rahul482694.gramophone.logic.GramophonePlaybackService

/**
 * Measures what a content:// track costs the real player: how long it takes to start, and how long a
 * seek takes before playback carries on.
 *
 * This exists only in a debug build, and only for the emulator proof: the picked-folder path in the
 * app plays through Android's document provider, and the one thing that cannot be assumed about it
 * is how a seek behaves. The harness starts this activity with a content:// URI and a transient read
 * grant, so the player takes exactly the path a picked folder's track takes, and the numbers land in
 * logcat under the tag `SafProbe`.
 */
class SafProbeActivity : Activity() {

    private val tag = "SafProbe"
    private val handler = Handler(Looper.getMainLooper())
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null) {
            Log.e(tag, "saf probe: no uri was given")
            finish()
            return
        }
        Log.i(tag, "saf probe: opening $uri")
        val token = SessionToken(this, ComponentName(this, GramophonePlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val controller = try {
                future.get()
            } catch (e: Exception) {
                Log.e(tag, "saf probe: no controller", e)
                finish()
                return@addListener
            }
            val started = SystemClock.elapsedRealtime()
            controller.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    Log.i(
                        tag,
                        "saf probe: state $playbackState after " +
                                "${SystemClock.elapsedRealtime() - started} ms"
                    )
                    if (playbackState == Player.STATE_READY) {
                        handler.postDelayed({ seek(controller) }, 3000)
                    }
                }
            })
            controller.setMediaItem(
                MediaItem.Builder().setUri(uri).setMediaId("probe:1").build()
            )
            controller.prepare()
            controller.play()
        }, ContextCompat.getMainExecutor(this))
        handler.postDelayed({
            Log.e(tag, "saf probe: gave up before the track was ready")
            finish()
        }, 90_000)
    }

    private fun seek(controller: MediaController) {
        val target = 20_000L
        val started = SystemClock.elapsedRealtime()
        controller.seekTo(target)
        Log.i(tag, "saf probe: seek asked for $target ms")
        val poll = object : Runnable {
            override fun run() {
                val position = controller.currentPosition
                val elapsed = SystemClock.elapsedRealtime() - started
                if (position >= target && controller.isPlaying) {
                    Log.i(
                        tag,
                        "saf probe: seek to $target ms took $elapsed ms, playback resumed at " +
                                "$position ms"
                    )
                    finish()
                } else if (elapsed > 30_000) {
                    Log.e(
                        tag,
                        "saf probe: the seek did not resume within 30 s " +
                                "(position $position, playing ${controller.isPlaying})"
                    )
                    finish()
                } else {
                    handler.postDelayed(this, 200)
                }
            }
        }
        handler.postDelayed(poll, 200)
    }

    override fun onDestroy() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }
}
