package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.databinding.ItemContinueCardBinding
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.tvFocus

/**
 * "Continua a guardare" card. Full-width rows in the "La mia lista" tab, fixed-width
 * cards in the horizontal row on Home.
 */
class ContinueAdapter(
    private val fullWidth: Boolean,
    private val hint: String,
    private val onClick: (ContinueEntry) -> Unit,
    private val onLongClick: (ContinueEntry) -> Unit,
) : RecyclerView.Adapter<ContinueAdapter.VH>() {

    private val items = ArrayList<ContinueEntry>()

    fun submit(list: List<ContinueEntry>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemContinueCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val ctx = parent.context
        if (fullWidth) {
            b.root.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (4 * ctx.resources.displayMetrics.density).toInt()
                bottomMargin = (4 * ctx.resources.displayMetrics.density).toInt()
            }
        }
        b.root.tvFocus(if (fullWidth) 1.015f else 1.05f)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val b = holder.binding
        val density = b.root.resources.displayMetrics.density
        b.tvTitle.text = entry.title
        val pct = (entry.progress * 100).toInt().coerceIn(0, 100)
        b.tvSub.text = "Ep ${entry.episodeNumber}  ·  ${entry.quality}p  ·  $pct%"
        b.progress.progress = pct
        b.tvHint.text = hint
        ImageLoader.load(b.imgPoster, entry.posterUrl, (62 * density).toInt(), (88 * density).toInt())
        b.root.setOnClickListener { onClick(entry) }
        b.root.setOnLongClickListener {
            onLongClick(entry)
            true
        }
    }

    override fun onViewRecycled(holder: VH) {
        ImageLoader.cancel(holder.binding.imgPoster)
        super.onViewRecycled(holder)
    }

    class VH(val binding: ItemContinueCardBinding) : RecyclerView.ViewHolder(binding.root)
}
