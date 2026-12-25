package com.animestream.tv.ui

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.databinding.ItemAnimeCardBinding
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.tvFocus

/**
 * Poster card for the horizontal rows (isGrid = false) and for the search grid
 * (isGrid = true, where the card fills its column and centres its contents).
 */
class AnimeCardAdapter(
    private val isGrid: Boolean = false,
    private val onLongClick: ((AnimeRecord) -> Unit)? = null,
    private val onClick: (AnimeRecord) -> Unit,
) : RecyclerView.Adapter<AnimeCardAdapter.VH>() {

    private val items = ArrayList<AnimeRecord>()
    private var listStatus: String? = null

    /** Replaces the list with minimal DiffUtil notifications, preserving scroll and focus. */
    fun submit(list: List<AnimeRecord>, status: String? = null) {
        val old = items.toList()
        val oldStatus = listStatus
        items.clear()
        items.addAll(list)
        listStatus = status?.takeIf { it.isNotBlank() }
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = items.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                val a = old[oldPosition]
                val b = items[newPosition]
                return if (a.id > 0L || b.id > 0L) a.id == b.id else a == b
            }
            override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition] == items[newPosition] &&
                    (oldStatus == null) == (listStatus == null)
        }, false)
        diff.dispatchUpdatesTo(this)
        if (old.isNotEmpty() && oldStatus != listStatus) {
            notifyItemRangeChanged(0, items.size)
        }
    }

    /** Appends the next search page, skipping records already shown. */
    fun append(list: List<AnimeRecord>) {
        if (list.isEmpty()) return
        val known = items.mapTo(HashSet()) { it.id }
        val fresh = list.filter { it.id > 0L && known.add(it.id) }
        if (fresh.isEmpty()) return
        val start = items.size
        items.addAll(fresh)
        notifyItemRangeInserted(start, fresh.size)
    }

    fun itemCountNow(): Int = items.size

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemAnimeCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        if (isGrid) {
            b.root.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            (b.posterFrame.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
            (b.tvTitle.layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        }
        b.root.tvFocus(if (isGrid) 1.04f else 1.08f)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        val density = b.root.resources.displayMetrics.density
        b.tvTitle.text = item.title
        b.tvBadgeType.text = item.typeLabel()
        b.tvBadgeType.visibility = if (item.typeLabel().isEmpty()) View.GONE else View.VISIBLE
        val statusLabel = ListControls.statusBadge(listStatus ?: "")
        if (statusLabel.isNotEmpty()) {
            b.tvBadgeListStatus.text = statusLabel
            b.tvBadgeListStatus.setTextColor(
                when (listStatus) {
                    ListControls.TAB_PLAN -> 0xFFE7CA8B.toInt()
                    ListControls.TAB_COMPLETED -> 0xFF9BE2B5.toInt()
                    else -> 0xFFCBE3FF.toInt()
                }
            )
            b.tvBadgeListStatus.visibility = View.VISIBLE
        } else {
            b.tvBadgeListStatus.visibility = View.GONE
        }
        if (item.episodeCount > 0 && statusLabel.isEmpty()) {
            b.tvBadgeEp.text = "${item.episodeCount} ep"
            b.tvBadgeEp.visibility = View.VISIBLE
        } else {
            b.tvBadgeEp.visibility = View.GONE
        }
        b.tvBadgeDub.visibility = if (item.dubbed) View.VISIBLE else View.GONE
        // Poster frame is 136x190dp: decode exactly for that box, not for a wider guess.
        ImageLoader.load(
            b.imgPoster,
            item.posterUrl,
            (136 * density).toInt(),
            (190 * density).toInt(),
        )
        b.root.setOnClickListener { onClick(item) }
        if (onLongClick != null) {
            b.root.setOnLongClickListener {
                onLongClick.invoke(item)
                true
            }
        } else {
            b.root.setOnLongClickListener(null)
        }
    }

    override fun onViewRecycled(holder: VH) {
        ImageLoader.cancel(holder.binding.imgPoster)
        super.onViewRecycled(holder)
    }

    class VH(val binding: ItemAnimeCardBinding) : RecyclerView.ViewHolder(binding.root)
}
