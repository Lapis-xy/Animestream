package com.animestream.tv.ui

import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.ArchiveCache
import com.animestream.tv.data.ArchiveCacheStore
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ScreenHomeBinding
import com.animestream.tv.databinding.ViewHomeRowBinding
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.parseHexColor
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Full-bleed Home matching desktop 1.9.0: cinematic hero with genres, list toggle,
 * arrows and clickable dots; continue watching carousel; curated rows with skeleton,
 * empty/error states and scroll arrows.
 */
class HomeScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenHomeBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private class Row(
        val binding: ViewHomeRowBinding,
        val adapter: AnimeCardAdapter,
        val cacheKey: String,
        val loader: suspend () -> List<AnimeRecord>,
        val isTrending: Boolean = false,
    ) {
        var loaded = false
        var loading = false
        var hasCachedData = false
        var lastRevalidatedAtMs = 0L
    }

    private val rows = ArrayList<Row>()

    private val continueAdapter = ContinueAdapter(
        gridMode = false,
        onClick = { ResumeHelper.resume(activity, it) },
        onRemove = { entry ->
            try {
                WatchStore.removeContinue(entry.episodeId)
                SyncManager.requestSync()
                Toast.makeText(activity, "Rimosso da «Continua a guardare»", Toast.LENGTH_SHORT).show()
                refreshContinue()
            } catch (e: Exception) {
                Toast.makeText(
                    activity,
                    "Impossibile rimuovere: ${e.message ?: "errore di rete"}",
                    Toast.LENGTH_SHORT,
                ).show()
            }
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
                scheduleHeroTimer()
            }
        }
    }

    init {
        applyHeroMetrics()
        b.btnHeroWatch.tvFocus(1.06f, false)
        b.btnHeroAddToList.tvFocus(1.05f, false)
        b.btnHeroPrev.tvFocus(1.05f, false)
        b.btnHeroNext.tvFocus(1.05f, false)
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
        b.btnHeroWatch.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) stopHeroTimer() else scheduleHeroTimer()
        }
        b.btnHeroAddToList.setOnClickListener { addHeroToList() }
        b.btnHeroPrev.setOnClickListener { moveHero(-1) }
        b.btnHeroNext.setOnClickListener { moveHero(1) }

        b.rvContinue.layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        b.rvContinue.adapter = continueAdapter
        b.rvContinue.itemAnimator = null
        attachCarouselArrows(b.rvContinue, b.btnContinuePrev, b.btnContinueNext)
        b.btnHomeRemoveMode.tvFocus(1.05f, false)
        b.btnHomeRemoveMode.setOnClickListener {
            if (continueAdapter.itemCountNow() == 0) {
                continueAdapter.removeMode = false
            } else {
                continueAdapter.removeMode = !continueAdapter.removeMode
            }
            refreshContinue()
        }

        addRow("Aggiornati di recente", cacheKey = "home:latest") {
            AnimeUnityApi.archive(sortBy = "latest").items
        }
        addRow("Di tendenza", cacheKey = "home:trending", isTrending = true) {
            AnimeUnityApi.archive(sortBy = "members").items
        }
        addRow("Doppiati in italiano", cacheKey = "home:dub") {
            AnimeUnityApi.archive(language = "ita", sortBy = "members").items
        }
        addRow("In corso", cacheKey = "home:ongoing") {
            AnimeUnityApi.archive(status = "ongoing", sortBy = "members").items
        }
    }

    // ------------------------------------------------------------------ // ROWS

    /** Desktop 1.9.0 hero: min(520px, 58vh) with a 410px floor; 500px on narrow windows. */
    private fun heroHeightPx(): Int {
        val metrics = activity.resources.displayMetrics
        val widthDp = activity.resources.configuration.screenWidthDp
        return if (widthDp <= 620) {
            (500 * metrics.density).toInt()
        } else {
            minOf((520 * metrics.density).toInt(), (metrics.heightPixels * 0.58f).toInt())
                .coerceAtLeast((410 * metrics.density).toInt())
        }
    }

    private fun applyHeroMetrics() {
        val metrics = activity.resources.displayMetrics
        val density = metrics.density
        val widthDp = activity.resources.configuration.screenWidthDp
        val narrow = widthDp <= 620
        b.heroFrame.layoutParams = b.heroFrame.layoutParams.apply { height = heroHeightPx() }
        val horizontal = (if (narrow) 20f else (widthDp * 0.05f).coerceIn(24f, 76f)) * density
        b.heroContent.setPadding(
            horizontal.toInt(),
            b.heroContent.paddingTop,
            horizontal.toInt(),
            (42 * density).toInt(),
        )
        val titleSp = if (narrow) {
            (widthDp * 0.08f).coerceIn(27f, 38f)
        } else {
            (widthDp * 4f / 100f).coerceIn(30f, 54f)
        }
        b.tvHeroTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp)
        b.tvHeroPlot.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (narrow) 12f else 14f)
        val dotsLp = b.heroDotsContainer.layoutParams as android.widget.FrameLayout.LayoutParams
        dotsLp.marginEnd = ((if (narrow) 20 else 36) * density).toInt()
        dotsLp.bottomMargin = ((if (narrow) 19 else 34) * density).toInt()
        b.heroDotsContainer.layoutParams = dotsLp
    }

    private fun addRow(
        title: String,
        cacheKey: String,
        isTrending: Boolean = false,
        loader: suspend () -> List<AnimeRecord>,
    ) {
        val rowBinding = ViewHomeRowBinding.inflate(LayoutInflater.from(activity), b.rowsContainer, false)
        rowBinding.tvRowTitle.text = title
        if (isTrending) {
            // Desktop [data-row="trending"] .section-title::before: 7dp pink-to-coral dot.
            val density = activity.resources.displayMetrics.density
            val size = (7 * density).toInt()
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                gradientType = GradientDrawable.LINEAR_GRADIENT
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(0xFFF22958.toInt(), 0xFFFF653B.toInt())
                setSize(size, size)
                setBounds(0, 0, size, size)
            }
            rowBinding.tvRowTitle.setCompoundDrawablesRelative(dot, null, null, null)
            rowBinding.tvRowTitle.compoundDrawablePadding = (9 * density).toInt()
        }
        rowBinding.btnRowPrev.tvFocus(1.05f, false)
        rowBinding.btnRowNext.tvFocus(1.05f, false)
        val adapter = AnimeCardAdapter(isGrid = false) { openDetail(activity, it) }
        rowBinding.rvRow.layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
        rowBinding.rvRow.adapter = adapter
        rowBinding.rvRow.itemAnimator = null
        b.rowsContainer.addView(rowBinding.root)
        val row = Row(rowBinding, adapter, cacheKey, loader, isTrending)
        attachCarouselArrows(rowBinding.rvRow, rowBinding.btnRowPrev, rowBinding.btnRowNext)
        rows.add(row)
    }

    private fun attachCarouselArrows(
        rv: RecyclerView,
        prev: TextView,
        next: TextView,
    ) {
        val scrollDir = { direction: Int ->
            val density = activity.resources.displayMetrics.density
            val step = maxOf(rv.width * 0.8f, 320f * density).toInt()
            rv.smoothScrollBy(direction * step, 0)
        }
        prev.setOnClickListener { scrollDir(-1) }
        next.setOnClickListener { scrollDir(1) }
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                updateCarouselArrows(recyclerView, prev, next)
            }
        })
        rv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateCarouselArrows(rv, prev, next)
        }
    }

    private fun updateCarouselArrows(rv: RecyclerView, prev: TextView, next: TextView) {
        if (rv.layoutManager !is LinearLayoutManager) return
        val canLeft = rv.canScrollHorizontally(-1)
        val canRight = rv.canScrollHorizontally(1)
        val overflow = canLeft || canRight
        if (!overflow) {
            prev.visibility = View.GONE
            next.visibility = View.GONE
            return
        }
        prev.visibility = View.VISIBLE
        next.visibility = View.VISIBLE
        applyArrowState(prev, canLeft)
        applyArrowState(next, canRight)
    }

    private fun applyArrowState(arrow: TextView, enabled: Boolean) {
        arrow.isEnabled = enabled
        arrow.isClickable = enabled
        arrow.isFocusable = enabled
        arrow.alpha = if (enabled) 1f else 0.35f
    }

    private fun loadRow(row: Row) {
        if (row.loading) return
        row.loading = true
        showRowLoading(row)
        activity.lifecycleScope.launch {
            // 1) Stale data first: cached items render immediately, no spinner or skeleton.
            if (!row.loaded) {
                val cached = try {
                    withContext(Dispatchers.IO) { ArchiveCache.get(row.cacheKey) }
                } catch (e: CancellationException) {
                    row.loading = false
                    setRowSkeleton(row, false)
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (!cached.isNullOrEmpty()) {
                    row.hasCachedData = true
                    applyRowItems(row, cached)
                    if (row.isTrending) applyHero(cached)
                    setRowSkeleton(row, false)
                    showRowStatus(row, "Aggiornamento…", R.color.muted, retry = null)
                }
            }

            // 2) Revalidate in background (first load and explicit retries).
            val result = try {
                Result.success(row.loader())
            } catch (e: CancellationException) {
                row.loading = false
                setRowSkeleton(row, false)
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            row.loading = false
            row.lastRevalidatedAtMs = System.currentTimeMillis()
            result.onSuccess { list ->
                row.loaded = true
                row.hasCachedData = list.isNotEmpty()
                applyRowItems(row, list)
                if (row.isTrending) applyHero(list)
                setRowSkeleton(row, false)
                hideRowStatus(row)
                if (list.isNotEmpty()) {
                    // Persist off the main thread; a disk error only loses the cache shortcut.
                    activity.lifecycleScope.launch(Dispatchers.IO) {
                        runCatching { ArchiveCache.put(row.cacheKey, list) }
                    }
                }
            }.onFailure { e ->
                setRowSkeleton(row, false)
                row.binding.tvRowEmpty.visibility = View.GONE
                if (row.isTrending && heroItems.isEmpty()) {
                    heroItems = emptyList()
                    heroIndex = 0
                    stopHeroTimer()
                    showEmptyHero()
                }
                val msg = e.message ?: "Errore di rete"
                showRowStatus(row, "Errore: $msg - premi Invio per riprovare", R.color.error_accent) {
                    loadRow(row)
                }
            }
        }
    }

    private fun applyRowItems(row: Row, list: List<AnimeRecord>) {
        row.adapter.submit(list)
        row.binding.tvRowEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        row.binding.rvRow.post {
            row.binding.rvRow.scrollToPosition(0)
            updateCarouselArrows(row.binding.rvRow, row.binding.btnRowPrev, row.binding.btnRowNext)
        }
    }

    private fun showRowLoading(row: Row) {
        val hasData = row.adapter.itemCountNow() > 0
        row.binding.tvRowEmpty.visibility = View.GONE
        setRowSkeleton(row, !hasData)
        if (hasData) {
            showRowStatus(row, "Aggiornamento…", R.color.muted, retry = null)
        } else {
            row.binding.tvRowStatus.visibility = View.GONE
            row.binding.tvRowStatus.isFocusable = false
            row.binding.tvRowStatus.isClickable = false
            row.binding.tvRowStatus.setOnClickListener(null)
        }
    }

    private fun setRowSkeleton(row: Row, visible: Boolean) {
        row.binding.skeletonRow.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun showRowStatus(row: Row, text: String, colorRes: Int, retry: (() -> Unit)?) {
        val status = row.binding.tvRowStatus
        status.visibility = View.VISIBLE
        status.text = text
        status.setTextColor(ContextCompat.getColor(activity, colorRes))
        status.isFocusable = retry != null
        status.isClickable = retry != null
        status.setOnClickListener(retry?.let { action -> View.OnClickListener { action() } })
        if (retry != null) status.tvFocus(1.0f, elevate = false)
    }

    private fun hideRowStatus(row: Row) {
        val status = row.binding.tvRowStatus
        val hadFocus = status.isFocused
        status.visibility = View.GONE
        status.isFocusable = false
        status.isClickable = false
        status.setOnClickListener(null)
        if (hadFocus) {
            row.binding.rvRow.post { row.binding.rvRow.getChildAt(0)?.requestFocus() }
        }
    }

    // ------------------------------------------------------------------ // HERO

    private fun applyHero(list: List<AnimeRecord>) {
        val fresh = list.filter { it.bannerUrl.isNotBlank() || it.posterUrl.isNotBlank() }.take(7)
        if (fresh.isEmpty()) {
            heroItems = emptyList()
            heroIndex = 0
            stopHeroTimer()
            showEmptyHero()
            return
        }
        if (heroItems.map { it.id } == fresh.map { it.id }) {
            // Revalidation with the same hero items: refresh content without resetting rotation.
            if (heroItems != fresh) {
                heroItems = fresh
                showHero()
            }
            return
        }
        heroItems = fresh
        heroIndex = 0
        showHero()
        scheduleHeroTimer()
    }

    private fun showEmptyHero() {
        b.tvHeroTitle.text = "Nessun contenuto disponibile"
        b.tvHeroMeta.text = ""
        b.tvHeroRating.visibility = View.GONE
        b.tvHeroPlot.visibility = View.GONE
        b.heroGenresContainer.removeAllViews()
        b.heroGenresContainer.visibility = View.GONE
        b.heroDotsContainer.removeAllViews()
        b.btnHeroAddToList.visibility = View.GONE
        ImageLoader.cancel(b.imgHero)
        b.imgHero.setImageDrawable(null)
    }

    private fun showHero() {
        val item = heroItems.getOrNull(heroIndex) ?: run {
            showEmptyHero()
            return
        }
        b.tvHeroTitle.text = item.title.ifBlank { "Sconosciuto" }.uppercase(Locale.ITALIAN)
        renderGenres(item)
        val score = item.score?.trim().orEmpty()
        if (score.isNotEmpty() && score != "0" && score != "0.0") {
            b.tvHeroRating.text = "★ $score"
            b.tvHeroRating.visibility = View.VISIBLE
        } else {
            b.tvHeroRating.visibility = View.GONE
        }
        b.tvHeroMeta.text = item.metaLine(includeScore = false)
        updateHeroListButton(item)
        if (item.plot.isBlank()) {
            b.tvHeroPlot.visibility = View.GONE
        } else {
            b.tvHeroPlot.visibility = View.VISIBLE
            b.tvHeroPlot.text = item.plot
        }
        parseHexColor(item.posterColor)?.let { b.heroFrame.setBackgroundColor(it) }
        val density = activity.resources.displayMetrics.density
        val widthPx = activity.resources.displayMetrics.widthPixels.coerceAtMost(1280)
        val heightPx = heroHeightPx()
        ImageLoader.load(
            b.imgHero,
            item.bannerUrl.ifBlank { item.posterUrl },
            widthPx,
            heightPx,
        )
        // Warm the next hero banner so the automatic rotation does not flash a placeholder.
        if (heroItems.size > 1) {
            val next = heroItems[(heroIndex + 1) % heroItems.size]
            ImageLoader.preload(next.bannerUrl.ifBlank { next.posterUrl }, widthPx, heightPx)
        }
        renderDots()
    }

    private fun renderGenres(item: AnimeRecord) {
        val container = b.heroGenresContainer
        container.removeAllViews()
        val tags = item.genres.filter { it.isNotBlank() }.take(3)
        if (tags.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val density = activity.resources.displayMetrics.density
        for (tag in tags) {
            val tv = TextView(activity).apply {
                text = tag
                textSize = 11f
                setTextColor(0xFFE4EAF0.toInt())
                setBackgroundResource(R.drawable.bg_hero_tag)
                setPadding(
                    (10 * density).toInt(),
                    (5 * density).toInt(),
                    (10 * density).toInt(),
                    (5 * density).toInt(),
                )
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = (7 * density).toInt() }
            container.addView(tv, lp)
        }
    }

    private fun updateHeroListButton(item: AnimeRecord?) {
        if (item == null) {
            b.btnHeroAddToList.visibility = View.GONE
            return
        }
        val saved = WatchStore.savedStatusOf(item.id) != null
        b.btnHeroAddToList.visibility = View.VISIBLE
        b.btnHeroAddToList.text = if (saved) "✓  Gestisci in lista" else "＋  Aggiungi alla lista"
        b.btnHeroAddToList.isSelected = saved
        b.btnHeroAddToList.setTextColor(if (saved) 0xFFFF91A9.toInt() else 0xFFF1F5F9.toInt())
    }

    private fun addHeroToList() {
        val item = heroItems.getOrNull(heroIndex) ?: return
        if (WatchStore.savedStatusOf(item.id) != null) {
            activity.showTab(2)
            return
        }
        try {
            WatchStore.setAnimeStatus(item, ListStatus.PLAN)
            SyncManager.requestSync()
            updateHeroListButton(item)
            Toast.makeText(activity, "Aggiunto a «La mia lista»", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(
                activity,
                "Impossibile aggiungere alla lista: ${e.message ?: "errore di rete"}",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun renderDots() {
        val container = b.heroDotsContainer
        container.removeAllViews()
        if (heroItems.size <= 1) return
        val density = activity.resources.displayMetrics.density
        for (i in heroItems.indices) {
            val active = i == heroIndex
            val dot = TextView(activity).apply {
                setBackgroundResource(
                    if (active) R.drawable.bg_hero_dot_active else R.drawable.bg_hero_dot_inactive
                )
                isClickable = true
                isFocusable = true
                contentDescription = "Vai al titolo ${i + 1}"
                setOnClickListener {
                    heroIndex = i
                    showHero()
                    scheduleHeroTimer()
                }
            }
            val w = ((if (active) 26 else 8) * density).toInt()
            val h = (8 * density).toInt()
            val lp = LinearLayout.LayoutParams(w, h).apply {
                marginStart = (6 * density).toInt()
            }
            container.addView(dot, lp)
        }
    }

    private fun moveHero(delta: Int) {
        if (heroItems.size <= 1) return
        heroIndex = (heroIndex + delta + heroItems.size) % heroItems.size
        showHero()
        scheduleHeroTimer()
    }

    private fun stopHeroTimer() {
        b.root.removeCallbacks(heroTick)
    }

    private fun scheduleHeroTimer() {
        stopHeroTimer()
        if (view.visibility != View.VISIBLE) return
        if (heroItems.size <= 1) return
        if (b.btnHeroWatch.isFocused) return
        b.root.postDelayed(heroTick, HERO_INTERVAL_MS)
    }

    // ------------------------------------------------------------------ // CONTINUE

    private fun refreshContinue() {
        val entries = WatchStore.continueEntries()
        if (entries.isEmpty()) continueAdapter.removeMode = false
        val focused = b.rvContinue.findFocus()
        val focusedId = focused?.tag as? Long
        val hadFocus = focused != null
        b.btnHomeRemoveMode.isSelected = continueAdapter.removeMode
        b.btnHomeRemoveMode.text = if (continueAdapter.removeMode) "Fine" else "Rimuovi"
        continueAdapter.submit(entries)
        b.rowContinue.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        b.rvContinue.post {
            updateCarouselArrows(b.rvContinue, b.btnContinuePrev, b.btnContinueNext)
            if (hadFocus && view.visibility == View.VISIBLE) {
                val restored = if (focusedId != null) {
                    val pos = continueAdapter.findPosition(focusedId)
                    if (pos >= 0) b.rvContinue.findViewHolderForAdapterPosition(pos)?.itemView else null
                } else {
                    null
                }
                if (restored != null) restored.requestFocus() else b.btnHeroWatch.requestFocus()
            }
        }
    }

    /**
     * Rows visible after the cache TTL are revalidated in background while their cached
     * items stay on screen (SWR). Explicit retry on an error is handled by the row status.
     */
    private fun revalidateRowsIfStale() {
        if (!loadedOnce) return
        val now = System.currentTimeMillis()
        for (row in rows) {
            if (!row.loading && now - row.lastRevalidatedAtMs >= ArchiveCacheStore.DEFAULT_TTL_MS) {
                loadRow(row)
            }
        }
    }

    override fun onResumed() {
        refreshContinue()
        updateHeroListButton(heroItems.getOrNull(heroIndex))
        revalidateRowsIfStale()
        scheduleHeroTimer()
    }

    override fun onShown() {
        refreshContinue()
        updateHeroListButton(heroItems.getOrNull(heroIndex))
        if (!loadedOnce) {
            loadedOnce = true
            rows.forEach(::loadRow)
        } else {
            revalidateRowsIfStale()
        }
        scheduleHeroTimer()
    }

    override fun onHidden() {
        stopHeroTimer()
    }

    override fun focusInitial() {
        b.homeScroll.scrollTo(0, 0)
        b.btnHeroWatch.requestFocus()
    }

    private companion object {
        const val HERO_INTERVAL_MS = 9_000L
    }
}
