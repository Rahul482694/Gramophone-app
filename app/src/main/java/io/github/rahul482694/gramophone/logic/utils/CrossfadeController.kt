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
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.exoplayer.ExoPlayer

/**
 * Drives a crossfade between two ExoPlayers.
 *
 * [primary] is the player the MediaSession is attached to and keeps the queue; [createSecondary]
 * builds a second, independent player that plays the tail of the song that is ending.
 *
 * Two things are crossed over, and they need different handling.
 *
 * A plain crossfade keeps the ending song on the secondary player: it is loaded with the song that
 * is playing, silent and paused, so when the fade begins it can start the tail immediately instead
 * of waiting for a prepare. At the fade point the primary seeks to the next song and both volumes
 * are ramped by [CrossfadeEngine] over the configured fade length.
 *
 * Beat mixing puts the song that is *starting* on the secondary instead, because a player's audio
 * starts a fraction of a second after the player says it has: if the incoming song is switched in
 * at the fade point, its first beats land that much late and the two songs never line up. So the
 * incoming song is started silently a second or so before the fade, at the position its beat grid
 * asks for, and corrected onto the beat while it is still silent; at the fade point there is
 * nothing to switch, only the two levels to move. When the fade is over the primary takes the song
 * back at the second player's own position, muted until it is really running, and the overlap hides
 * that hand-over the same way.
 */
class CrossfadeController(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val primary: ExoPlayer,
    private val primaryBass: BassSwapAudioProcessor,
    private val secondaryBass: BassSwapAudioProcessor,
    private val createSecondary: () -> ExoPlayer
) {
    companion object {
        const val KEY_ENABLED = "crossfade_enabled"
        const val KEY_DURATION = "crossfade_duration"
        const val KEY_BEAT_MIXING = "beat_mixing_enabled"
        const val KEY_TEMPO_MATCH = "tempo_match_enabled"
        const val KEY_BASS_SWAP = "bass_swap_enabled"
        const val DEFAULT_DURATION_SECONDS = 6

        private const val TICK_MS = 50L
        /** How long before the fade the incoming song is started silently. */
        private const val PRE_ROLL_MS = 4_000L
        private const val PRE_ROLL_SETTLE_MS = 300L
        private const val MIN_NUDGE_LEFT_MS = 300L
        private const val MIN_PRE_ROLL_SPEED = 0.85
        private const val MAX_PRE_ROLL_SPEED = 1.15
        private const val MIN_COVERED_MS = 200L
        private const val PRE_ROLL_TOLERANCE_MS = 15.0
        private const val ALIGNMENT_SAMPLES = 5
        private const val MAX_START_DELAY_MS = 800L
        private const val HANDBACK_CLOSE_MS = 80L
        private const val HANDBACK_RESEEKS = 3
        private const val HANDBACK_RESEEK_MS = 1_200L
        private const val HANDBACK_GIVE_UP_MS = 6_000L
        private const val TAG = "Crossfade"
    }

    private val engine = CrossfadeEngine()
    private val handler = Handler(Looper.getMainLooper())

    private var secondary: ExoPlayer? = null
    private var mirroredItem: MediaItem? = null
    private var running = false
    private var enabled = false
    private var fadeMs = DEFAULT_DURATION_SECONDS * 1000L
    private var beatMixing = false
    private var tempoMatch = false
    private var bassSwap = false
    private var fadeStartedAt = 0L
    private var fadeLengthNowMs = 1L

    /** When the incoming song was started silently, or 0 when no pre-roll is running. */
    private var preRollAt = 0L
    /** Where the incoming song should be in its own file when the fade begins. */
    private var preRollSkipMs = 0L
    private var preRollIntervalMs = 0.0
    /** When the current stretch of the second player's playback was asked for, and from where. */
    private var segmentAt = 0L
    private var segmentFromMs = 0L
    /** The fade is over and the primary is taking the song back from the second player. */
    private var handingBack = false
    /** True when the fade is the pre-roll kind: the song that is starting is on the secondary. */
    private var incomingOnSecondary = false
    private var alignmentChecked = false
    private val alignmentSamples = ArrayList<Double>()
    private var handbackAt = 0L
    private var handbackResought = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                tick()
            } catch (e: RuntimeException) {
                Log.e(TAG, "crossfade tick failed", e)
            }
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                startTicker()
            } else {
                stopTicker()
                if (engine.isFading) {
                    cancelFade()
                } else if (preRollAt != 0L) {
                    abortPreRoll()
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // During the hand-back the primary changes item on purpose; the second player is still
            // playing that same song, so it must not be reloaded under it.
            if (!engine.isFading && !handingBack) mirrorCurrentItem()
        }
    }

    fun start() {
        reloadPrefs()
        primary.addListener(listener)
        if (primary.playWhenReady) startTicker()
        mirrorCurrentItem()
    }

    fun stop() {
        stopTicker()
        primary.removeListener(listener)
        engine.reset()
        preRollAt = 0L
        handingBack = false
        incomingOnSecondary = false
        secondary?.let {
            it.pause()
            it.setVolume(1f)
        }
        releaseSecondary()
    }

    fun reloadPrefs() {
        enabled = prefs.getBoolean(KEY_ENABLED, false)
        fadeMs = prefs.getInt(KEY_DURATION, DEFAULT_DURATION_SECONDS)
            .coerceIn(1, 30) * 1000L
        val wasBeatMixing = beatMixing
        beatMixing = prefs.getBoolean(KEY_BEAT_MIXING, false)
        tempoMatch = prefs.getBoolean(KEY_TEMPO_MATCH, false)
        // Not ready for him yet: the swap has no proof of its own, so its switch is out of the
        // audio screen. The preference is still read, because the emulator tour turns it on by
        // writing the preference to prove the feature, and a screen he can reach is the only way he
        // could turn it on. The row comes back when the proof is real; see PROGRESS.md.
        bassSwap = prefs.getBoolean(KEY_BASS_SWAP, false)
        // The chain answers every speed request with normal speed unless this is open. Beat mixing
        // needs it too: the pre-roll slides the incoming song onto the beat by running it a little
        // fast or slow, and with the gate shut that correction was thrown away and the mix landed
        // wherever it landed.
        PlaybackSpeedGate.enabled = tempoMatch || beatMixing
        if (!bassSwap) {
            primaryBass.amount = 0f
            secondaryBass.amount = 0f
        }
        if (wasBeatMixing != beatMixing) mirroredItem = null
        if (!enabled) {
            stopTicker()
            if (engine.isFading) cancelFade()
        } else if (primary.playWhenReady) {
            startTicker()
            mirrorCurrentItem()
        }
    }

    private fun tick() {
        if (!enabled) return
        if (engine.isFading && !primary.playWhenReady) {
            cancelFade()
            return
        }
        if (handingBack) {
            finishHandbackIfReady()
            return
        }
        if (!engine.isFading && !primary.isPlaying) return
        if (beatMixing) drivePreRoll()
        if (engine.isFading && incomingOnSecondary && !alignmentChecked) checkBeatAlignment()
        val action = engine.tick(
            nowMs = SystemClock.elapsedRealtime(),
            positionMs = primary.currentPosition,
            durationMs = primary.duration,
            // With repeat-one the "next" item is the same song, which must not be crossfaded
            // into itself.
            hasNext = primary.hasNextMediaItem() && primary.repeatMode != Player.REPEAT_MODE_ONE,
            isPlaying = primary.isPlaying,
            enabled = enabled,
            configuredFadeMs = fadeLengthNow()
        )
        when (action) {
            is CrossfadeEngine.Action.Start -> beginFade(action.fadeMs)
            is CrossfadeEngine.Action.Ramp -> {
                // Which player carries which song depends on how the fade was started, so the
                // engine's two gains are handed out to match rather than by name: the ending song
                // gets the fade-out, the starting one the fade-in.
                if (incomingOnSecondary) {
                    primary.setVolume(action.primaryGain)
                    secondary?.setVolume(action.secondaryGain)
                } else {
                    primary.setVolume(action.secondaryGain)
                    secondary?.setVolume(action.primaryGain)
                }
                driveBassSwap()
            }

            CrossfadeEngine.Action.Finish -> endFade()
            CrossfadeEngine.Action.None -> Unit
        }
    }

    private fun beginFade(fadeLengthMs: Long) {
        val p = secondaryPlayer()
        if (p == null) {
            // The second player is still being built. Let the song change on its own rather than
            // hold the transition; the next handover gets the fade.
            engine.reset()
            return
        }
        if (p.mediaItemCount == 0) {
            engine.reset()
            return
        }
        if (beatMixing && preRollAt != 0L && p.isPlaying) {
            // The incoming song is already running on the second player, silently, on the beat.
            // Nothing is switched here: the fade is the two levels moving, the ending song on the
            // primary and the incoming one on the secondary.
            primary.setVolume(1f)
            // The incoming song keeps running at the speed the pre-roll set: that is the tempo
            // match, and undoing it here is what kept the two tempos apart for the whole fade.
            p.playbackParameters = PlaybackParameters(tempoMatchRatio(), 1f)
            fadeStartedAt = SystemClock.elapsedRealtime()
            fadeLengthNowMs = fadeLengthMs.coerceAtLeast(1L)
            incomingOnSecondary = true
            alignmentChecked = false
            alignmentSamples.clear()
            Log.i(TAG, "beat mix: fading into the song already running on the second player")
            return
        }
        incomingOnSecondary = false
        fadeStartedAt = SystemClock.elapsedRealtime()
        fadeLengthNowMs = fadeLengthMs.coerceAtLeast(1L)
        val position = primary.currentPosition
        // The ending song carries on at full on the secondary player, which is the one that fades
        // out; the primary goes to the song that is starting and comes up from silence.
        p.setVolume(1f)
        p.seekTo(position)
        p.play()
        primary.setVolume(0f)

        // Beat mixing, when both tracks have a beat grid: the fade becomes a whole number of beats
        // of the song that is ending, and the incoming song starts at the offset that puts its own
        // beats on that grid, so the two run beat on beat instead of drifting past each other.
        var usedFadeMs = fadeLengthMs
        var incomingSkipMs = 0L
        if (beatMixing) {
            val outgoing = primary.currentMediaItem?.localConfiguration?.uri?.let { TempoProbe.cached(it) }
            val incoming = nextItem()?.localConfiguration?.uri?.let { TempoProbe.cached(it) }
            if (outgoing != null && incoming != null && outgoing.isUsable() && incoming.isUsable()) {
                val beats = Math.round(fadeLengthMs / outgoing.beatIntervalMs).toInt().coerceIn(2, 16)
                usedFadeMs = Math.round(beats * outgoing.beatIntervalMs)
                engine.overrideFadeLength(usedFadeMs)
                // Where the ending song's beat line is at this moment, and where the incoming
                // song's first beat sits inside its own: starting it that far in puts its beats on
                // the same line, so the two run beat on beat.
                incomingSkipMs = engine.beatMixSkipMs(
                    positionMs = position,
                    outgoingFirstBeatMs = outgoing.firstBeatMs,
                    incomingFirstBeatMs = incoming.firstBeatMs,
                    intervalMs = outgoing.beatIntervalMs
                )
                if (tempoMatch) {
                    // The two songs only stay together for the length of the fade if they are going
                    // at the same tempo: a 120 BPM song into a 128 BPM one drifts a whole beat apart
                    // in under eight beats. The incoming song is played at the ending song's tempo
                    // for the fade, with the pitch left alone so it keeps its key.
                    val ratio = (outgoing.bpm / incoming.bpm).coerceIn(0.90, 1.10).toFloat()
                    primary.playbackParameters = PlaybackParameters(ratio, 1f)
                    Log.i(
                        TAG,
                        "tempo match: incoming at ${String.format(java.util.Locale.ROOT, "%.3f", ratio)}x " +
                                "so ${incoming.bpm} BPM runs at ${outgoing.bpm} BPM"
                    )
                }
                Log.i(
                    TAG,
                    "beat mix: ${outgoing.bpm} into ${incoming.bpm} BPM, $beats beats " +
                            "(${usedFadeMs} ms), incoming starts ${incomingSkipMs} ms in " +
                            "(ending song ${position - outgoing.beatNear(position)} ms past its beat, " +
                            "incoming first beat at ${incoming.firstBeatMs} ms)"
                )
            }
        }

        if (primary.hasNextMediaItem() && primary.repeatMode != Player.REPEAT_MODE_ONE) {
            primary.seekToNextMediaItem()
            if (incomingSkipMs > 0) primary.seekTo(incomingSkipMs)
        }
        if (!primary.playWhenReady) primary.play()
        Log.i(TAG, "crossfade started at $position ms, ${usedFadeMs} ms long")
    }

    /**
     * The ending song loses its lows as the mix goes on, so the two kick drums never land together.
     * Which player is which depends on how the fade was started, so the amounts are handed out the
     * same way the gains are.
     */
    private fun driveBassSwap() {
        if (!bassSwap) {
            primaryBass.amount = 0f
            secondaryBass.amount = 0f
            return
        }
        val progress = ((SystemClock.elapsedRealtime() - fadeStartedAt).toFloat() /
                fadeLengthNowMs.toFloat()).coerceIn(0f, 1f)
        if (incomingOnSecondary) {
            primaryBass.amount = progress
            secondaryBass.amount = 0f
        } else {
            secondaryBass.amount = progress
            primaryBass.amount = 0f
        }
    }

    private fun endFade() {
        primaryBass.amount = 0f
        secondaryBass.amount = 0f
        secondary?.playbackParameters = PlaybackParameters(1f)
        // The mix is over: the song that came in plays at its own tempo from here on.
        primary.playbackParameters = PlaybackParameters(1f)
        val fromPreRoll = preRollAt != 0L
        preRollAt = 0L
        val p = secondary
        if (fromPreRoll && p != null && p.isPlaying && primary.hasNextMediaItem() &&
            primary.repeatMode != Player.REPEAT_MODE_ONE
        ) {
            startHandback(p)
            return
        }
        p?.let {
            it.pause()
            it.setVolume(0f)
        }
        incomingOnSecondary = false
        primary.setVolume(1f)
        mirroredItem = null
        mirrorCurrentItem()
        Log.i(TAG, "crossfade finished")
    }

    /**
     * Hands the song the second player is playing back to the primary.
     *
     * The primary is the player the media session and the queue belong to, so the song has to end
     * up there. It is sent to the same song at the same position, muted, and the second player
     * keeps playing until the primary is really producing that audio; only then do the levels swap.
     * That way the delay a player takes to start is covered by the other one instead of being
     * heard.
     */
    private fun startHandback(p: ExoPlayer) {
        val position = p.currentPosition
        handingBack = true
        handbackAt = SystemClock.elapsedRealtime()
        handbackResought = 0
        primary.setVolume(0f)
        primary.seekToNextMediaItem()
        primary.seekTo(position)
        if (!primary.playWhenReady) primary.play()
        Log.i(TAG, "beat mix hand-back: the main player takes the song at $position ms")
    }

    private fun finishHandbackIfReady() {
        val p = secondary
        val elapsed = SystemClock.elapsedRealtime() - handbackAt
        if (p == null) {
            handingBack = false
            primary.setVolume(1f)
            return
        }
        val theirs = p.currentPosition
        val mine = primary.currentPosition
        val together = primary.isPlaying && Math.abs(mine - theirs) <= HANDBACK_CLOSE_MS
        if (!together && elapsed < HANDBACK_GIVE_UP_MS) {
            // The main player is still starting. Ask again for where the song has got to, rather
            // than leaving it where it was when the hand-over began.
            if (handbackResought < HANDBACK_RESEEKS &&
                elapsed >= HANDBACK_RESEEK_MS * (handbackResought + 1)
            ) {
                handbackResought++
                primary.seekTo(theirs)
                Log.i(TAG, "beat mix hand-back: the main player was not up yet, asked for $theirs ms")
            }
            return
        }
        primary.setVolume(1f)
        p.pause()
        p.setVolume(0f)
        handingBack = false
        mirroredItem = null
        mirrorCurrentItem()
        Log.i(
            TAG,
            "beat mix hand-back done: ${Math.abs(mine - theirs)} ms apart after $elapsed ms" +
                    if (together) "" else " (gave up waiting)"
        )
    }

    private fun cancelFade() {
        engine.reset()
        preRollAt = 0L
        handingBack = false
        incomingOnSecondary = false
        secondary?.let {
            it.pause()
            it.setVolume(0f)
        }
        primary.setVolume(1f)
        mirroredItem = null
        mirrorCurrentItem()
    }

    /** The item after the one playing, or null at the end of the queue. */
    private fun nextItem(): MediaItem? {
        val index = primary.nextMediaItemIndex
        if (index == androidx.media3.common.C.INDEX_UNSET) return null
        if (index < 0 || index >= primary.mediaItemCount) return null
        return primary.getMediaItemAt(index)
    }

    /**
     * Keeps the silent secondary player ready.
     *
     * A plain crossfade wants the song that is playing, so its tail can start at once; beat mixing
     * wants the song that comes next, so it can be running before the fade begins.
     */
    private fun mirrorCurrentItem() {
        if (!enabled) return
        val item = (if (beatMixing) nextItem() else primary.currentMediaItem) ?: return
        if (mirroredItem == item) return
        val p = secondaryPlayer() ?: return
        p.setMediaItem(item)
        p.setVolume(0f)
        p.prepare()
        mirroredItem = item
        // Read the tempos while the songs play, so the transition has them when it needs them: the
        // one playing, which the fade has to land on, and the one coming, which has to be moved
        // onto it.
        if (beatMixing) {
            primary.currentMediaItem?.localConfiguration?.uri?.let { TempoProbe.prefetch(context, it) }
            item.localConfiguration?.uri?.let { TempoProbe.prefetch(context, it) }
        }
    }

    /**
     * Reads where the two songs are on the beat, once, while both are playing.
     *
     * This is the measurement the mix is judged by. Both positions are read in the same tick from
     * the players' own audio clocks, so the two songs are on one clock and the difference between
     * their beats is what a listener would hear. An audio capture cannot do this on an emulator: it
     * mixes the two players by wall clock, which puts their streams up to a second apart, and it
     * taps the audio before the volume is applied, so it cannot see the fade at all.
     */
    private fun checkBeatAlignment() {
        val p = secondary ?: return
        val outgoing = gridOf(primary.currentMediaItem) ?: return
        val incoming = gridOf(nextItem()) ?: return
        if (!outgoing.isUsable() || !incoming.isUsable()) return
        val interval = outgoing.beatIntervalMs
        val outgoingPhase = normalizeSigned(primary.currentPosition.toDouble() - outgoing.firstBeatMs, interval)
        val incomingPhase = normalizeSigned(p.currentPosition.toDouble() - incoming.firstBeatMs, interval)
        // One reading is as coarse as the players' position updates, so the answer is the middle of
        // a handful of them taken over the first quarter of a second of the fade.
        alignmentSamples.add(normalizeSigned(incomingPhase - outgoingPhase, interval))
        if (alignmentSamples.size < ALIGNMENT_SAMPLES) return
        val sorted = alignmentSamples.sorted()
        val median = sorted[sorted.size / 2]
        val spread = sorted.last() - sorted.first()
        alignmentChecked = true
        Log.i(
            TAG,
            "beat mix check: the two songs are ${Math.round(median)} ms apart on the beat " +
                    "(readings spread ${Math.round(spread)} ms, ending song at " +
                    "${primary.currentPosition} ms, incoming at ${p.currentPosition} ms)"
        )
    }

    private fun gridOf(item: MediaItem?): BeatGrid? =
        item?.localConfiguration?.uri?.let { TempoProbe.cached(it) }

    /**
     * The fade length to use right now: a whole number of beats of the ending song when beat
     * mixing has a grid for it, so the fade begins and ends on a beat.
     */
    private fun fadeLengthNow(): Long {
        if (!beatMixing) return fadeMs
        val outgoing = gridOf(primary.currentMediaItem) ?: return fadeMs
        if (!outgoing.isUsable()) return fadeMs
        val beats = Math.round(fadeMs / outgoing.beatIntervalMs).toInt().coerceIn(2, 16)
        return Math.round(beats * outgoing.beatIntervalMs)
    }

    /** Signed distance from a grid, in -interval/2 .. interval/2. */
    private fun normalizeSigned(valueMs: Double, intervalMs: Double): Double {
        if (intervalMs <= 0.0) return 0.0
        var value = valueMs % intervalMs
        if (value > intervalMs / 2.0) value -= intervalMs
        if (value < -intervalMs / 2.0) value += intervalMs
        return value
    }

    /**
     * Runs the incoming song silently ahead of the fade, on the beat.
     *
     * A player's audio starts a fraction of a second after it is told to play, and that is exactly
     * how far off the beat the incoming song's first bar would be if it were started at the fade.
     * Starting it early spends that delay while it is still silent. What is left is measured here
     * from the player's own position: where it will be when the fade begins, against where the beat
     * grid says it should be, and the difference is taken out with one more silent seek.
     */
    private fun drivePreRoll() {
        if (!primary.isPlaying) return
        val duration = primary.duration
        if (duration <= 0) return
        if (!primary.hasNextMediaItem() || primary.repeatMode == Player.REPEAT_MODE_ONE) {
            if (preRollAt != 0L) abortPreRoll()
            return
        }
        val fade = engine.fadeLengthFor(fadeLengthNow(), duration)
        if (fade < CrossfadeEngine.MIN_FADE_MS) return
        val fadeStart = duration - fade
        val position = primary.currentPosition
        if (position < fadeStart - PRE_ROLL_MS || position >= fadeStart) {
            if (preRollAt != 0L && position < fadeStart - PRE_ROLL_MS) abortPreRoll()
            return
        }
        if (preRollAt == 0L) startPreRoll(fadeStart) else correctPreRoll(fadeStart, position)
    }

    /**
     * The speed the incoming song has to run at so its beats stay with the ending song's.
     *
     * A 120 BPM song into a 128 BPM one drifts a whole beat apart in under eight beats, which is
     * shorter than a fade, so without this the two cannot be mixed at all. 1.0 when the switch is
     * off or when either song has no beat grid yet.
     */
    private fun tempoMatchRatio(): Float {
        if (!tempoMatch) return 1f
        val outgoing = gridOf(primary.currentMediaItem) ?: return 1f
        val incoming = gridOf(nextItem()) ?: return 1f
        if (!outgoing.isUsable() || !incoming.isUsable()) return 1f
        return (outgoing.bpm / incoming.bpm).coerceIn(0.90, 1.10).toFloat()
    }

    private fun startPreRoll(fadeStartMs: Long) {
        val p = secondaryPlayer() ?: return
        if (p.mediaItemCount == 0 || mirroredItem == null) return
        val outgoing = gridOf(primary.currentMediaItem)
        val incoming = gridOf(nextItem())
        preRollIntervalMs = outgoing?.beatIntervalMs ?: 0.0
        preRollSkipMs = if (outgoing != null && incoming != null && outgoing.isUsable() &&
            incoming.isUsable()
        ) {
            engine.beatMixSkipMs(
                positionMs = fadeStartMs,
                outgoingFirstBeatMs = outgoing.firstBeatMs,
                incomingFirstBeatMs = incoming.firstBeatMs,
                intervalMs = outgoing.beatIntervalMs
            )
        } else {
            0L
        }
        p.setVolume(0f)
        p.seekTo(preRollSkipMs)
        val ratio = tempoMatchRatio()
        if (ratio != 1f) {
            // The pitch is left where it is: the song is the same song, only its beats are moved
            // onto the ending song's.
            p.playbackParameters = PlaybackParameters(ratio, 1f)
            Log.i(
                TAG,
                "tempo match: incoming at ${String.format(java.util.Locale.ROOT, "%.3f", ratio)}x " +
                        "so ${incoming?.bpm ?: 0} BPM runs at ${outgoing?.bpm ?: 0} BPM"
            )
        }
        p.play()
        preRollAt = SystemClock.elapsedRealtime()
        segmentAt = preRollAt
        segmentFromMs = preRollSkipMs
        Log.i(
            TAG,
            "beat mix pre-roll: the next song starts at $preRollSkipMs ms, the fade at $fadeStartMs ms"
        )
    }

    /**
     * Slides the incoming song onto the beat while it is still silent, by running it a little fast
     * or slow for the rest of the pre-roll.
     *
     * A seek would do it in one go, but a seek costs the player its buffer and it starts again a
     * few hundred milliseconds late, which is the very thing this is fixing. Speed costs nothing:
     * the player keeps playing, the change is inaudible because nobody can hear this song yet, and
     * the last measurement before the fade says whether it worked.
     */
    private fun correctPreRoll(fadeStartMs: Long, positionMs: Long) {
        val p = secondary ?: return
        if (preRollIntervalMs <= 0.0) return
        if (!p.isPlaying) return
        val remaining = fadeStartMs - positionMs
        if (remaining < MIN_NUDGE_LEFT_MS) return
        val reached = p.currentPosition
        if (reached <= segmentFromMs) return
        // Where the song will be when the fade begins if it keeps running as it is, against where
        // the beat grid says it has to be.
        val predicted = reached + remaining
        val error = normalizeSigned(predicted.toDouble() - preRollSkipMs, preRollIntervalMs)
        // The nudge rides on top of the tempo match: the speed the song would need to land on the
        // beat is measured around the speed that keeps its tempo with the ending song's.
        val base = tempoMatchRatio().toDouble()
        val wanted = if (Math.abs(error) <= PRE_ROLL_TOLERANCE_MS) {
            base
        } else {
            (base * (1.0 - error / remaining))
                .coerceIn(MIN_PRE_ROLL_SPEED, MAX_PRE_ROLL_SPEED)
        }
        if (Math.abs(p.playbackParameters.speed - wanted) > 0.004f) {
            p.playbackParameters = PlaybackParameters(wanted.toFloat())
            Log.i(
                TAG,
                "beat mix pre-roll: the next song would be ${Math.round(error)} ms off the beat, " +
                        "running it at ${"%.2f".format(wanted)}x to land on it"
            )
        }
    }

    private fun abortPreRoll() {
        preRollAt = 0L
        secondary?.let {
            it.playbackParameters = PlaybackParameters(1f)
            it.pause()
            it.setVolume(0f)
        }
        mirroredItem = null
        mirrorCurrentItem()
    }

    /**
     * The second player, built on first use.
     *
     * It has to be built on the thread that calls it, because an ExoPlayer only accepts calls from
     * the looper it was created on. Every call here comes from the main thread (the ticker and the
     * player listeners), so it is built here too; its playback thread is the service's existing
     * one, so the audio work still happens off the main thread.
     */
    private fun secondaryPlayer(): ExoPlayer? {
        secondary?.let { return it }
        val built = try {
            createSecondary()
        } catch (e: RuntimeException) {
            Log.e(TAG, "could not build the fade player", e)
            return null
        }
        secondary = built
        return built
    }

    private fun releaseSecondary() {
        secondary?.release()
        secondary = null
        mirroredItem = null
    }

    private fun startTicker() {
        if (running) return
        running = true
        handler.post(ticker)
    }

    private fun stopTicker() {
        running = false
        handler.removeCallbacks(ticker)
    }
}
