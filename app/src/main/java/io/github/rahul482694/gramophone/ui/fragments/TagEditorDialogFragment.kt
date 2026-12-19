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
package io.github.rahul482694.gramophone.ui.fragments

import android.app.Dialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.utils.TagWriter
import io.github.rahul482694.gramophone.logic.utils.artwork.ArtworkFetcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fixing one file's tags and cover, and writing them into the file itself.
 *
 * What is on screen comes from the file, not from the app's database: the database is what he is
 * correcting. Saving writes through [TagWriter] and then asks the scanner to look at the file
 * again, so the library shows the correction without a rescan by hand.
 */
class TagEditorDialogFragment : DialogFragment() {

    companion object {
        const val TAG = "TagEditorDialogFragment"

        fun newInstance(path: String, title: String?): TagEditorDialogFragment =
            TagEditorDialogFragment().apply {
                arguments = bundleOf("path" to path, "title" to (title ?: ""))
            }
    }

    private val fetcher = ArtworkFetcher()
    private var chosen: ArtworkFetcher.Candidate? = null
    private var chosenArtwork: ByteArray? = null
    private lateinit var titleField: TextInputEditText
    private lateinit var artistField: TextInputEditText
    private lateinit var albumField: TextInputEditText
    private lateinit var status: TextView
    private lateinit var row: LinearLayout
    private lateinit var scroll: View

    private val path: String get() = requireArguments().getString("path").orEmpty()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val view = layoutInflater.inflate(R.layout.dialog_tag_editor, null)
        titleField = view.findViewById(R.id.tag_title)
        artistField = view.findViewById(R.id.tag_artist)
        albumField = view.findViewById(R.id.tag_album)
        status = view.findViewById(R.id.tag_status)
        row = view.findViewById(R.id.tag_artwork_row)
        scroll = view.findViewById(R.id.tag_artwork_scroll)

        val current = readTags()
        titleField.setText(current.first)
        artistField.setText(current.second)
        albumField.setText(current.third)

        view.findViewById<View>(R.id.tag_find_artwork).setOnClickListener { findArtwork() }

        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.tag_editor_title)
            .setView(view)
            .setPositiveButton(R.string.tag_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .apply {
                // Saving closes the dialog only when the file really was written.
                setOnShowListener { dialog ->
                    (dialog as AlertDialog)
                        .getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener { save() }
                }
            }
    }

    /** Title, artist and album as they are in the file right now. */
    private fun readTags(): Triple<String, String, String> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            Triple(
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty(),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty(),
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
            )
        } catch (e: Exception) {
            Triple("", "", "")
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun findArtwork() {
        val artist = artistField.text?.toString().orEmpty()
        val title = titleField.text?.toString().orEmpty()
        if (title.isBlank()) {
            showStatus(getString(R.string.tag_needs_a_title))
            return
        }
        showStatus(getString(R.string.tag_searching))
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch {
            val candidates = withContext(Dispatchers.IO) { fetcher.search(artist, title) }
            if (candidates.isEmpty()) {
                showStatus(getString(R.string.tag_no_artwork_found))
                return@launch
            }
            row.removeAllViews()
            scroll.visibility = View.VISIBLE
            showStatus(getString(R.string.tag_pick_artwork, candidates.size))
            for (candidate in candidates) {
                val image = ImageView(requireContext())
                val size = (72 * resources.displayMetrics.density).toInt()
                image.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = (8 * resources.displayMetrics.density).toInt()
                }
                image.scaleType = ImageView.ScaleType.CENTER_CROP
                image.contentDescription = candidate.album
                image.id = R.id.tag_artwork_candidate
                image.setOnClickListener { pick(candidate, image) }
                row.addView(image)
                scope.launch {
                    val bytes = withContext(Dispatchers.IO) { fetcher.download(candidate.thumbnailUrl) }
                    val bitmap = bytes?.let {
                        BitmapFactory.decodeByteArray(it, 0, it.size)
                    }
                    if (bitmap != null) image.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun pick(candidate: ArtworkFetcher.Candidate, view: ImageView) {
        chosen = candidate
        for (i in 0 until row.childCount) {
            row.getChildAt(i).alpha = 0.4f
        }
        view.alpha = 1f
        showStatus(getString(R.string.tag_artwork_chosen, candidate.album))
        // The cover itself is fetched when he saves, so picking several costs one download.
        chosenArtwork = null
    }

    private fun save() {
        val file = File(path)
        if (!canWrite()) {
            showStatus(getString(R.string.tag_needs_permission))
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + requireContext().packageName)
                )
            )
            return
        }
        val tags = TagWriter.Tags(
            title = titleField.text?.toString()?.takeIf { it.isNotBlank() },
            artist = artistField.text?.toString()?.takeIf { it.isNotBlank() },
            album = albumField.text?.toString()?.takeIf { it.isNotBlank() },
            artwork = chosenArtwork,
        )
        showStatus(getString(R.string.tag_saving))
        val scope = CoroutineScope(Dispatchers.Main)
        scope.launch {
            val artwork = withContext(Dispatchers.IO) {
                chosenArtwork ?: chosen?.let { fetcher.download(it.artworkUrl) }
            }
            val result = withContext(Dispatchers.IO) {
                TagWriter.write(file, TagWriter.Tags(tags.title, tags.artist, tags.album, artwork))
            }
            if (!result.written) {
                showStatus(getString(R.string.tag_not_written, result.format, result.message.orEmpty()))
                return@launch
            }
            MediaScannerConnection.scanFile(
                requireContext(), arrayOf(file.absolutePath), null, null
            )
            dismiss()
        }
    }

    private fun canWrite(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }

    private fun showStatus(text: String) {
        status.text = text
        status.visibility = View.VISIBLE
    }
}
