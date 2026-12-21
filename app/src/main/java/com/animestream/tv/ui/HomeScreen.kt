package com.animestream.tv.ui

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenHomeBinding
import com.animestream.tv.databinding.ViewHomeRowBinding
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.parseHexColor
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.launch

/**
 * Full-bleed Home inspired by AnimeTV Fork: vibrant hero fading behind the floating top bar,
 * green "Guarda ora ▶" pill with inline star rating and metadata, carousel indicator dots,
 * "Aggiornati di recente" peeking right below the hero, and curated horizontal rows.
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
        gridMode = false,
        onClick = { ResumeHelper.resume(activity, it) },
        onRemove = {
            WatchStore.removeContinue(it.episodeId)
            SyncManager.requestSync()
            Toast.makeText(activity, "Rimosso da «Continua a guardare»", Toast.LENGTH_SHORT).show()
            refreshContinue()
        },
    )

    private var heroItems: List<AnimeRecord> = emptyList()
    private var heroIndex = 0
    private var loadedOnce = false

    private val heroTick = object : Runnable {
        override fun run() {
            if (view.visibility != View.VISIBLE) return
            if (heroItems.size > 1 && !b.btnHeroWatch.isFocused) {
                heroIndex = (heroIndex + 1) % heroItems.size
                showHero()
            }
            b.root.postDelayed(this, HERO_INTERVAL_MS)
        }
    }

    init {
        b.btnHeroWatch.tvFocus(1.06f, false)
        b.btnHeroWatch.setOnClickListener {
            heroItems.getOrNull(heroIndex)?.let { openDetail(activity, it) }
        }
        // D-pad left/right on the hero CTA flips carousel slides smoothly.
        b.btnHeroWatch.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        moveHero(-1)
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        moveHero(1)
                        true
                    }
                    else -> false
                }
            } else {
                false
            }
        }

        b.rvContinue.layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        b.rvContinue.adapter = continueAdapter
        b.rvContinue.itemAnimator = null
        b.btnHomeRemoveMode.tvFocus(1.05f, false)
        b.btnHomeRemoveMode.setOnClickListener {
            continueAdapter.removeMode = !continueAdapter.removeMode
            refreshContinue()
        }

        addRow("Aggiornati di recente") { AnimeUnityApi.archive(sortBy = "latest").items }
        addRow("Di tendenza", isTrending = true) { AnimeUnityApi.archive(sortBy = "members").items }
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
        heroItems = list.filter { it.bannerUrl.isNotBlank() || it.posterUrl.isNotBlank() }.take(7)
        heroIndex = 0
        if (heroItems.isEmpty()) {
            b.tvHeroTitle.text = "Nessun contenuto disponibile"
            b.tvHeroMeta.text = ""
            b.tvHeroRating.visibility = View.GONE
            b.tvHeroPlot.visibility = View.GONE
            b.heroDotsContainer.removeAllViews()
            return
        }
        showHero()
        restartHeroTimer()
    }

    private fun showHero() {
        val item = heroItems.getOrNull(heroIndex) ?: return
        b.tvHeroTitle.text = item.title
        val score = item.score?.trim().orEmpty()
        if (score.isNotEmpty() && score != "0" && score != "0.0") {
            b.tvHeroRating.text = "★ $score"
            b.tvHeroRating.visibility = View.VISIBLE
        } else {
            b.tvHeroRating.visibility = View.GONE
        }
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
            (408 * density).toInt(),
        )
        renderDots()
    }

    private fun renderDots() {
        val container = b.heroDotsContainer
        container.removeAllViews()
        if (heroItems.size <= 1) return
        val density = activity.resources.displayMetrics.density
        for (i in heroItems.indices) {
            val active = i == heroIndex
            val dot = View(activity).apply {
                setBackgroundResource(
                    if (active) R.drawable.bg_hero_dot_active else R.drawable.bg_hero_dot_inactive
                )
            }
            val w = ((if (active) 26 else 7) * density).toInt()
            val h = (7 * density).toInt()
            val lp = LinearLayout.LayoutParams(w, h).apply {
                marginStart = (5 * density).toInt()
            }
            container.addView(dot, lp)
        }
    }

    private fun moveHero(delta: Int) {
        if (heroItems.size <= 1) return
        heroIndex = (heroIndex + delta + heroItems.size) % heroItems.size
        showHero()
        restartHeroTimer()
    }

    private fun restartHeroTimer() {
        b.root.removeCallbacks(heroTick)
        if (heroItems.size > 1) b.root.postDelayed(heroTick, HERO_INTERVAL_MS)
    }

    // ------------------------------------------------------------------ //

    private fun refreshContinue() {
        val entries = WatchStore.continueEntries()
        if (entries.isEmpty()) continueAdapter.removeMode = false
        b.btnHomeRemoveMode.isSelected = continueAdapter.removeMode
        b.btnHomeRemoveMode.text = if (continueAdapter.removeMode) "Fine" else "Rimuovi"
        continueAdapter.submit(entries)
        b.rowContinue.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
    }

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
