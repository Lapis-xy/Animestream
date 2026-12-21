package com.animestream.tv.ui

import android.view.LayoutInflater
import android.view.View
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.AniListApi
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenHomeBinding
import com.animestream.tv.databinding.ViewHomeRowBinding
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.parseHexColor
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.launch

/**
 * Home in the style of the AnimeTV app: a full-bleed hero with banner, plot and a
 * "Guarda ora" pill, an optional trailer button (AniList), a "Continua a guardare" row
 * from local state, and horizontal rows of poster cards loaded from AnimeUnity.
 */
class HomeScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenHomeBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private class Row(
        val binding: ViewHomeRowBinding,
        val adapter: AnimeCardAdapter,
        val loader: suspend () -> List<AnimeRecord>,
        val isTrending: Boolean = false,
    )

    private val rows = ArrayList<Row>()

    private val continueAdapter = ContinueAdapter(
        fullWidth = false,
        hint = "OK per riprendere",
        onClick = { ResumeHelper.resume(activity, it) },
        onLongClick = {
            WatchStore.removeContinue(it.episodeId)
            refreshContinue()
        },
    )

    private var heroItems: List<AnimeRecord> = emptyList()
    private var heroIndex = 0
    private var heroTrailerId: String? = null
    private var trailerToken = 0
    private var loadedOnce = false

    private val heroTick = object : Runnable {
        override fun run() {
            if (view.visibility != View.VISIBLE) return
            if (heroItems.size > 1 && !heroHasFocus()) {
                heroIndex = (heroIndex + 1) % heroItems.size
                showHero()
            }
            b.root.postDelayed(this, HERO_INTERVAL_MS)
        }
    }

    init {
        b.btnHeroWatch.tvFocus(1.05f, false)
        b.btnHeroTrailer.tvFocus(1.05f, false)
        b.tvHeroPrev.tvFocus(1.1f, false)
        b.tvHeroNext.tvFocus(1.1f, false)

        b.rvContinue.layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        b.rvContinue.adapter = continueAdapter
        b.rvContinue.itemAnimator = null

        b.btnHeroWatch.setOnClickListener {
            heroItems.getOrNull(heroIndex)?.let { openDetail(activity, it) }
        }
        b.btnHeroTrailer.setOnClickListener {
            heroTrailerId?.let { TrailerActivity.start(activity, it) }
        }
        b.tvHeroPrev.setOnClickListener { moveHero(-1) }
        b.tvHeroNext.setOnClickListener { moveHero(1) }

        addRow("Di tendenza", isTrending = true) { AnimeUnityApi.archive(sortBy = "members").items }
        addRow("Ultimi aggiunti") { AnimeUnityApi.archive(sortBy = "latest").items }
        addRow("Doppiati in italiano") { AnimeUnityApi.archive(language = "ita", sortBy = "members").items }
        addRow("In corso") { AnimeUnityApi.archive(status = "ongoing", sortBy = "members").items }
    }

    // ------------------------------------------------------------------ //

    private fun addRow(title: String, isTrending: Boolean = false, loader: suspend () -> List<AnimeRecord>) {
        val rowBinding = ViewHomeRowBinding.inflate(LayoutInflater.from(activity), b.rowsContainer, false)
        rowBinding.tvRowTitle.text = title
        val adapter = AnimeCardAdapter(isGrid = false) { openDetail(activity, it) }
        rowBinding.rvRow.layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        rowBinding.rvRow.adapter = adapter
        rowBinding.rvRow.itemAnimator = null
        b.rowsContainer.addView(rowBinding.root)
        rows.add(Row(rowBinding, adapter, loader, isTrending))
    }

    private fun loadRow(row: Row) {
        row.binding.tvRowStatus.visibility = View.VISIBLE
        row.binding.tvRowStatus.text = "Caricamento…"
        row.binding.tvRowStatus.setTextColor(ContextCompat.getColor(activity, R.color.muted))
        row.binding.tvRowStatus.isFocusable = false
        row.binding.tvRowStatus.isClickable = false
        row.binding.tvRowStatus.setOnClickListener(null)
        activity.lifecycleScope.launch {
            val result = runCatching { row.loader() }
            result.onSuccess { list ->
                row.adapter.submit(list)
                row.binding.tvRowStatus.visibility = View.GONE
                if (row.isTrending) applyHero(list)
            }.onFailure { e ->
                row.binding.tvRowStatus.setTextColor(ContextCompat.getColor(activity, R.color.primary))
                row.binding.tvRowStatus.text = "⚠ ${e.message ?: "Errore di rete"} — premi OK per riprovare"
                row.binding.tvRowStatus.isFocusable = true
                row.binding.tvRowStatus.isClickable = true
                row.binding.tvRowStatus.setOnClickListener { loadRow(row) }
                row.binding.tvRowStatus.tvFocus(1.0f, elevate = false)
            }
        }
    }

    // ------------------------------------------------------------------ // HERO

    private fun applyHero(list: List<AnimeRecord>) {
        heroItems = list.filter { it.bannerUrl.isNotBlank() || it.posterUrl.isNotBlank() }.take(5)
        heroIndex = 0
        if (heroItems.isEmpty()) {
            b.tvHeroTitle.text = "Nessun contenuto disponibile"
            b.tvHeroMeta.text = ""
            b.tvHeroPlot.visibility = View.GONE
            return
        }
        showHero()
        restartHeroTimer()
    }

    private fun showHero() {
        val item = heroItems.getOrNull(heroIndex) ?: return
        heroTrailerId = null
        b.btnHeroTrailer.visibility = View.GONE
        b.tvHeroDots.text = "${heroIndex + 1} / ${heroItems.size}"
        b.tvHeroTitle.text = item.title
        b.tvHeroMeta.text = item.metaLine()
        if (item.plot.isBlank()) {
            b.tvHeroPlot.visibility = View.GONE
        } else {
            b.tvHeroPlot.visibility = View.VISIBLE
            b.tvHeroPlot.text = item.plot
        }
        parseHexColor(item.posterColor)?.let { b.imgHero.setBackgroundColor(it) }
        val density = activity.resources.displayMetrics.density
        val widthPx = activity.resources.displayMetrics.widthPixels.coerceAtMost(1280)
        ImageLoader.load(
            b.imgHero,
            item.bannerUrl.ifBlank { item.posterUrl },
            widthPx,
            (360 * density).toInt(),
        )

        val token = ++trailerToken
        val anilistId = item.anilistId
        if (anilistId != null && anilistId > 0) {
            activity.lifecycleScope.launch {
                val youtubeId = AniListApi.trailer(anilistId)
                if (token == trailerToken && !youtubeId.isNullOrBlank()) {
                    heroTrailerId = youtubeId
                    b.btnHeroTrailer.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun moveHero(delta: Int) {
        if (heroItems.size <= 1) return
        heroIndex = (heroIndex + delta + heroItems.size) % heroItems.size
        showHero()
        restartHeroTimer()
    }

    private fun heroHasFocus(): Boolean =
        b.btnHeroWatch.isFocused || b.btnHeroTrailer.isFocused ||
            b.tvHeroPrev.isFocused || b.tvHeroNext.isFocused

    private fun restartHeroTimer() {
        b.root.removeCallbacks(heroTick)
        if (heroItems.size > 1) b.root.postDelayed(heroTick, HERO_INTERVAL_MS)
    }

    // ------------------------------------------------------------------ //

    private fun refreshContinue() {
        val entries = WatchStore.continueEntries()
        continueAdapter.submit(entries)
        b.rowContinue.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Returning from the player/detail must show fresh "Continua a guardare" progress. */
    override fun onResumed() {
        refreshContinue()
        restartHeroTimer()
    }

    override fun onShown() {
        refreshContinue()
        if (!loadedOnce) {
            loadedOnce = true
            rows.forEach(::loadRow)
        }
        restartHeroTimer()
    }

    override fun onHidden() {
        b.root.removeCallbacks(heroTick)
    }

    override fun focusInitial() {
        b.homeScroll.scrollTo(0, 0)
        b.btnHeroWatch.requestFocus()
    }

    private companion object {
        const val HERO_INTERVAL_MS = 9_000L
    }
}
