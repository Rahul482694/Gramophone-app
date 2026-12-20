/*
 *     Copyright (C) 2024 Akane Foundation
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

package io.github.rahul482694.gramophone.ui.adapters

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted.Companion.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.combineTransform
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.fastscroll.PopupTextProvider
import io.github.rahul482694.gramophone.R
import io.github.rahul482694.gramophone.logic.comparators.SupportComparator
import io.github.rahul482694.gramophone.logic.emitOrDie
import io.github.rahul482694.gramophone.logic.getStringStrict
import io.github.rahul482694.gramophone.logic.ui.DefaultItemHeightHelper
import io.github.rahul482694.gramophone.logic.ui.ItemHeightHelper
import io.github.rahul482694.gramophone.logic.ui.MyRecyclerView
import io.github.rahul482694.gramophone.logic.utils.flows.PauseManagingSharedFlow.Companion.sharePauseableIn
import io.github.rahul482694.gramophone.ui.CloudDriveActivity
import io.github.rahul482694.gramophone.ui.MainActivity
import io.github.rahul482694.gramophone.ui.fragments.AdapterFragment
import io.github.rahul482694.gramophone.ui.getAdapterType
import uk.akane.libphonograph.items.FileNode
import java.util.concurrent.atomic.AtomicInteger

class DetailedFolderAdapter(
    private val fragment: Fragment,
    val isDetailed: Boolean,
    savedInstanceState: Bundle?
) : AdapterFragment.BaseInterface<RecyclerView.ViewHolder>() {
    companion object {
        private const val TAG = "DetailedFolderAdapter"
    }

    private val mainActivity = fragment.requireActivity() as MainActivity
    override val context
        get() = mainActivity
    override val layoutInflater
        get() = fragment.layoutInflater
    override val canChangeLayout = false
    override var layoutType: BaseAdapter.LayoutType?
        get() = null
        set(_) {
            throw UnsupportedOperationException("layout type not impl")
        }
    override val itemCountForDecor: Int
        get() = folderAdapter.itemCount
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    private var prefSortType: Sorter.Type = try {
        Sorter.Type.valueOf(
            prefs.getStringStrict(
                "S" + getAdapterType(this).toString(),
                Sorter.Type.None.toString()
            )!!
        )
    } catch (_: IllegalArgumentException) {
        Sorter.Type.None
    }
    override val sortTypes = setOf(
        Sorter.Type.ByFilePathAscending, Sorter.Type.ByFilePathDescending,
        Sorter.Type.BySizeDescending, Sorter.Type.BySizeAscending,
        Sorter.Type.ByAddDateDescending, Sorter.Type.ByAddDateAscending,
        Sorter.Type.ByModifiedDateDescending, Sorter.Type.ByModifiedDateAscending
    )
    override val sortType = MutableStateFlow(
        if (prefSortType != Sorter.Type.None && sortTypes.contains(prefSortType))
            prefSortType
        else
            Sorter.Type.ByFilePathAscending
    )
    private var fileNodePath = MutableStateFlow<List<String>?>(savedInstanceState
        ?.getStringArrayList("Path"))
    val qTitle = fileNodePath.map { it?.lastOrNull() ?: "/" }
    private val liveData = if (isDetailed) mainActivity.reader.folderStructureFlow
    else mainActivity.reader.shallowFolderFlow
    private val dataFlow = liveData.combineTransform(fileNodePath) { root, path ->
        var item: FileNode? = null
        if (path != null) {
            item = root
            for (path in path) {
                item = item?.folderList?.get(path)
            }
        }
        // 1. path is null because we don't have any location yet, choose default path;
        // 2. item is null because folder no longer exists on disk, reset to default path
        if (item == null) {
            item = root
            var newPath = mutableListOf<String>()
            if (isDetailed) {
                // Enter as many single-child-only folders as we can starting from root
                while (item!!.folderList.size == 1 && item.songList.isEmpty()) {
                    newPath.add(item.folderList.keys.first())
                    item = item.folderList.values.first()
                }
            }
            // This may race with user click if a folder was deleted while a user clicks.
            fileNodePath.emitOrDie(newPath)
            return@combineTransform // we will run again with new path soon
        }
        emit(item)
    }.sharePauseableIn(CoroutineScope(Dispatchers.Default), WhileSubscribed(), replay = 1)
    private val folderFlow = dataFlow.combine(sortType) { item, sortType ->
        when (sortType) {
            Sorter.Type.BySizeDescending -> item.folderList.values.sortedByDescending {
                it.folderList.size + it.songList.size
            }

            Sorter.Type.BySizeAscending -> item.folderList.values.sortedBy {
                it.folderList.size + it.songList.size
            }

            Sorter.Type.ByAddDateDescending -> item.folderList.values.sortedByDescending {
                it.addDate ?: Long.MIN_VALUE
            }

            Sorter.Type.ByAddDateAscending -> item.folderList.values.sortedBy {
                it.addDate ?: Long.MIN_VALUE
            }

            Sorter.Type.ByModifiedDateDescending -> item.folderList.values.sortedByDescending {
                it.modifiedDate ?: Long.MIN_VALUE
            }

            Sorter.Type.ByModifiedDateAscending -> item.folderList.values.sortedBy {
                it.modifiedDate ?: Long.MIN_VALUE
            }

            Sorter.Type.ByFilePathDescending -> item.folderList.values.sortedWith(
                SupportComparator.createAlphanumericComparator(inverted = true, cnv = {
                    it.folderName
                })
            )

            else -> item.folderList.values.sortedWith(
                SupportComparator.createAlphanumericComparator(cnv = {
                    it.folderName
                })
            )
        }
    }
    private var folderList: ImmutableList<FileNode> = persistentListOf()
    private var scope: CoroutineScope? = null
    private val folderPopAdapter: FolderPopAdapter = FolderPopAdapter(this)
    private val folderAdapter: FolderListAdapter = FolderListAdapter(mainActivity, this)
    /**
     * The Cloud drive entry, at the top of the folders like a folder of its own.
     *
     * He asked for it in exactly that place: a thing called Cloud drive in Folders, which opens
     * every drive's folders in one list. It is a row of its own rather than a synthetic folder
     * because the drives are not on this phone's filesystem and must never be walked as if they
     * were.
     */
    private val cloudEntry = CloudEntryAdapter { mainActivity.startActivity(CloudDriveActivity.intent(mainActivity)) }
    private val decorAdapter =
        BaseDecorAdapter<DetailedFolderAdapter>(this, R.plurals.folders_plural)
    private val songAdapter: SongAdapter =
        SongAdapter(fragment, qTitle, dataFlow.map { it.songList }, folder = true).apply {
            onFullyDrawnListener = { reportFullyDrawn() }
            decorAdapter.jumpUpPos = { 0 }
            decorAdapter.offsetPos = { this@DetailedFolderAdapter.decorAdapter.itemCount +
                    cloudEntry.itemCount + folderPopAdapter.itemCount + folderAdapter.itemCount }
        }
    override val concatAdapter: ConcatAdapter =
        ConcatAdapter(
            ConcatAdapter.Config.Builder().setIsolateViewTypes(false).build(),
            decorAdapter, cloudEntry, this, folderPopAdapter, folderAdapter, songAdapter.concatAdapter
        )
    override val itemHeightHelper by lazy {
        // The Cloud drive entry is one row of the library's own height, so the fast scroll counts
        // it the same way it counts a folder.
        val cloudHeights = ItemHeightHelper { to ->
            context.resources.getDimensionPixelSize(R.dimen.list_height) * to
        }
        DefaultItemHeightHelper.concatItemHeightHelper(
            decorAdapter, { decorAdapter.itemCount },
            DefaultItemHeightHelper.concatItemHeightHelper(
                cloudHeights, { cloudEntry.itemCount },
                DefaultItemHeightHelper.concatItemHeightHelper(
                    folderPopAdapter,
                    { folderPopAdapter.itemCount },
                    DefaultItemHeightHelper.concatItemHeightHelper(
                        folderAdapter,
                        { folderAdapter.itemCount }, songAdapter.itemHeightHelper
                    )
                )
            )
        )
    }
    private var recyclerView: MyRecyclerView? = null

    init {
        decorAdapter.jumpDownPos = {
            decorAdapter.itemCount + cloudEntry.itemCount + folderPopAdapter.itemCount +
                    folderAdapter.itemCount
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: MyRecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
        this.scope = CoroutineScope(Dispatchers.Default)
        this.scope!!.launch {
            folderFlow.collect { newList ->
                val oldList = folderList
                val canDiff = this@DetailedFolderAdapter.recyclerView != null
                        && folderAdapter.onFullyDrawnListener == null /* not changing folder */
                val diffResult = if (canDiff) DiffUtil.calculateDiff(
                    DiffCallback(oldList, newList)
                ) else null
                withContext(Dispatchers.Main) {
                    folderList = newList.toImmutableList()
                    if (diffResult != null)
                        diffResult.dispatchUpdatesTo(folderAdapter)
                    else
                        @Suppress("NotifyDataSetChanged")
                        folderAdapter.notifyDataSetChanged()
                    decorAdapter.updateSongCounter()
                    this@DetailedFolderAdapter.recyclerView?.doOnLayout {
                        this@DetailedFolderAdapter.recyclerView?.postOnAnimation {
                            folderAdapter.reportFullyDrawn()
                        }
                    }
                }
            }
        }
        this.scope!!.launch {
            fileNodePath.collect {
                withContext(Dispatchers.Main) {
                    folderPopAdapter.enabled = !it.isNullOrEmpty()
                }
            }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: MyRecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        scope!!.cancel()
        scope = null
    }

    fun onSaveInstanceState(outState: Bundle) {
        val path = fileNodePath.replayCache.firstOrNull()
        if (path != null) {
            outState.putStringArrayList("Path", ArrayList(path))
        }
    }

    override fun onTabReselected() {
        songAdapter.onTabReselected()
    }

    fun enter(path: String?) {
        val currentPath = fileNodePath.replayCache.firstOrNull() ?: return
        if (path != null) {
            update(false) {
                fileNodePath.emitOrDie(currentPath + path)
            }
        } else if (currentPath.isNotEmpty()) {
            update(true) {
                // Remove last
                fileNodePath.emitOrDie(currentPath.subList(0, currentPath.size - 1))
            }
        }
    }

    override fun sort(type: Sorter.Type) {
        sortType.value = type
    }

    private class DiffCallback(
        private val oldList: List<FileNode>,
        private val newList: List<FileNode>,
    ) : DiffUtil.Callback() {
        override fun getOldListSize() = oldList.size

        override fun getNewListSize() = newList.size

        override fun areItemsTheSame(
            oldItemPosition: Int,
            newItemPosition: Int,
        ) = oldList[oldItemPosition].folderName == newList[newItemPosition].folderName

        override fun areContentsTheSame(
            oldItemPosition: Int,
            newItemPosition: Int,
        ) = oldList[oldItemPosition].folderList.size == newList[newItemPosition].folderList.size
                && oldList[oldItemPosition].songList.size == newList[newItemPosition].songList.size
    }

    private fun update(invertedDirection: Boolean, doUpdate: () -> Unit) {
        recyclerView.let {
            if (it == null) {
                doUpdate()
                return@let
            }
            val animation = AnimationUtils.loadAnimation(
                it.context,
                if (invertedDirection) R.anim.slide_out_right else R.anim.slide_out_left
            )
            animation.setAnimationListener(object : Animation.AnimationListener {
                override fun onAnimationStart(animation: Animation) {}
                override fun onAnimationEnd(animation: Animation) {
                    it.alpha = 0f
                    it.itemAnimator = null
                    val i = AtomicInteger(2)
                    if (songAdapter.onFullyDrawnListener != null)
                        throw IllegalStateException("unexpected onFullyDrawnListener")
                    val next = {
                        it.alpha = 1f
                        it.itemAnimator = DefaultItemAnimator()
                        it.startAnimation(
                            AnimationUtils.loadAnimation(
                                it.context,
                                if (invertedDirection) R.anim.slide_in_left else R.anim.slide_in_right
                            )
                        )
                    }
                    songAdapter.onFullyDrawnListener = {
                        if (i.decrementAndGet() == 0) next()
                    }
                    folderAdapter.onFullyDrawnListener = {
                        if (i.decrementAndGet() == 0) next()
                    }
                    doUpdate()
                }

                override fun onAnimationRepeat(animation: Animation) {}
            })
            it.startAnimation(animation)
        }
        fragment.requireActivity().onBackPressedDispatcher.addCallback(
            fragment.viewLifecycleOwner,
            object : OnBackPressedCallback(true) {

                private var backProgress = 0f
                private var committed = false

                override fun handleOnBackStarted(backEvent: BackEventCompat) {
                    backProgress = 0f
                    committed = false
                }

                override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                    val rv = recyclerView ?: return
                    val width = rv.width.toFloat()
                    if (width <= 0f) return
                    backProgress = backEvent.progress

                    val direction = 1f
                    rv.translationX = direction * backProgress * width * 0.3f
                    rv.alpha = 1f - backProgress * 0.3f
                }

                override fun handleOnBackCancelled() {
                    recyclerView?.animate()
                        ?.translationX(0f)
                        ?.alpha(1f)
                        ?.setDuration(150)
                        ?.start()
                }

                override fun handleOnBackPressed() {
                    if (committed) return
                    committed = true
                    recyclerView.let {
                        if (it == null) {
                            doUpdate()
                            return@let
                        }
                        if (!fileNodePath.value.isNullOrEmpty()) {
                            val width = it.width.toFloat()
                            val remainingFraction = 1f - backProgress
                            val duration = (150 * remainingFraction).toLong().coerceAtLeast(50)

                            it.animate()
                                .translationX(width * 0.3f)
                                .alpha(0f)
                                .setDuration(duration)
                                .withEndAction {
                                    it.translationX = 0f
                                    it.alpha = 0f

                                    it.itemAnimator = null
                                    val i = AtomicInteger(2)
                                    val next = {
                                        it.alpha = 1f
                                        it.itemAnimator = DefaultItemAnimator()
                                        it.startAnimation(
                                            AnimationUtils.loadAnimation(
                                                it.context,
                                                R.anim.slide_in_left
                                            )
                                        )
                                    }
                                    songAdapter.onFullyDrawnListener = {
                                        if (i.decrementAndGet() == 0) next()
                                    }
                                    folderAdapter.onFullyDrawnListener = {
                                        if (i.decrementAndGet() == 0) next()
                                    }
                                    val currentPath = fileNodePath.replayCache.firstOrNull() ?: return@withEndAction
                                    fileNodePath.emitOrDie(currentPath.subList(0, currentPath.size - 1))
                                }
                                .start()
                        } else {
                            it.animate()
                                .translationX(0f)
                                .alpha(1f)
                                .setDuration(150)
                                .withEndAction {
                                    isEnabled = false
                                    fragment.requireActivity().onBackPressedDispatcher.onBackPressed()
                                }
                                .start()
                        }
                    }
                }
            }
        )
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        var newPos = position
        if (newPos < decorAdapter.itemCount) {
            return "-"
        }
        newPos -= decorAdapter.itemCount
        if (newPos < folderPopAdapter.itemCount) {
            return "-"
        }
        newPos -= folderPopAdapter.itemCount
        if (newPos < folderAdapter.itemCount) {
            return folderAdapter.getPopupText(view, newPos)
        }
        newPos -= folderAdapter.itemCount
        if (newPos < songAdapter.concatAdapter.itemCount) {
            return songAdapter.getPopupText(view, newPos)
        }
        throw IllegalStateException()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        throw UnsupportedOperationException()

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) =
        throw UnsupportedOperationException()

    override fun getItemCount() = 0


    private inner class FolderListAdapter(
        private val activity: MainActivity,
        frag: DetailedFolderAdapter
    ) : FolderCardAdapter(frag), PopupTextProvider {

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = folderList[position]
            holder.folderName.text = item.folderName
            holder.folderSubtitle.text =
                activity.resources.getQuantityString(
                    R.plurals.items,
                    (item.folderList.size +
                            item.songList.size),
                    (item.folderList.size +
                            item.songList.size)
                )
            holder.itemView.setOnClickListener {
                folderFragment.enter(item.folderName)
            }
        }

        override fun getPopupText(view: View, position: Int): CharSequence {
            return folderList[position].folderName.first().toString()
        }

        override fun getItemCount(): Int = folderList.size

        var onFullyDrawnListener: (() -> Unit)? = null
        fun reportFullyDrawn() {
            onFullyDrawnListener?.invoke()
            onFullyDrawnListener = null
        }
    }

    private class FolderPopAdapter(private val frag: DetailedFolderAdapter) :
        FolderCardAdapter(frag) {

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.folderName.text = frag.mainActivity.getString(R.string.upper_folder)
            holder.folderSubtitle.text = ""
            holder.itemView.setOnClickListener {
                folderFragment.enter(null)
            }
        }

        var enabled = false
            set(value) {
                if (field != value) {
                    field = value
                    if (value) {
                        notifyItemInserted(0)
                    } else {
                        notifyItemRemoved(0)
                    }
                }
            }

        override fun getItemCount(): Int = if (enabled) 1 else 0
    }

    abstract class FolderCardAdapter(val folderFragment: DetailedFolderAdapter) :
        MyRecyclerView.Adapter<FolderCardAdapter.ViewHolder>(), ItemHeightHelper {
        override fun getItemViewType(position: Int): Int = R.layout.adapter_folder_card

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            ViewHolder(
                folderFragment.fragment.layoutInflater
                    .inflate(R.layout.adapter_folder_card, parent, false),
            )

        override fun onViewRecycled(holder: ViewHolder) {
            holder.itemView.setOnClickListener(null)
            super.onViewRecycled(holder)
        }

        override fun getItemHeightFromZeroTo(to: Int): Int {
            return to * folderFragment.mainActivity.resources.getDimensionPixelSize(
                R.dimen.folder_card_height
            )
        }

        class ViewHolder(
            view: View,
        ) : RecyclerView.ViewHolder(view) {
            val folderName: TextView = view.findViewById(R.id.title)
            val folderSubtitle: TextView = view.findViewById(R.id.subtitle)
        }
    }
}
/**
 * The one-row adapter for the Cloud drive entry at the top of Folders.
 *
 * It uses the library's own song row so it sits in the list like everything else, with the drive
 * count underneath when there is one to count.
 */
class CloudEntryAdapter(
    private val onClick: () -> Unit
) : RecyclerView.Adapter<CloudEntryAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.title)
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val cover: ImageView = view.findViewById(R.id.cover)
    }

    override fun onCreateViewHolder(parent: android.view.ViewGroup, viewType: Int): Holder {
        // The folder row's own layout, so the cloud row is the same height, has the same icon box
        // and the same gaps as the folders under it instead of looking like a song.
        val view = android.view.LayoutInflater.from(parent.context)
            .inflate(R.layout.adapter_folder_card, parent, false)
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val context = holder.itemView.context
        holder.title.text = context.getString(R.string.cloud_drive)
        holder.subtitle.text = context.getString(R.string.cloud_drive_summary)
        holder.cover.setImageResource(R.drawable.ic_cloud)
        holder.itemView.setOnClickListener { onClick() }
    }

    override fun getItemCount(): Int = 1
}
