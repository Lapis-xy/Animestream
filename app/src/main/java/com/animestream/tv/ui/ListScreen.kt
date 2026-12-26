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
 * AnimeUnity-style "La mia lista" matching desktop 1.9.0: header summary, four clickable
 * stat cards, section title, category tabs, continue grid and status-badged saved grid.
 */
class ListScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenListBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private enum class Tab(val key: String) {
        CONTINUE(ListControls.TAB_CONTINUE),
        WATCHING(ListControls.TAB_WATCHING),
        PLAN(ListControls.TAB_PLAN),
        COMPLETED(ListControls.TAB_COMPLETED),
    }

    private var currentTab = Tab.CONTINUE

    private val continueAdapter = ContinueAdapter(
        gridMode = true,
        onClick = { ResumeHelper.resume(activity, it) },
        onRemove = {
            WatchStore.removeContinue(it.episodeId)
            SyncManager.requestSync()
            Toast.makeText(activity, "Rimosso da «Continua a guardare»", Toast.LENGTH_SHORT).show()
            refresh()
            b.rvContinueList.post {
                if (b.root.findFocus() == null && b.rvContinueList.visibility == View.VISIBLE) {
                    b.rvContinueList.getChildAt(0)?.requestFocus()
                }
            }
        },
    )

    private val animeGridAdapter = AnimeCardAdapter(
        isGrid = true,
        onLongClick = { showMoveDialog(it) },
        onClick = { openDetail(activity, it) },
    )

    private val tabsByKey: Map<String, android.widget.TextView> get() = mapOf(
        ListControls.TAB_CONTINUE to b.tabContinue,
        ListControls.TAB_WATCHING to b.tabWatching,
        ListControls.TAB_PLAN to b.tabPlan,
        ListControls.TAB_COMPLETED to b.tabCompleted,
    )

    private val statsByKey: Map<String, View> get() = mapOf(
        ListControls.TAB_CONTINUE to b.statCardContinue,
        ListControls.TAB_WATCHING to b.statCardWatching,
        ListControls.TAB_PLAN to b.statCardPlan,
        ListControls.TAB_COMPLETED to b.statCardCompleted,
    )

    init {
        // The rail takes the left 82dp: measure the remaining viewport like the desktop shell.
        val metrics = activity.resources.displayMetrics
        val screenWidthDp = activity.resources.configuration.screenWidthDp
        val availableDp = (screenWidthDp - 82).coerceAtLeast(320)
        val continueCols = (availableDp / 260).coerceIn(1, 6)
        val cols = (availableDp / 160).coerceAtLeast(4)
        b.listBackdropFrame.layoutParams = b.listBackdropFrame.layoutParams.apply {
            height = minOf((0.95f * metrics.heightPixels).toInt(), (0.54f * metrics.widthPixels).toInt())
        }
        b.rvContinueList.layoutManager = GridLayoutManager(activity, continueCols)
        b.rvContinueList.adapter = continueAdapter
        b.rvContinueList.itemAnimator = null

        b.rvAnimeGrid.layoutManager = GridLayoutManager(activity, cols)
        b.rvAnimeGrid.adapter = animeGridAdapter
        b.rvAnimeGrid.itemAnimator = null

        for ((key, chip) in tabsByKey) {
            chip.tvFocus(1.05f, false)
            chip.setOnClickListener { selectTab(key) }
        }
        for ((key, stat) in statsByKey) {
            stat.tvFocus(1.04f, false)
            stat.setOnClickListener { selectTab(key) }
        }

        b.btnListRemoveMode.tvFocus(1.05f, false)
        b.btnListRemoveMode.setOnClickListener {
            if (WatchStore.continueEntries().isEmpty()) {
                continueAdapter.removeMode = false
            } else {
                continueAdapter.removeMode = !continueAdapter.removeMode
            }
            refresh()
            if (b.btnListRemoveMode.visibility == View.VISIBLE) b.btnListRemoveMode.requestFocus()
        }

        b.btnListEmptyCta.tvFocus(1.04f, false)
        b.btnListEmptyCta.setOnClickListener { activity.showTab(MainActivity.TAB_SEARCH) }

        refresh()
    }

    private fun selectTab(key: String) {
        val tab = Tab.values().firstOrNull { it.key == key } ?: return
        currentTab = tab
        if (tab != Tab.CONTINUE) continueAdapter.removeMode = false
        refresh()
    }

    private fun refresh() {
        val continueItems = WatchStore.continueEntries()
        val planItems = WatchStore.savedAnimeByStatus(ListStatus.PLAN)
        val watchingItems = WatchStore.savedAnimeByStatus(ListStatus.WATCHING)
        val completedItems = WatchStore.savedAnimeByStatus(ListStatus.COMPLETED)

        b.statContinue.text = ListControls.count(continueItems.size)
        b.statWatching.text = ListControls.count(watchingItems.size)
        b.statPlan.text = ListControls.count(planItems.size)
        b.statCompleted.text = ListControls.count(completedItems.size)
        b.tvListSummary.text = ListControls.summary(
            continueItems.size,
            watchingItems.size,
            completedItems.size,
        )
        b.tvListSectionTitle.text = ListControls.sectionTitle(currentTab.key)

        val tabLabels = mapOf(
            ListControls.TAB_CONTINUE to "Continua",
            ListControls.TAB_WATCHING to "In visione",
            ListControls.TAB_PLAN to "Da vedere",
            ListControls.TAB_COMPLETED to "Conclusi",
        )
        for ((key, chip) in tabsByKey) {
            chip.text = tabLabels[key]
            chip.isSelected = key == currentTab.key
        }
        for ((key, stat) in statsByKey) {
            stat.isSelected = key == currentTab.key
        }

        val empty = ListControls.emptyCopy(currentTab.key)
        b.tvListEmptyMark.text = empty.mark
        b.tvListEmptyTitle.text = empty.title
        b.tvListEmptyCopy.text = empty.message
        b.btnListEmptyCta.text = empty.cta

        if (currentTab == Tab.CONTINUE) {
            if (continueItems.isEmpty()) continueAdapter.removeMode = false
            b.continueSubheadingRow.visibility =
                if (continueItems.isNotEmpty()) View.VISIBLE else View.GONE
            b.tvContinueCount.text = ListControls.continueSubheading(continueItems.size)
            b.rvContinueList.visibility = View.VISIBLE
            b.rvAnimeGrid.visibility = View.GONE
            b.btnListRemoveMode.visibility =
                if (continueItems.isNotEmpty()) View.VISIBLE else View.GONE
            b.btnListRemoveMode.isSelected = continueAdapter.removeMode
            b.btnListRemoveMode.text = if (continueAdapter.removeMode) "Fine" else "Rimuovi"
            b.tvListHint.text = if (continueAdapter.removeMode) {
                "OK: rimuovi subito  ·  premi «Fine» per uscire"
            } else {
                "OK: riprendi  ·  «Rimuovi» o tieni premuto OK per eliminare"
            }
            continueAdapter.submit(continueItems)
            val isEmpty = continueItems.isEmpty()
            b.rvContinueList.visibility = if (isEmpty) View.GONE else View.VISIBLE
            b.listEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        } else {
            b.btnListRemoveMode.visibility = View.GONE
            b.continueSubheadingRow.visibility = View.GONE
            b.rvContinueList.visibility = View.GONE
            b.rvAnimeGrid.visibility = View.VISIBLE
            b.tvListHint.text = "OK: apri scheda  ·  tieni premuto OK: sposta o rimuovi"
            val list = when (currentTab) {
                Tab.PLAN -> planItems
                Tab.WATCHING -> watchingItems
                Tab.COMPLETED -> completedItems
                Tab.CONTINUE -> emptyList()
            }
            animeGridAdapter.submit(list, ListControls.statusBadge(currentTab.key))
            val isEmpty = list.isEmpty()
            b.rvAnimeGrid.visibility = if (isEmpty) View.GONE else View.VISIBLE
            b.listEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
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
                val msg = if (newStatus == null) {
                    "Rimosso dalla lista"
                } else {
                    "Spostato in «${ListControls.statusBadge(
                        when (newStatus) {
                            ListStatus.PLAN -> ListControls.TAB_PLAN
                            ListStatus.WATCHING -> ListControls.TAB_WATCHING
                            else -> ListControls.TAB_COMPLETED
                        }
                    )}»"
                }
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
        if (currentTab == Tab.CONTINUE && continueAdapter.itemCountNow() > 0) {
            val card = b.rvContinueList.getChildAt(0)
            if (card != null) {
                card.requestFocus()
            } else {
                b.rvContinueList.post {
                    if (currentTab == Tab.CONTINUE && b.rvContinueList.visibility == View.VISIBLE) {
                        b.rvContinueList.getChildAt(0)?.requestFocus()
                    }
                }
            }
            return
        }
        tabsByKey[currentTab.key]?.requestFocus()
    }
}
