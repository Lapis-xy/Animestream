package com.animestream.tv.ui

import android.app.AlertDialog
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.recyclerview.widget.GridLayoutManager
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenListBinding
import com.animestream.tv.util.tvFocus

/**
 * AnimeUnity-style "La mia lista" with synced category tabs:
 * Continua (episode progress) · Da vedere · In visione · Completati.
 */
class ListScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenListBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private enum class Tab { CONTINUE, PLAN, WATCHING, COMPLETED }
    private var currentTab = Tab.CONTINUE

    private val continueAdapter = ContinueAdapter(
        gridMode = true,
        onClick = { ResumeHelper.resume(activity, it) },
        onRemove = {
            WatchStore.removeContinue(it.episodeId)
            SyncManager.requestSync()
            Toast.makeText(activity, "Rimosso da «Continua a guardare»", Toast.LENGTH_SHORT).show()
            refresh()
        },
    )

    private val animeGridAdapter = AnimeCardAdapter(
        isGrid = true,
        onLongClick = { showMoveDialog(it) },
        onClick = { openDetail(activity, it) },
    )

    init {
        val screenWidthDp = activity.resources.configuration.screenWidthDp
        val continueCols = (screenWidthDp / 300).coerceIn(2, 3)
        val cols = (screenWidthDp / 160).coerceAtLeast(4)
        b.rvContinueList.layoutManager = GridLayoutManager(activity, continueCols)
        b.rvContinueList.adapter = continueAdapter
        b.rvContinueList.itemAnimator = null

        b.rvAnimeGrid.layoutManager = GridLayoutManager(activity, cols)
        b.rvAnimeGrid.adapter = animeGridAdapter
        b.rvAnimeGrid.itemAnimator = null

        val tabs = listOf(
            b.tabContinue to Tab.CONTINUE,
            b.tabPlan to Tab.PLAN,
            b.tabWatching to Tab.WATCHING,
            b.tabCompleted to Tab.COMPLETED,
        )
        for ((chip, tab) in tabs) {
            chip.tvFocus(1.05f, false)
            chip.setOnClickListener {
                currentTab = tab
                if (tab != Tab.CONTINUE) continueAdapter.removeMode = false
                refresh()
            }
        }
        b.btnListRemoveMode.tvFocus(1.05f, false)
        b.btnListRemoveMode.setOnClickListener {
            continueAdapter.removeMode = !continueAdapter.removeMode
            refresh()
        }
    }

    private fun refresh() {
        val continueItems = WatchStore.continueEntries()
        val planItems = WatchStore.savedAnimeByStatus(ListStatus.PLAN)
        val watchingItems = WatchStore.savedAnimeByStatus(ListStatus.WATCHING)
        val completedItems = WatchStore.savedAnimeByStatus(ListStatus.COMPLETED)

        b.tabContinue.text = "Continua (${continueItems.size})"
        b.tabPlan.text = "Da vedere (${planItems.size})"
        b.tabWatching.text = "In visione (${watchingItems.size})"
        b.tabCompleted.text = "Completati (${completedItems.size})"

        b.tabContinue.isSelected = currentTab == Tab.CONTINUE
        b.tabPlan.isSelected = currentTab == Tab.PLAN
        b.tabWatching.isSelected = currentTab == Tab.WATCHING
        b.tabCompleted.isSelected = currentTab == Tab.COMPLETED

        if (currentTab == Tab.CONTINUE) {
            if (continueItems.isEmpty()) continueAdapter.removeMode = false
            b.rvContinueList.visibility = View.VISIBLE
            b.rvAnimeGrid.visibility = View.GONE
            b.btnListRemoveMode.visibility = if (continueItems.isNotEmpty()) View.VISIBLE else View.GONE
            b.btnListRemoveMode.isSelected = continueAdapter.removeMode
            b.btnListRemoveMode.text = if (continueAdapter.removeMode) "Fine" else "Rimuovi"
            b.tvListHint.text = if (continueAdapter.removeMode) {
                "OK: rimuovi subito  ·  premi «Fine» per uscire"
            } else {
                "OK: riprendi  ·  «Rimuovi» o tieni premuto OK per eliminare"
            }
            continueAdapter.submit(continueItems)
            b.tvEmpty.visibility = if (continueItems.isEmpty()) View.VISIBLE else View.GONE
            b.tvEmpty.text = "Non hai ancora episodi da riprendere.\nApri un anime dalla Home e inizia a guardare."
        } else {
            b.btnListRemoveMode.visibility = View.GONE
            b.rvContinueList.visibility = View.GONE
            b.rvAnimeGrid.visibility = View.VISIBLE
            b.tvListHint.text = "OK: apri scheda  ·  tieni premuto OK: sposta o rimuovi"
            val list = when (currentTab) {
                Tab.PLAN -> planItems
                Tab.WATCHING -> watchingItems
                Tab.COMPLETED -> completedItems
                Tab.CONTINUE -> emptyList()
            }
            animeGridAdapter.submit(list)
            b.tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
            b.tvEmpty.text = when (currentTab) {
                Tab.PLAN -> "Nessun anime in «Da vedere».\nApri una scheda anime e premi «+ Da vedere»."
                Tab.WATCHING -> "Nessun anime in «In visione».\nSposta un anime qui dalla scheda o tenendo premuto OK."
                Tab.COMPLETED -> "Nessun anime in «Completati».\nSegna le serie finite dalla scheda anime."
                Tab.CONTINUE -> ""
            }
        }
    }

    private fun showMoveDialog(record: AnimeRecord) {
        val options = arrayOf(
            "Sposta in «Da vedere»",
            "Sposta in «In visione»",
            "Segna come «Completato»",
            "Rimuovi dalla lista",
        )
        AlertDialog.Builder(activity)
            .setTitle(record.title)
            .setItems(options) { _, which ->
                val newStatus = when (which) {
                    0 -> ListStatus.PLAN
                    1 -> ListStatus.WATCHING
                    2 -> ListStatus.COMPLETED
                    else -> null
                }
                WatchStore.setAnimeStatus(record, newStatus)
                SyncManager.requestSync()
                val msg = if (newStatus == null) "Rimosso dalla lista" else "Spostato in «${ListStatus.label(newStatus)}»"
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                refresh()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    override fun onShown() = refresh()

    override fun onResumed() = refresh()

    override fun onHidden() = Unit

    override fun focusInitial() {
        when (currentTab) {
            Tab.CONTINUE -> b.tabContinue
            Tab.PLAN -> b.tabPlan
            Tab.WATCHING -> b.tabWatching
            Tab.COMPLETED -> b.tabCompleted
        }.requestFocus()
    }
}
