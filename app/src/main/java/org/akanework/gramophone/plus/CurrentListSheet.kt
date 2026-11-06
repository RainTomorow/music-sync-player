package org.akanework.gramophone.plus

import android.content.Context
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.ui.MyRecyclerView
import org.akanework.gramophone.ui.MainActivity
import org.akanework.gramophone.ui.components.EditSongAdapter

/**
 * The list the current song was started from (playlist, folder, artist...), in its own order, with
 * the current song centred and grey. Tap a song to jump to it. Read-only: there is no queue to edit.
 */
class CurrentListSheet(
    context: Context, private val activity: MainActivity
) : BottomSheetDialog(context), Player.Listener {

    private val recyclerView: MyRecyclerView
    private val listAdapter = ListAdapter()
    private var items: List<MediaItem> = emptyList()
    private var currentIndex = -1

    init {
        setContentView(R.layout.fork_current_list_sheet)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        recyclerView = findViewById<MyRecyclerView>(R.id.recyclerview)!!
        ViewCompat.setOnApplyWindowInsetsListener(recyclerView) { v, insets ->
            val i = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(i.left, 0, i.right, i.bottom)
            insets
        }
        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = listAdapter
        recyclerView.fastScroll(null, null)
        reloadList()
        activity.controllerViewModel.addRecreationalPlayerListener(lifecycle, this) {
            reloadList()
        }
    }

    override fun show() {
        super.show()
        val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
        sheet!!.post { BottomSheetBehavior.from(sheet).state = BottomSheetBehavior.STATE_EXPANDED }
        recyclerView.doOnLayout { centerCurrentSong() }
    }

    private fun centerCurrentSong() {
        if (currentIndex == -1) return
        val rowHeight = context.resources.getDimensionPixelSize(R.dimen.list_height)
        val listHeight = recyclerView.height - recyclerView.paddingBottom
        recyclerView.scrollToPositionWithOffsetCompat(
            currentIndex, ((listHeight - rowHeight) / 2).coerceAtLeast(0)
        )
    }

    private fun reloadList() {
        val player = activity.getPlayer()
        items = player?.let { p -> List(p.mediaItemCount) { p.getMediaItemAt(it) } } ?: emptyList()
        currentIndex = player?.currentMediaItemIndex?.takeIf { it in items.indices } ?: -1
        listAdapter.notifyDataSetChanged()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        val old = currentIndex
        val new = activity.getPlayer()?.currentMediaItemIndex?.takeIf { it in items.indices } ?: -1
        if (old == new) return
        currentIndex = new
        if (old != -1) listAdapter.notifyItemChanged(old, true)
        if (new != -1) listAdapter.notifyItemChanged(new, true)
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) reloadList()
    }

    private inner class ListAdapter : EditSongAdapter(activity, true) {
        override fun onBindViewHolder(
            holder: ViewHolder, position: Int, payloads: MutableList<Any>
        ) {
            if (payloads.isEmpty()) {
                super.onBindViewHolder(holder, position, payloads)
                holder.dragHandle.visibility = View.GONE
                holder.closeButton.visibility = View.GONE
            }
            if (position == currentIndex) {
                holder.itemView.setBackgroundResource(R.color.fork_now_playing_row)
            } else {
                holder.itemView.background = null
            }
        }

        override fun getItemCount() = items.size
        override fun getItem(pos: Int) = items[pos]

        override fun onClick(pos: Int) {
            activity.getPlayer()?.seekToDefaultPosition(pos)
        }

        // Read-only list: the drag handle and the remove button are hidden.
        override fun startDrag(holder: ViewHolder) {}
        override fun onRowMoved(from: Int, to: Int) {}
        override fun removeItem(pos: Int) {}
    }
}
