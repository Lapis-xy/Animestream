package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.Episode
import com.animestream.tv.data.VideoTrack
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ItemEpisodeBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.tvFocus

/** Episode grid cell: "✓ Ep 3 · ITA" (watched), "▶ Ep 4 · ITA" (in progress), plain otherwise. */
class EpisodeAdapter(
    private val onClick: (Episode, VideoTrack) -> Unit,
) : RecyclerView.Adapter<EpisodeAdapter.VH>() {

    private val items = ArrayList<Pair<Episode, VideoTrack>>()
    private var watchedIds: Set<Long> = emptySet()
    private var continueIds: Set<Long> = emptySet()

    fun submit(list: List<Pair<Episode, VideoTrack>>) {
        items.clear()
        items.addAll(list)
        refreshMarks()
        notifyDataSetChanged()
    }

    /** Appends a lazily fetched block without resetting scroll position or focused row. */
    fun append(list: List<Pair<Episode, VideoTrack>>) {
        if (list.isEmpty()) return
        val start = items.size
        items.addAll(list)
        refreshMarks()
        notifyItemRangeInserted(start, list.size)
    }

    fun refreshWatchState() {
        refreshMarks()
        notifyDataSetChanged()
    }

    fun current(): List<Pair<Episode, VideoTrack>> = items.toList()

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        b.root.tvFocus(1.06f)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val (episode, track) = items[position]
        val watched = episode.id in watchedIds
        val inProgress = !watched && episode.id in continueIds
        val prefix = when {
            watched -> "✓  "
            inProgress -> "▶  "
            else -> ""
        }
        holder.b.tvEp.text = "$prefix" + "Ep ${episode.number} · ${Format.langLabel(track.language)}"
        holder.b.root.setOnClickListener { onClick(episode, track) }
    }

    private fun refreshMarks() {
        // Snapshot once per list change: parsing the store on every bind would make long
        // series (500+ rows) slow on old TV boxes.
        watchedIds = WatchStore.watchedEpisodeIdSet()
        continueIds = WatchStore.continueEpisodeIds()
    }

    class VH(val b: ItemEpisodeBinding) : RecyclerView.ViewHolder(b.root)
}
