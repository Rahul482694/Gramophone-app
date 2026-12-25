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

package io.github.rahul482694.gramophone.ui

import android.content.ComponentName
import android.content.Context
import io.github.rahul482694.gramophone.logic.enableEdgeToEdgeProperly
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.common.util.concurrent.ListenableFuture
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.GramophonePlaybackService
import io.github.rahul482694.gramophone.logic.ui.BaseActivity
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudBrowser
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudEntry
import io.github.rahul482694.gramophone.logic.utils.cloud.CloudSection
import kotlinx.coroutines.launch

/**
 * His drives, the way a file manager shows them: one list, every drive stacked in it, each row
 * saying which drive it came from.
 *
 * He asked for this in his own words: a Cloud drive thing in Folders, opening a list of all the
 * folders, a small label on each row naming the source, and scrolling from one drive straight into
 * the next. A folder opens in place, the back arrow walks back up, and a track plays straight from
 * the drive with the app's own player, so nothing about playback differs from the phone's own music.
 */
class CloudDriveActivity : BaseActivity() {

    companion object {
        private const val KEY_ACCOUNT = "cloud_account"
        private const val KEY_FOLDER = "cloud_folder"
        private const val KEY_FOLDER_NAME = "cloud_folder_name"

        fun intent(context: Context): Intent = Intent(context, CloudDriveActivity::class.java)
    }

    private var browserFuture: ListenableFuture<MediaBrowser>? = null
    private var listening = false
    private val adapter = CloudDriveAdapter(
        onOpenFolder = { entry -> openFolder(entry) },
        onPlayTrack = { entry, section -> play(entry, section) }
    )
    private var sections: List<CloudSection> = emptyList()
    private lateinit var nowPlaying: View
    private var cardBrowser: MediaController? = null
    private var accountId: String? = null
    private var folderId: String? = null
    private var folderName: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Every other screen in the app draws edge to edge with the light bars; this one was left
        // with the platform's dark bars, which made it look like another app's window.
        enableEdgeToEdgeProperly()
        setContentView(R.layout.activity_cloud_files)
        val toolbar = findViewById<MaterialToolbar>(R.id.topAppBar)
        toolbar.setNavigationOnClickListener { goBack() }
        val list = findViewById<RecyclerView>(R.id.cloudfiles)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        // The list runs to the bottom of the window now, so it keeps the navigation bar's height as
        // padding and the last row can be scrolled clear of it.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(list) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            v.setPadding(
                v.paddingLeft,
                v.paddingTop,
                v.paddingRight,
                bars.bottom + (24 * resources.displayMetrics.density).toInt()
            )
            insets
        }
        accountId = savedInstanceState?.getString(KEY_ACCOUNT)
        folderId = savedInstanceState?.getString(KEY_FOLDER)
        folderName = savedInstanceState?.getString(KEY_FOLDER_NAME)
        nowPlaying = findViewById(R.id.cloud_now_playing)
        // The card sits at the bottom of the window, so it keeps the navigation bar's height as
        // padding; the base padding is read once so a second insets pass cannot stack up.
        val cardPaddingBottom = nowPlaying.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(nowPlaying) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, cardPaddingBottom + bars.bottom)
            insets
        }
        nowPlaying.setOnClickListener { openPlayer() }
        findViewById<MaterialButton>(R.id.cloud_now_playing_toggle).setOnClickListener {
            val browser = cardBrowser ?: return@setOnClickListener
            if (browser.isPlaying) browser.pause() else browser.play()
        }
        installBack()
        load()
    }

    /**
     * The card the drive screen was missing. It reads the same player the rows play into, so a tap
     * that starts a track shows what is playing without leaving this screen. It is connected after
     * the list has loaded, for the same reason the player is connected on the tap and not at open.
     */
    private fun connectCard() {
        if (cardBrowser != null) return
        val future = browser()
        future.addListener({
            val browser: MediaController = try {
                future.get()
            } catch (e: Exception) {
                Log.w("CloudPlay", "the player did not connect for the card", e)
                return@addListener
            }
            cardBrowser = browser
            browser.addListener(cardListener)
            refreshCard()
        }, ContextCompat.getMainExecutor(this))
    }

    private val cardListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = refreshCard()
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = refreshCard()
        override fun onPlaybackStateChanged(playbackState: Int) = refreshCard()
        override fun onIsPlayingChanged(isPlaying: Boolean) = refreshCard()
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) = refreshCard()
    }

    private fun refreshCard() {
        val browser = cardBrowser ?: return
        val item = browser.currentMediaItem
        if (item == null || browser.mediaItemCount == 0) {
            nowPlaying.visibility = View.GONE
            return
        }
        nowPlaying.visibility = View.VISIBLE
        findViewById<TextView>(R.id.cloud_now_playing_title).text =
            item.mediaMetadata.title ?: getString(R.string.cloud_drive)
        findViewById<TextView>(R.id.cloud_now_playing_subtitle).text =
            item.mediaMetadata.artist ?: getString(R.string.cloud_drive)
        val playing = browser.isPlaying
        val toggle = findViewById<MaterialButton>(R.id.cloud_now_playing_toggle)
        toggle.setIconResource(if (playing) R.drawable.ic_pause_filled else R.drawable.ic_play_arrow)
        toggle.contentDescription =
            getString(if (playing) R.string.cloud_now_playing_pause else R.string.play)
    }

    /** The full player lives in the main window, so the card hands the tap over to it. */
    private fun openPlayer() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        accountId?.let { outState.putString(KEY_ACCOUNT, it) }
        folderId?.let { outState.putString(KEY_FOLDER, it) }
        folderName?.let { outState.putString(KEY_FOLDER_NAME, it) }
    }

    private fun load() {
        val status = findViewById<TextView>(R.id.cloudfiles_status)
        findViewById<MaterialToolbar>(R.id.topAppBar).title =
            folderName ?: getString(R.string.cloud_drive)
        status.visibility = View.VISIBLE
        status.text = getString(R.string.cloud_drive_loading)
        val prefs = PreferenceManager.getDefaultSharedPreferences(this)
        val account = accountId
        val folder = folderId
        lifecycleScope.launch {
            val loaded: List<CloudSection> = if (account != null && folder != null) {
                listOfNotNull(CloudBrowser.folder(this@CloudDriveActivity, prefs, account, folder, folderName.orEmpty()))
            } else {
                CloudBrowser.roots(this@CloudDriveActivity, prefs)
            }
            sections = loaded
            adapter.submit(loaded)
            val anything = loaded.any { it.entries.isNotEmpty() || it.error != null }
            status.visibility = if (anything) View.GONE else View.VISIBLE
            if (!anything) {
                status.text = getString(
                    if (loaded.isEmpty()) R.string.cloud_drive_empty else R.string.cloud_drive_no_music
                )
            }
            connectCard()
        }
    }

    private fun openFolder(entry: CloudEntry) {
        accountId = entry.accountId
        folderId = entry.id
        folderName = entry.name
        load()
    }

    private fun goBack() {
        if (folderId != null) {
            accountId = null
            folderId = null
            folderName = null
            load()
        } else {
            finish()
        }
    }

    /** Inside a folder the back gesture walks up a level before it leaves the screen. */
    private fun installBack() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (folderId != null) {
                    goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    /**
     * The player is connected on the first tap, not when the screen opens: binding starts the
     * playback service in this process, and doing that while the list is still loading is how the
     * old drive screen managed to hang on the emulator.
     */
    private fun browser(): ListenableFuture<MediaBrowser> {
        browserFuture?.let { return it }
        val token = SessionToken(this, ComponentName(this, GramophonePlaybackService::class.java))
        return MediaBrowser.Builder(this, token).buildAsync().also { browserFuture = it }
    }

    /** Plays the whole folder, starting at the row he tapped. */
    private fun play(entry: CloudEntry, section: CloudSection) {
        val tracks = section.entries.filter { !it.isFolder && it.url.isNotEmpty() }
        val index = tracks.indexOfFirst { it.id == entry.id && it.accountId == entry.accountId }
            .coerceAtLeast(0)
        val items = tracks.map { track ->
            MediaItem.Builder()
                .setUri(track.url)
                .setMediaId("cloud:${track.accountId}:${track.id}")
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(track.name.substringBeforeLast('.', track.name))
                        .setArtist(section.accountLabel)
                        .setAlbumTitle(section.accountLabel)
                        .build()
                )
                .build()
        }
        if (items.isEmpty()) return
        val future = browser()
        if (!future.isDone) {
            future.addListener({ startOn(future, items, index) }, ContextCompat.getMainExecutor(this))
            return
        }
        startOn(future, items, index)
    }

    private fun startOn(future: ListenableFuture<MediaBrowser>, items: List<MediaItem>, index: Int) {
        val browser: MediaController = try {
            future.get()
        } catch (e: Exception) {
            Log.w("CloudPlay", "the player did not connect", e)
            return
        }
        Log.i("CloudPlay", "playing ${items[index].mediaMetadata.title} from the drive screen")
        if (!listening) {
            listening = true
            browser.addListener(object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    // A refused stream used to leave the screen sitting there doing nothing.
                    Log.w("CloudPlay", "playback error", error)
                    Snackbar.make(
                        findViewById(R.id.cloudfiles),
                        R.string.settings_cloud_files_refused,
                        Snackbar.LENGTH_LONG
                    ).show()
                }

                override fun onPlaybackStateChanged(state: Int) {
                    Log.i("CloudPlay", "playback state $state")
                }
            })
        }
        browser.setMediaItems(items, index, 0L)
        browser.prepare()
        browser.play()
    }

    override fun onDestroy() {
        browserFuture?.let { if (it.isDone) it.get().release() }
        browserFuture = null
        super.onDestroy()
    }
}

/**
 * The rows: a header per drive, then that drive's folders and tracks, with the drive's own name on
 * every row so a list that mixes three drives still says where each thing lives.
 */
class CloudDriveAdapter(
    private val onOpenFolder: (CloudEntry) -> Unit,
    private val onPlayTrack: (CloudEntry, CloudSection) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row {
        data class Header(val section: CloudSection) : Row()
        data class Item(val entry: CloudEntry, val section: CloudSection) : Row()
        data class Note(val section: CloudSection, val error: String?) : Row()
    }

    private val rows = ArrayList<Row>()

    fun submit(sections: List<CloudSection>) {
        rows.clear()
        for (section in sections) {
            rows.add(Row.Header(section))
            if (section.error != null) {
                rows.add(Row.Note(section, section.error))
                continue
            }
            val folders = section.entries.filter { it.isFolder }
                .sortedBy { it.name.lowercase() }
            val files = section.entries.filterNot { it.isFolder }
                .sortedBy { it.name.lowercase() }
            folders.forEach { rows.add(Row.Item(it, section)) }
            files.forEach { rows.add(Row.Item(it, section)) }
            if (folders.isEmpty() && files.isEmpty()) rows.add(Row.Note(section, null))
        }
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int = when (rows[position]) {
        is Row.Header -> TYPE_HEADER
        is Row.Note -> TYPE_NOTE
        is Row.Item -> TYPE_ITEM
    }

    override fun getItemCount(): Int = rows.size

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = android.view.LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderHolder(inflater.inflate(R.layout.adapter_cloud_header, parent, false))
            TYPE_NOTE -> NoteHolder(inflater.inflate(R.layout.adapter_cloud_header, parent, false))
            else -> ItemHolder(inflater.inflate(R.layout.adapter_list_card, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Header -> (holder as HeaderHolder).bind(row.section)
            is Row.Note -> (holder as NoteHolder).bind(row.section, row.error)
            is Row.Item -> (holder as ItemHolder).bind(row.entry, row.section)
        }
    }

    private inner class HeaderHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val text: TextView = view.findViewById(R.id.cloud_header)
        fun bind(section: CloudSection) {
            text.text = section.accountLabel
        }
    }

    private inner class NoteHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val text: TextView = view.findViewById(R.id.cloud_header)
        fun bind(section: CloudSection, error: String?) {
            text.text = if (error == null) {
                "${section.accountLabel} \u00b7 ${text.context.getString(R.string.cloud_drive_no_music)}"
            } else {
                text.context.getString(R.string.cloud_drive_failed, section.accountLabel, error)
            }
        }
    }

    private inner class ItemHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.title)
        private val artist: TextView = view.findViewById(R.id.artist)
        private val cover: ImageView = view.findViewById(R.id.cover)

        fun bind(entry: CloudEntry, section: CloudSection) {
            title.text = entry.name
            // The small label he asked for: every row says which drive it is playing from.
            artist.text = if (entry.isFolder) {
                "${entry.accountLabel} \u00b7 ${itemView.context.getString(R.string.cloud_drive_folder)}"
            } else {
                entry.accountLabel
            }
            cover.setImageResource(if (entry.isFolder) R.drawable.ic_folder else R.drawable.ic_default_cover)
            itemView.findViewById<View>(R.id.more)?.visibility = View.GONE
            itemView.setOnClickListener {
                if (entry.isFolder) {
                    onOpenFolder(entry)
                } else {
                    onPlayTrack(entry, section)
                }
            }
        }
    }

    private companion object Types {
        const val TYPE_HEADER = 0
        const val TYPE_ITEM = 1
        const val TYPE_NOTE = 2
    }
}
