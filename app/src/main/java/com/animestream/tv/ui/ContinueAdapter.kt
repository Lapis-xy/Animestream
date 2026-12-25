package com.animestream.tv.ui

import android.app.AlertDialog
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.databinding.ItemContinueCardBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.tvFocus

/**
 * Modern "Continua a guardare" card showing time elapsed / total and remaining time
 * instead of percentage. Supports easy removal via:
 *  - dedicated remove mode (pressing OK on a card removes it immediately),
 *  - touch/mouse tap on the top-right "✕" button,
 *  - long-press OK or remote Menu/Delete key (opens a quick options dialog).
 */
class ContinueAdapter(
    private val gridMode: Boolean,
    private val onClick: (ContinueEntry) -> Unit,
    private val onRemove: (ContinueEntry) -> Unit,
) : RecyclerView.Adapter<ContinueAdapter.VH>() {

    private val items = ArrayList<ContinueEntry>()
    var removeMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                // Rebind visible cells without a full notifyDataSetChanged.
                notifyItemRangeChanged(0, items.size)
            }
        }

    /** Replaces the list with DiffUtil notifications, preserving focus on the row. */
    fun submit(list: List<ContinueEntry>) {
        val old = items.toList()
        items.clear()
        items.addAll(list)
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = old.size
            override fun getNewListSize(): Int = items.size
            override fun areItemsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition].episodeId == items[newPosition].episodeId
            override fun areContentsTheSame(oldPosition: Int, newPosition: Int): Boolean =
                old[oldPosition] == items[newPosition]
        }, false)
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = items.size

    fun itemCountNow(): Int = items.size

    fun findPosition(episodeId: Long): Int = items.indexOfFirst { it.episodeId == episodeId }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val b = ItemContinueCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        val density = parent.context.resources.displayMetrics.density
        val cardHeight = (132 * density).toInt()
        if (gridMode) {
            val m = (6 * density).toInt()
            b.root.layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                cardHeight,
            ).apply {
                setMargins(m, m, m, m)
            }
        } else {
            b.root.layoutParams = RecyclerView.LayoutParams(
                (318 * density).toInt(),
                cardHeight,
            ).apply {
                marginEnd = (12 * density).toInt()
                topMargin = (4 * density).toInt()
                bottomMargin = (4 * density).toInt()
            }
        }
        b.posterFrame.clipToOutline = true
        b.root.tvFocus(if (gridMode) 1.035f else 1.045f)
        return VH(b)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val b = holder.binding
        val ctx = b.root.context
        val density = ctx.resources.displayMetrics.density

        b.root.tag = entry.episodeId
        b.root.setBackgroundResource(if (removeMode) R.drawable.bg_continue_remove else R.drawable.bg_continue)
        val removeLabel = if (removeMode) "Rimuovi episodio" else "Rimuovi dai progressi"
        b.btnRemoveCard.text = if (removeMode) "✕  Rimuovi" else "✕"
        b.btnRemoveCard.contentDescription = removeLabel
        b.btnRemoveCard.setTextColor(
            ContextCompat.getColor(ctx, if (removeMode) R.color.danger else R.color.text_soft)
        )

        b.tvEpBadge.text = if (entry.episodeNumber.isNotBlank()) "EP ${entry.episodeNumber}" else "EP"
        val lang = Format.langLabel(entry.language)
        if (lang.isNotEmpty()) {
            b.tvLangBadge.text = lang
            b.tvLangBadge.setBackgroundResource(
                if (lang == "ITA") R.drawable.bg_badge_dub else R.drawable.bg_badge_dark
            )
            b.tvLangBadge.visibility = View.VISIBLE
        } else {
            b.tvLangBadge.visibility = View.GONE
        }
        b.tvQualityBadge.text = if (entry.quality > 0) "${entry.quality}p" else ""
        b.tvTitle.text = entry.title

        b.tvTime.text = Format.continueTime(entry.positionMs, entry.durationMs)
        val remaining = Format.remainingLabel(entry.positionMs, entry.durationMs)
        if (remaining.isNotEmpty()) {
            b.tvRemaining.text = remaining
            b.tvRemaining.visibility = View.VISIBLE
        } else {
            b.tvRemaining.visibility = View.GONE
        }
        b.progress.progress = (entry.progress * 1000f).toInt().coerceIn(0, 1000)

        ImageLoader.load(b.imgPoster, entry.posterUrl, (76 * density).toInt(), (108 * density).toInt())

        b.btnRemoveCard.setOnClickListener { onRemove(entry) }
        b.root.setOnClickListener {
            if (removeMode) onRemove(entry) else onClick(entry)
        }
        b.root.setOnLongClickListener {
            showCardMenu(ctx, entry)
            true
        }
        b.root.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_MENU,
                    KeyEvent.KEYCODE_DEL,
                    KeyEvent.KEYCODE_FORWARD_DEL,
                    -> {
                        showCardMenu(ctx, entry)
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        }
    }

    private fun showCardMenu(ctx: android.content.Context, entry: ContinueEntry) {
        AlertDialog.Builder(ctx)
            .setTitle("${entry.title} · Ep ${entry.episodeNumber}")
            .setItems(arrayOf("Riprendi episodio", "Rimuovi da «Continua a guardare»")) { _, which ->
                when (which) {
                    0 -> onClick(entry)
                    1 -> onRemove(entry)
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    override fun onViewRecycled(holder: VH) {
        ImageLoader.cancel(holder.binding.imgPoster)
        super.onViewRecycled(holder)
    }

    class VH(val binding: ItemContinueCardBinding) : RecyclerView.ViewHolder(binding.root)
}
