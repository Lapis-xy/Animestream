package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.Episode
import com.animestream.tv.data.VideoTrack
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ItemEpisodeBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.tvFocus

/**
 * Desktop 1.9.0 episode cell: number, state (`Visto` / `Riprendi` / `Disponibile` /
 * `Non disponibile`) and language. Episodes without a track for the chosen edition stay in
 * the grid disabled (desktop keeps them visible with the unavailable style).
 */
class EpisodeAdapter(
    private val onClick: (Episode, VideoTrack) -> Unit,
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    private data class Row(val episode: Episode, val track: VideoTrack?)

    private val items = ArrayList<Row>()
    private var watchedIds: Set<Long> = emptySet()
    private var continueIds: Set<Long> = emptySet()

    /** Replaces the list with DiffUtil, so edition switches reuse the existing cells. */
    fun submit(list: List<Pair<Episode, VideoTrack>>) {
        submitRows(list.map { Row(it.first, it.second) })
    }

    /** Same as [submit] but allows episodes without a track for the selected edition. */
    fun submitCells(list: List<Pair<Episode, VideoTrack?>>) {
        submitRows(list.map { Row(it.first, it.second) })
    }

    /** Appends a lazily fetched block without resetting scroll position or focused row. */
    fun append(list: List<Pair<Episode, VideoTrack>>) {
        appendRows(list.map { Row(it.first, it.second) })
    }

    fun appendCells(list: List<Pair<Episode, VideoTrack?>>) {
        appendRows(list.map { Row(it.first, it.second) })
    }

    private fun submitRows(newItems: List<Row>) {
        val old = items.toList()
        val oldWatched = watchedIds
        val oldContinue = continueIds
        items.clear()
        items.addAll(newItems)
        refreshMarks()
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = items.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean {
                val a = old[oldPosition]
                val b = items[newPosition]
                return a.episode.id == b.episode.id && a.track?.id == b.track?.id
            }

            override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition] == items[newPosition]
        }, false)
        diff.dispatchUpdatesTo(this)
        if (old.isNotEmpty()) notifyMarkChanges(oldWatched, oldContinue)
    }

    private fun appendRows(newItems: List<Row>) {
        if (newItems.isEmpty()) return
        val oldWatched = watchedIds
        val oldContinue = continueIds
        val start = items.size
        items.addAll(newItems)
        refreshMarks()
        notifyItemRangeInserted(start, newItems.size)
        notifyMarkChanges(oldWatched, oldContinue)
    }

    /**
     * Refreshes watched/in-progress markers after returning from the player, notifying only
     * the cells whose state actually changed (no full rebind of 500+ episodes).
     */
    fun refreshWatchState() {
        val oldWatched = watchedIds
        val oldContinue = continueIds
        refreshMarks()
        notifyMarkChanges(oldWatched, oldContinue)
    }

    fun current(): List<Pair<Episode, VideoTrack>> =
        items.mapNotNull { row -> row.track?.let { row.episode to it } }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        b.root.tvFocus(1.06f)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val row = items[position]
        val episode = row.episode
        val track = row.track
        val b = holder.b
        val ctx = holder.itemView.context
        val watched = episode.id in watchedIds
        val inProgress = !watched && episode.id in continueIds
        val available = track != null
        val number = episode.number.trim().ifEmpty { "?" }
        val status = DetailControls.episodeStatus(watched, inProgress, available)

        val numColor = when {
            watched -> 0xFF93DFB4.toInt()
            inProgress -> ContextCompat.getColor(ctx, R.color.primary)
            else -> ContextCompat.getColor(ctx, R.color.text)
        }
        val stateColor = when {
            watched -> 0xFF93DFB4.toInt()
            inProgress -> ContextCompat.getColor(ctx, R.color.primary)
            else -> ContextCompat.getColor(ctx, R.color.muted)
        }
        b.tvEpNum.text = number
        b.tvEpNum.setTextColor(numColor)
        b.tvEpState.text = status
        b.tvEpState.setTextColor(stateColor)
        val lang = track?.let { Format.langLabel(it.language) }.orEmpty()
        if (lang.isNotEmpty()) {
            b.tvEpLang.text = lang
            b.tvEpLang.visibility = View.VISIBLE
        } else {
            b.tvEpLang.visibility = View.GONE
        }
        holder.itemView.alpha = if (available) 1f else 0.38f
        holder.itemView.isFocusable = available
        holder.itemView.isClickable = available
        holder.itemView.contentDescription = "Episodio $number · $status"
        if (available) {
            holder.itemView.setOnClickListener { onClick(episode, track!!) }
        } else {
            holder.itemView.setOnClickListener(null)
        }
    }

    private fun refreshMarks() {
        // Snapshot once per change: parsing the store on every bind would make long
        // series (500+ rows) slow on old TV boxes.
        watchedIds = WatchStore.watchedEpisodeIdSet()
        continueIds = WatchStore.continueEpisodeIds()
    }

    private fun notifyMarkChanges(oldWatched: Set<Long>, oldContinue: Set<Long>) {
        for (i in items.indices) {
            val id = items[i].episode.id
            val wasWatched = id in oldWatched
            val wasInProgress = !wasWatched && id in oldContinue
            val isWatched = id in watchedIds
            val isInProgress = !isWatched && id in continueIds
            if (wasWatched != isWatched || wasInProgress != isInProgress) notifyItemChanged(i)
        }
    }

    class VH(val b: ItemEpisodeBinding) : RecyclerView.ViewHolder(b.root)
}
