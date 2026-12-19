/*
 *     Copyright (C) 2024 nift4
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

package io.github.rahul482694.gramophone.ui.components

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.preference.PreferenceManager
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.GramophonePlaybackService
import io.github.rahul482694.gramophone.logic.getBooleanStrict
import io.github.rahul482694.gramophone.logic.ui.MyRecyclerView
import io.github.rahul482694.gramophone.logic.utils.SemanticLyrics
import io.github.rahul482694.gramophone.ui.MainActivity
import io.github.rahul482694.gramophone.ui.MediaControllerViewModel
import kotlin.math.max
import androidx.core.view.isVisible
import io.github.rahul482694.gramophone.logic.dpToPx
import io.github.rahul482694.gramophone.logic.fadOutAnimation
import io.github.rahul482694.gramophone.logic.updateMargin

class LyricsView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs),
    SharedPreferences.OnSharedPreferenceChangeListener {


    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private var recyclerView: MyRecyclerView? = null
    private var newView: NewLyricsView? = null
    private val adapter
        get() = recyclerView?.adapter as LegacyLyricsAdapter?
    var defaultTextColor = 0
        private set
    var highlightTextColor = 0
        private set
    var highlightTlTextColor = 0
        private set
    private var lyrics: SemanticLyrics? = null
    /**
     * The player sheet this page belongs to. Found by walking up the tree rather than by a fixed
     * number of parents: the page now sits inside the layout that carries its header, so the sheet
     * is not always two levels up.
     */
    private val fullPlayer: FullBottomSheet? by lazy {
        var view: android.view.View? = this
        while (view != null && view !is FullBottomSheet) view = view.parent as? android.view.View
        view as? FullBottomSheet
    }

    init {
        ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
            val myInsets = insets.getInsets(
                WindowInsetsCompat.Type.systemBars()
                        or WindowInsetsCompat.Type.displayCutout()
            )
            // The page around these words carries the track and artist above them and takes the
            // top inset itself, so adding it here too left a blank band under the header.
            v.setPadding(myInsets.left, 0, myInsets.right, myInsets.bottom)
            return@setOnApplyWindowInsetsListener WindowInsetsCompat.Builder(insets)
                .setInsets(
                    WindowInsetsCompat.Type.systemBars()
                            or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
                )
                .setInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.systemBars()
                            or WindowInsetsCompat.Type.displayCutout(), Insets.NONE
                )
                .build()
        }
        createView()
    }

    private fun createView() {
        removeAllViews()
        val oldPaddingTop = newView?.paddingTop ?: recyclerView?.paddingTop ?: 0
        val oldPaddingBottom = newView?.paddingBottom ?: recyclerView?.paddingBottom ?: 0
        val oldPaddingLeft = newView?.paddingLeft ?: recyclerView?.paddingLeft ?: 0
        val oldPaddingRight = newView?.paddingRight ?: recyclerView?.paddingRight ?: 0
        adapter?.callback?.destroy()
        newView?.instance?.destroy()
        recyclerView = null
        newView = null
        val cb = object : NewLyricsView.Callbacks, Player.Listener, LifecycleOwner {
            private var waitingForSeek = 0
            private var waitingForSeekPos = 0uL
            override val lifecycle = LifecycleRegistry(this)

            /**
             * The page belongs to the track it was opened on. This listener is the lyrics view's
             * own, so it knows whether *this* page is the one on screen, which the player sheet's
             * copy of the view could not tell: that one read as not visible while this page was
             * plainly showing, and so never put itself away.
             */
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (this@LyricsView.isVisible && this@LyricsView.alpha == 1f) {
                    android.util.Log.d("LyricsPage", "this page puts itself away: track changed")
                    this@LyricsView.fadOutAnimation(FullBottomSheet.LYRIC_FADE_TRANSITION_SEC)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED &&
                    this@LyricsView.isVisible && this@LyricsView.alpha == 1f
                ) {
                    android.util.Log.d("LyricsPage", "this page puts itself away: playback ended")
                    this@LyricsView.fadOutAnimation(FullBottomSheet.LYRIC_FADE_TRANSITION_SEC)
                }
            }

            init {
                lifecycle.currentState = Lifecycle.State.CREATED
                (context as MainActivity).controllerViewModel.addRecreationalPlayerListener(
                    lifecycle, this) {}
            }

            // TODO https://github.com/androidx/media/issues/1578
            override fun getCurrentPosition(): ULong =
                if (waitingForSeek > 0) waitingForSeekPos else
                GramophonePlaybackService.instanceForWidgetAndLyricsOnly
                    ?.endedWorkaroundPlayer?.currentPosition?.toULong()
                    ?: (context as MainActivity).getPlayer()?.currentPosition?.toULong() ?: 0uL

            override fun isPlaying() = (context as MainActivity).getPlayer()?.isPlaying == true

            override fun seekTo(position: ULong) {
                // TODO: call handleSeek from onPositionDiscontinuity once there is a synchronized
                //  way of getting position (ie not relying on ExoPlayer and MediaController both
                //  anymore) - we can't call handleSeek a single frame too early or late from
                //  changing getCurrentPosition() or there are visible glitches
                newView?.handleSeek(getCurrentPosition(), position)
                waitingForSeek = max(0, waitingForSeek) + 1
                waitingForSeekPos = position
                (GramophonePlaybackService.instanceForWidgetAndLyricsOnly?.endedWorkaroundPlayer
                    ?: (context as MainActivity).getPlayer())?.seekTo(position.toLong())
            }

            override fun setPlayWhenReady(play: Boolean) {
                (context as MainActivity).getPlayer()?.playWhenReady = play
            }

            override fun speed(): Float {
                return (context as MainActivity).getPlayer()?.playbackParameters?.speed ?: 1f
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: @Player.DiscontinuityReason Int
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    waitingForSeek--
                }
            }

            override fun destroy() {
                lifecycle.currentState = Lifecycle.State.DESTROYED
            }
        }
        if (prefs.getBooleanStrict("lyric_ui_v2", true)) {
            inflate(context, R.layout.lyric_view_v2, this)
            newView = findViewById(R.id.lyric_view)!!
            newView!!.setPadding(oldPaddingLeft, oldPaddingTop, oldPaddingRight, oldPaddingBottom)
            newView!!.instance = cb
            newView!!.updateTextColor(
                defaultTextColor, highlightTextColor, highlightTlTextColor
            )
            newView!!.updateLyrics(lyrics)
        } else {
            inflate(context, R.layout.lyric_view, this)
            recyclerView = findViewById(R.id.recycler_view)
            recyclerView?.setPadding(
                oldPaddingLeft,
                oldPaddingTop,
                oldPaddingRight,
                oldPaddingBottom
            )
            recyclerView!!.adapter = LegacyLyricsAdapter(context).also {
                it.updateTextColor(defaultTextColor, highlightTextColor)
            }
            recyclerView!!.addItemDecoration(LyricPaddingDecoration(context))
            adapter!!.callback = cb
            adapter!!.updateLyrics(lyrics)
        }
    }

    /**
     * Scrolling up past the top of the lyrics puts the page away.
     *
     * A tap was the first way out of this page, and it collided with tapping a lyric line to jump to
     * that verse, which he uses. A pull past the top cannot collide with anything: it only happens
     * when the lyrics are already at their first line and the finger keeps going down, which is the
     * gesture a person makes when they want to leave a page that has nowhere left to scroll.
     */
    private var pullStartY = 0f
    private var pulling = false

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (!isVisible || alpha < 1f) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                pullStartY = ev.y
                pulling = !canScrollUp(this)
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (pulling && ev.y - pullStartY > 64.dpToPx(context)) {
                    android.util.Log.d("LyricsPage", "pulled past the top, putting the page away")
                    pulling = false
                    dismissPage()
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP,
            android.view.MotionEvent.ACTION_CANCEL -> pulling = false
        }
        return super.onInterceptTouchEvent(ev)
    }

    /** True when something inside the page can still scroll towards its own beginning. */
    private fun canScrollUp(view: android.view.View): Boolean {
        if (view.canScrollVertically(-1)) return true
        if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) {
                if (canScrollUp(view.getChildAt(index))) return true
            }
        }
        return false
    }

    /**
     * The header above the words belongs to the page, not to the player: it carries the same
     * visibility as the words, so nothing of the page is drawn over the player sheet when the page
     * is closed. It is opaque, which is what stops the sheet's own buttons showing through it.
     */
    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) {
            lyricHeader?.visibility = visibility
        }
    }

    private val lyricHeader: android.view.View?
        get() = (parent as? android.view.ViewGroup)?.findViewById(R.id.lyric_header)

    /** Puts the page away and hands the player back. Called by a pull past the top and by a track change. */
    fun dismissPage() {
        if (!isVisible) return
        android.util.Log.d("LyricsPage", "putting the page away")
        fadOutAnimation(FullBottomSheet.LYRIC_FADE_TRANSITION_SEC)
    }

    private fun updateFullPlayerVisibility() {
        val player = fullPlayer ?: return
        player.visibilityDueToLyrics = if (isVisible && alpha == 1f && scaleX == 1f &&
            scaleY == 1f && translationX == 0f && translationY == 0f && !hasTransientState())
                GONE else VISIBLE
    }

    override fun setHasTransientState(hasTransientState: Boolean) {
        super.setHasTransientState(hasTransientState)
        updateFullPlayerVisibility()
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        updateFullPlayerVisibility()
    }

    override fun setAlpha(alpha: Float) {
        super.setAlpha(alpha)
        updateFullPlayerVisibility()
    }

    override fun setScaleX(scaleX: Float) {
        super.setScaleX(scaleX)
        updateFullPlayerVisibility()
    }

    override fun setScaleY(scaleY: Float) {
        super.setScaleY(scaleY)
        updateFullPlayerVisibility()
    }

    override fun setTranslationX(translationX: Float) {
        super.setTranslationX(translationX)
        updateFullPlayerVisibility()
    }

    override fun setTranslationY(translationY: Float) {
        super.setTranslationY(translationY)
        updateFullPlayerVisibility()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        prefs.registerOnSharedPreferenceChangeListener(this)
        adapter?.updateLyricStatus()
        updateFullPlayerVisibility()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        prefs.unregisterOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == "lyric_center" || key == "lyric_bold")
            adapter?.onPrefsChanged()
        if (key == "lyric_center" || key == "lyric_bold" || key == "lyric_no_animation" ||
            key == "translation_auto_word" || key == "lyric_text_size"
        )
            newView?.onPrefsChanged(key)
        else if (key == "lyric_ui_v2")
            createView()
    }

    /** The track this page was opened on, so a change under it can be noticed without any listener. */
    private var openedForMediaId: String? = null

    fun updateLyricPositionFromPlaybackPos() {
        adapter?.updateLyricPositionFromPlaybackPos()
        newView?.updateLyricPositionFromPlaybackPos()
        // The page is told the playback position every frame, which is the one thing that reaches it
        // reliably. Comparing the track it was opened on with the one playing now needs no listener,
        // no window and no reference from the sheet: if they differ, the page is about a song that is
        // no longer playing, and it hands the player back.
        val current = (context as? MainActivity)?.getPlayer()?.currentMediaItem?.mediaId
        if (!isVisible) {
            openedForMediaId = null
            return
        }
        if (current == null) return
        val opened = openedForMediaId
        if (opened == null) {
            openedForMediaId = current
        } else if (opened != current) {
            android.util.Log.d("LyricsPage", "the track changed under the page ($opened -> $current)")
            openedForMediaId = current
            dismissPage()
        }
    }

    fun updateLyrics(parsedLyrics: SemanticLyrics?) {
        lyrics = parsedLyrics
        adapter?.updateLyrics(lyrics)
        newView?.updateLyrics(lyrics)
    }

    override fun setPadding(left: Int, top: Int, right: Int, bottom: Int) {
        recyclerView?.setPadding(left, top, right, bottom)
        newView?.setPadding(left, top, right, bottom)
    }

    fun updateTextColor(
        newColor: Int, newHighlightColor: Int, newHighlightTlColor: Int
    ) {
        defaultTextColor = newColor
        highlightTextColor = newHighlightColor
        highlightTlTextColor = newHighlightTlColor
        adapter?.updateTextColor(defaultTextColor, highlightTextColor)
        newView?.updateTextColor(
            defaultTextColor, highlightTextColor, highlightTlTextColor
        )
    }

    fun updateTextColor(newColor: Int) {
        defaultTextColor = newColor
        adapter?.updateTextColor(defaultTextColor, highlightTextColor)
        newView?.updateTextColor(defaultTextColor)
    }

    fun updateHighlightColor(newHighlightColor: Int) {
        highlightTextColor = newHighlightColor
        adapter?.updateTextColor(defaultTextColor, highlightTextColor)
        newView?.updateHighlightColor(highlightTextColor)
    }

    fun updateHighlightTlColor(newHighlightTlColor: Int) {
        highlightTlTextColor = newHighlightTlColor
        newView?.updateHighlightTlColor(highlightTlTextColor)
    }
}
