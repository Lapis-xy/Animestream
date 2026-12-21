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

    fun submit(list: List<Pair<Episode, VideoTrack>>) {
        items.clear()
        items.addAll(list)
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
        val watched = WatchStore.isWatched(episode.id)
        val inProgress = !watched && WatchStore.continueEntries().any { it.episodeId == episode.id }
        val prefix = when {
            watched -> "✓  "
            inProgress -> "▶  "
            else -> ""
        }
        holder.b.tvEp.text = "$prefix" + "Ep ${episode.number} · ${Format.langLabel(track.language)}"
        holder.b.root.setOnClickListener { onClick(episode, track) }
    }

    class VH(val b: ItemEpisodeBinding) : RecyclerView.ViewHolder(b.root)
}
