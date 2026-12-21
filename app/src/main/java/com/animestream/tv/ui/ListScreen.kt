package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenListBinding

/** "La mia lista": everything in progress, read from local state only. */
class ListScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenListBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val adapter = ContinueAdapter(
        fullWidth = true,
        hint = "OK: riprendi  ·  tieni premuto OK: rimuovi",
        onClick = { ResumeHelper.resume(activity, it) },
        onLongClick = {
            WatchStore.removeContinue(it.episodeId)
            refresh()
        },
    )

    init {
        b.rvList.layoutManager = LinearLayoutManager(activity)
        b.rvList.adapter = adapter
        b.rvList.itemAnimator = null
    }

    private fun refresh() {
        val entries = WatchStore.continueEntries()
        adapter.submit(entries)
        b.tvEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
    }

    override fun onShown() = refresh()

    override fun onResumed() = refresh()

    override fun onHidden() = Unit

    override fun focusInitial() {
        b.rvList.post {
            b.rvList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }
}
