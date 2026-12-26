package com.animestream.tv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.AniListApi
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeSeason
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.EpisodeCacheEntry
import com.animestream.tv.data.EpisodeCachePolicy
import com.animestream.tv.data.EpisodeRepository
import com.animestream.tv.data.EpisodeSequence
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.PagingPolicy
import com.animestream.tv.data.PlayableEpisode
import com.animestream.tv.data.QualityPolicy
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.VideoTrack
import com.animestream.tv.data.WatchStore
import com.animestream.tv.databinding.ActivityDetailBinding
import com.animestream.tv.util.Format
import com.animestream.tv.util.ImageLoader
import com.animestream.tv.util.parseHexColor
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Anime page matching desktop 1.9.0: explicit Indietro button, banner only when present,
 * edition chips derived from the episode video languages, the `La saga` season strip,
 * episode search/filter/summary, and the episode grid with availability states.
 *
 * Episodes are cached on disk: cached blocks render immediately (stale-while-revalidate),
 * only the first page is checked in background, and further blocks are fetched lazily
 * when the user scrolls near the end of the grid.
 */
class DetailActivity : ComponentActivity() {

    private lateinit var b: ActivityDetailBinding
    private lateinit var record: AnimeRecord
    private lateinit var adapter: EpisodeAdapter

    private var episodes: List<Episode> = emptyList()
    private var episodeEntry: EpisodeCacheEntry? = null
    private var editionOptions: List<String> = emptyList()
    private var edition: String? = null
    private var editionsFromEpisodes = false
    private var episodeFilter = EpisodeFilter.ALL
    private var episodeQuery = ""
    private var busy = false
    private var loadingMore = false
    private var revalidating = false
    private var retryAction: (() -> Unit)? = null
    private var seasonLoadToken = 0
    private var seasonRecords: List<SeasonEntry> = emptyList()

    private val episodeSearchWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            episodeQuery = s?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (episodes.isNotEmpty()) renderEpisodes()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityDetailBinding.inflate(layoutInflater)
        setContentView(b.root)

        val parsed = runCatching { AnimeRecord.fromJson(intent.getStringExtra(EXTRA_RECORD) ?: "") }.getOrNull()
        if (parsed == null || parsed.id <= 0) {
            finish()
            return
        }
        record = parsed

        applyDetailMetrics()
        bindHeader()
        // Until episodes arrive, derive editions from the archive languages so the smoke test
        // and immediate header are complete; the authoritative set is updated from episodes.
        applyEditions(record.languages, preserveCurrent = false, fromEpisodes = false)

        adapter = EpisodeAdapter { episode, track -> onEpisodeClick(episode, track) }
        b.rvEpisodes.layoutManager = GridLayoutManager(this, spanCount())
        b.rvEpisodes.adapter = adapter
        b.rvEpisodes.itemAnimator = null
        b.rvEpisodes.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                val lastVisible = lm.findLastVisibleItemPosition()
                val hasMore = episodeEntry?.let { EpisodeCachePolicy.nextBlockStart(it) != null } == true
                if (PagingPolicy.shouldLoadMore(
                        lastVisibleItem = lastVisible,
                        itemCount = adapter.itemCount,
                        loading = loadingMore || revalidating,
                        hasMore = hasMore,
                        prefetchDistance = EPISODE_PREFETCH,
                    )
                ) {
                    loadNextBlock()
                }
            }
        })

        b.btnDetailBack.tvFocus(1.05f, false)
        b.btnWatch.tvFocus(1.05f, false)
        b.btnListStatus.tvFocus(1.05f, false)
        b.chipEditionDub.tvFocus(1.05f, false)
        b.chipEditionSub.tvFocus(1.05f, false)
        b.btnRetry.tvFocus(1.05f, false)
        b.btnSeasonPrev.tvFocus(1.05f, false)
        b.btnSeasonNext.tvFocus(1.05f, false)
        b.chipEpAll.tvFocus(1.05f, false)
        b.chipEpUnwatched.tvFocus(1.05f, false)
        b.chipEpWatched.tvFocus(1.05f, false)

        b.btnDetailBack.setOnClickListener { finish() }
        b.btnWatch.setOnClickListener { startWatching() }
        b.btnListStatus.setOnClickListener { openListStatusDialog() }
        b.chipEditionDub.setOnClickListener { selectEdition("ita") }
        b.chipEditionSub.setOnClickListener { selectEdition(editionOptions.firstOrNull { it != "ita" }) }
        b.btnRetry.setOnClickListener { retryAction?.invoke() }
        b.btnSeasonPrev.setOnClickListener { scrollSeasons(-1) }
        b.btnSeasonNext.setOnClickListener { scrollSeasons(1) }
        b.chipEpAll.setOnClickListener { setEpisodeFilter(EpisodeFilter.ALL) }
        b.chipEpWatched.setOnClickListener { setEpisodeFilter(EpisodeFilter.WATCHED) }
        b.chipEpUnwatched.setOnClickListener { setEpisodeFilter(EpisodeFilter.UNWATCHED) }
        b.etEpisodeSearch.addTextChangedListener(episodeSearchWatcher)
        updateEpisodeFilterSelection()

        refreshListStatusButton()
        loadSeasonStrip()
        loadEpisodes()
        b.root.post { if (currentFocus == null) b.btnWatch.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        refreshListStatusButton()
        if (::adapter.isInitialized && episodes.isNotEmpty()) renderEpisodes()
    }

    private fun refreshListStatusButton() {
        val status = WatchStore.savedStatusOf(record.id)
        b.btnListStatus.text = when (status) {
            ListStatus.PLAN -> "In «Da vedere»"
            ListStatus.WATCHING -> "In visione"
            ListStatus.COMPLETED -> "✓ Completato"
            else -> "+ Da vedere"
        }
        b.btnListStatus.isSelected = status != null
    }

    private fun openListStatusDialog() {
        val current = WatchStore.savedStatusOf(record.id)
        val hasContinue = WatchStore.continueEntries().any { it.animeId == record.id }
        val actions = ArrayList<Pair<String, () -> Unit>>().apply {
            add("Da vedere" to { updateSavedStatus(ListStatus.PLAN) })
            add("In visione" to { updateSavedStatus(ListStatus.WATCHING) })
            add("Completato" to { updateSavedStatus(ListStatus.COMPLETED) })
            if (current != null) add("Rimuovi dalla lista" to { updateSavedStatus(null) })
            if (hasContinue) {
                add("Rimuovi da «Continua a guardare»" to {
                    WatchStore.removeContinueByAnime(record.id)
                    SyncManager.requestSync()
                    Toast.makeText(this@DetailActivity, "Rimosso da «Continua a guardare»", Toast.LENGTH_SHORT).show()
                })
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Gestisci anime")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions[which].second.invoke()
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun updateSavedStatus(newStatus: String?) {
        WatchStore.setAnimeStatus(record, newStatus)
        SyncManager.requestSync()
        refreshListStatusButton()
        val msg = if (newStatus == null) {
            "Rimosso dalla lista"
        } else {
            "Salvato in «${ListStatus.label(newStatus)}»"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun spanCount(): Int = (resources.configuration.screenWidthDp / 150).coerceAtLeast(3)

    /**
     * Detail graphics use the desktop 1.9.0 proportions on tall windows. TV viewports are
     * commonly 540/720dp tall, where the full-size hero would push the episode panel below
     * the viewport; on those screens a compact hero keeps the episode filters and grid
     * selectable without scrolling the page.
     */
    private fun useCompactDetailMetrics(): Boolean {
        val config = resources.configuration
        return config.screenHeightDp < 900 || config.screenWidthDp <= 620
    }

    private fun applyDetailMetrics() {
        if (useCompactDetailMetrics()) {
            applyCompactDetailMetrics()
            return
        }
        val metrics = resources.displayMetrics
        val density = metrics.density
        val widthDp = resources.configuration.screenWidthDp
        val narrow = widthDp <= 620

        val bannerHeight = if (narrow) {
            (340 * density).toInt()
        } else {
            (metrics.heightPixels * 0.43f).toInt()
                .coerceIn((300 * density).toInt(), (500 * density).toInt())
        }
        b.detailBanner.layoutParams = b.detailBanner.layoutParams.apply { height = bannerHeight }

        val backStart = (if (narrow) 16f else (widthDp * 4f / 100f).coerceIn(20f, 56f)) * density
        val backLp = b.btnDetailBack.layoutParams as android.widget.FrameLayout.LayoutParams
        backLp.marginStart = backStart.toInt()
        backLp.topMargin = ((if (narrow) 16 else 22) * density).toInt()
        b.btnDetailBack.layoutParams = backLp

        val overlap = if (narrow) {
            (-92 * density).toInt()
        } else {
            (-metrics.heightPixels * 0.15f).toInt()
                .coerceIn((-156 * density).toInt(), (-104 * density).toInt())
        }
        val inlineDp = if (narrow) 16f else (widthDp * 5f / 100f).coerceIn(20f, 76f)
        val inlinePx = (inlineDp * density).toInt()
        val headLp = b.detailHead.layoutParams as LinearLayout.LayoutParams
        headLp.topMargin = overlap
        b.detailHead.layoutParams = headLp
        b.detailHead.setPadding(inlinePx, 0, inlinePx, 0)

        val posterW = (if (narrow) {
            108f
        } else if (widthDp <= 900) {
            145f
        } else {
            (widthDp * 15f / 100f).coerceIn(135f, 190f)
        } * density).toInt()
        b.imgPoster.layoutParams = LinearLayout.LayoutParams(posterW, (posterW * 1.5f).toInt())

        val infoLp = b.detailInfo.layoutParams as LinearLayout.LayoutParams
        infoLp.marginStart = ((if (narrow) 14f else if (widthDp <= 900) 20f else 28f) * density).toInt()
        b.detailInfo.layoutParams = infoLp
        b.detailInfo.setPadding(0, ((if (narrow) 4 else if (widthDp <= 900) 8 else 14) * density).toInt(), 0, 0)

        val titleSp = if (narrow) {
            (widthDp * 6f / 100f).coerceIn(22f, 30f)
        } else {
            (widthDp * 3.5f / 100f).coerceIn(28f, 48f)
        }
        b.tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, titleSp)
        b.tvMeta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (narrow) 10f else 12f)
        b.tvGenres.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (narrow) 10f else 12f)
        b.tvPlot.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, if (narrow) 11f else 14f)
        b.tvPlot.maxLines = if (narrow) 2 else 3
        val actionsLp = b.detailActions.layoutParams as LinearLayout.LayoutParams
        actionsLp.topMargin = ((if (narrow) 11 else 17) * density).toInt()
        b.detailActions.layoutParams = actionsLp
        if (narrow) {
            b.btnWatch.minHeight = (36 * density).toInt()
            b.btnWatch.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
            b.btnWatch.setPadding((13 * density).toInt(), 0, (13 * density).toInt(), 0)
            val listLp = b.btnListStatus.layoutParams as LinearLayout.LayoutParams
            listLp.marginStart = (7 * density).toInt()
            b.btnListStatus.layoutParams = listLp
            b.btnListStatus.minHeight = (36 * density).toInt()
            b.btnListStatus.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)
            b.btnListStatus.setPadding((12 * density).toInt(), 0, (12 * density).toInt(), 0)
        }

        b.detailEditions.setPadding(inlinePx, b.detailEditions.paddingTop, inlinePx, b.detailEditions.paddingBottom)
        b.seasonSection.setPadding(inlinePx, b.seasonSection.paddingTop, inlinePx, b.seasonSection.paddingBottom)

        val headPanelLp = b.episodePanelHead.layoutParams as LinearLayout.LayoutParams
        headPanelLp.leftMargin = inlinePx
        headPanelLp.rightMargin = inlinePx
        headPanelLp.topMargin = (26 * density).toInt()
        b.episodePanelHead.layoutParams = headPanelLp
        b.episodeFilters.setPadding(inlinePx, b.episodeFilters.paddingTop, inlinePx, b.episodeFilters.paddingBottom)
        b.rvEpisodes.setPadding(inlinePx, b.rvEpisodes.paddingTop, inlinePx, (20 * density).toInt())
        if (narrow) {
            b.tvEpisodesLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 21f)
            val searchLp = b.etEpisodeSearch.layoutParams as LinearLayout.LayoutParams
            searchLp.width = (135 * density).toInt()
            b.etEpisodeSearch.layoutParams = searchLp
        }
    }

    private fun applyCompactDetailMetrics() {
        val density = resources.displayMetrics.density
        val widthDp = resources.configuration.screenWidthDp
        val narrow = widthDp <= 620
        fun dp(value: Number): Int = (value.toFloat() * density).toInt()

        // Hero: shorter banner with the poster lifted over it, like the desktop detail but
        // sized so the episode panel always stays inside a 540dp-tall TV viewport.
        b.detailBanner.layoutParams = b.detailBanner.layoutParams.apply { height = dp(112) }
        val backLp = b.btnDetailBack.layoutParams as android.widget.FrameLayout.LayoutParams
        backLp.marginStart = dp(if (narrow) 12 else (widthDp * 3f / 100f).coerceIn(16f, 40f))
        backLp.topMargin = dp(10)
        b.btnDetailBack.layoutParams = backLp
        b.btnDetailBack.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
        b.btnDetailBack.setPadding(dp(9), dp(6), dp(12), dp(6))

        val inlinePx = dp(if (narrow) 14 else (widthDp * 4f / 100f).coerceIn(18f, 56f))
        val headLp = b.detailHead.layoutParams as LinearLayout.LayoutParams
        headLp.topMargin = -dp(66)
        b.detailHead.layoutParams = headLp
        b.detailHead.setPadding(inlinePx, 0, inlinePx, 0)

        val posterW = dp(if (narrow) 70 else 82)
        b.imgPoster.layoutParams = LinearLayout.LayoutParams(posterW, (posterW * 1.5f).toInt())

        val infoLp = b.detailInfo.layoutParams as LinearLayout.LayoutParams
        infoLp.marginStart = dp(if (narrow) 10 else 14)
        b.detailInfo.layoutParams = infoLp
        b.detailInfo.setPadding(0, 0, 0, dp(1))

        val titleSp = if (narrow) (widthDp * 5.2f / 100f).coerceIn(16f, 21f) else 18f
        b.tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, titleSp)
        b.tvMeta.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9.5f)
        b.tvGenres.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9.5f)
        b.tvPlot.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9.5f)
        b.tvPlot.maxLines = 1
        (b.tvMeta.layoutParams as LinearLayout.LayoutParams).topMargin = dp(2)
        (b.tvGenres.layoutParams as LinearLayout.LayoutParams).topMargin = dp(2)
        (b.tvPlot.layoutParams as LinearLayout.LayoutParams).topMargin = dp(2)
        val actionsLp = b.detailActions.layoutParams as LinearLayout.LayoutParams
        actionsLp.topMargin = dp(2)
        b.detailActions.layoutParams = actionsLp

        b.btnWatch.minHeight = dp(28)
        b.btnWatch.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
        b.btnWatch.setPadding(dp(14), 0, dp(14), 0)
        val listLp = b.btnListStatus.layoutParams as LinearLayout.LayoutParams
        listLp.marginStart = dp(6)
        b.btnListStatus.layoutParams = listLp
        b.btnListStatus.minHeight = dp(28)
        b.btnListStatus.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)
        b.btnListStatus.setPadding(dp(11), 0, dp(11), 0)

        val editionsLp = b.detailEditions.layoutParams as LinearLayout.LayoutParams
        editionsLp.topMargin = dp(4)
        b.detailEditions.layoutParams = editionsLp
        b.detailEditions.setPadding(inlinePx, 0, inlinePx, 0)
        for (chip in listOf(b.chipEditionDub, b.chipEditionSub)) {
            chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)
            chip.setPadding(dp(10), dp(3), dp(10), dp(3))
        }
        (b.chipEditionSub.layoutParams as LinearLayout.LayoutParams).marginStart = dp(6)

        val seasonLp = b.seasonSection.layoutParams as LinearLayout.LayoutParams
        seasonLp.topMargin = dp(2)
        b.seasonSection.layoutParams = seasonLp
        b.seasonSection.setPadding(inlinePx, 0, inlinePx, 0)
        (b.seasonSection.getChildAt(0) as? LinearLayout)?.let { heading ->
            (heading.getChildAt(0) as? TextView)?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            heading.getChildAt(1)?.setPadding(0, 0, dp(2), 0)
            for (arrow in listOf(b.btnSeasonPrev, b.btnSeasonNext)) {
                arrow.layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                    marginEnd = if (arrow === b.btnSeasonPrev) dp(3) else 0
                }
                arrow.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            }
        }
        b.tvSeasonStatus.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f)
        (b.seasonSection.getChildAt(1) as? android.widget.HorizontalScrollView)?.let { scroll ->
            (scroll.layoutParams as LinearLayout.LayoutParams).topMargin = dp(1)
        }

        val panelLp = b.episodePanelHead.layoutParams as LinearLayout.LayoutParams
        panelLp.leftMargin = inlinePx
        panelLp.rightMargin = inlinePx
        panelLp.topMargin = dp(2)
        b.episodePanelHead.layoutParams = panelLp
        val panelInner = b.episodePanelHead.getChildAt(1) as? LinearLayout
        panelInner?.setPadding(0, dp(2), 0, 0)
        val panelText = panelInner?.getChildAt(0) as? LinearLayout
        (panelText?.getChildAt(0) as? TextView)?.setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP, 8f,
        )
        b.tvEpisodesLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
        (b.tvEpisodesLabel.layoutParams as LinearLayout.LayoutParams).topMargin = dp(1)
        b.tvEpisodeSummary.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 9f)
        val searchLp = b.etEpisodeSearch.layoutParams as LinearLayout.LayoutParams
        searchLp.width = dp(if (narrow) 100 else 140)
        searchLp.height = dp(26)
        searchLp.marginStart = dp(8)
        b.etEpisodeSearch.layoutParams = searchLp
        b.etEpisodeSearch.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)

        val filtersLp = b.episodeFilters.layoutParams as LinearLayout.LayoutParams
        filtersLp.topMargin = dp(2)
        filtersLp.bottomMargin = dp(2)
        b.episodeFilters.layoutParams = filtersLp
        b.episodeFilters.setPadding(inlinePx, 0, inlinePx, 0)
        for (chip in listOf(b.chipEpAll, b.chipEpUnwatched, b.chipEpWatched)) {
            chip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10f)
            chip.setPadding(dp(10), dp(3), dp(10), dp(3))
        }
        (b.chipEpUnwatched.layoutParams as LinearLayout.LayoutParams).marginStart = dp(5)
        (b.chipEpWatched.layoutParams as LinearLayout.LayoutParams).marginStart = dp(5)

        b.rvEpisodes.setPadding(inlinePx, dp(1), inlinePx, dp(4))
    }

    private fun bindHeader() {
        b.tvTitle.text = record.title
        b.tvMeta.text = record.metaLine()
        b.tvGenres.text = record.genres.joinToString("  ·  ")
        if (b.tvGenres.text.isNullOrBlank()) {
            b.tvGenres.visibility = View.GONE
        } else {
            b.tvGenres.visibility = View.VISIBLE
        }
        if (record.plot.isBlank()) {
            b.tvPlot.visibility = View.GONE
        } else {
            b.tvPlot.visibility = View.VISIBLE
            b.tvPlot.text = record.plot
        }
        parseHexColor(record.posterColor)?.let {
            b.imgBanner.setBackgroundColor(it)
            b.imgPoster.setBackgroundColor(it)
        }
        val density = resources.displayMetrics.density
        val widthPx = resources.displayMetrics.widthPixels.coerceAtMost(1280)
        val bannerLp = b.detailBanner.layoutParams
        val bannerHeightPx = if (bannerLp.height > 0) bannerLp.height else (300 * density).toInt()
        val posterWidthPx = if (b.imgPoster.layoutParams.width > 0) b.imgPoster.layoutParams.width else (145 * density).toInt()
        if (record.bannerUrl.isNotBlank()) {
            b.imgBanner.visibility = View.VISIBLE
            ImageLoader.load(
                b.imgBanner,
                record.bannerUrl,
                widthPx,
                bannerHeightPx,
            )
        } else {
            // Desktop only assigns the banner <img> when bannerUrl exists; otherwise the
            // gradient placeholder remains without loading the poster as a fallback.
            ImageLoader.cancel(b.imgBanner)
            b.imgBanner.setImageDrawable(null)
            b.imgBanner.visibility = View.GONE
        }
        ImageLoader.load(
            b.imgPoster,
            record.posterUrl,
            posterWidthPx,
            (posterWidthPx * 1.5f).toInt(),
        )
    }

    // ------------------------------------------------------------------ // EDITIONS

    /**
     * Desktop derives editions from every episode video language (`ita` first when present,
     * otherwise the first non-ita). `showChips` is true whenever more than one exists.
     */
    private fun applyEditions(languages: List<String>, preserveCurrent: Boolean, fromEpisodes: Boolean) {
        val setup = DetailControls.editionSetup(languages, edition, preserveCurrent)
        editionOptions = setup.options
        edition = setup.selected
        if (fromEpisodes) editionsFromEpisodes = true
        val showChips = setup.showChips
        b.chipEditionDub.visibility = if (showChips) View.VISIBLE else View.GONE
        b.chipEditionSub.visibility = if (showChips) View.VISIBLE else View.GONE
        updateEditionChips()
    }

    private fun updateEditionsFromEpisodes() {
        val languages = ArrayList<String>()
        for (episode in episodes) {
            for (video in episode.videos) {
                if (video.language.isNotBlank()) languages.add(video.language.lowercase(Locale.ROOT))
            }
        }
        // The first derivation from episodes ignores the archive-language placeholder;
        // later refreshes keep the edition the user selected when it still exists.
        applyEditions(languages, preserveCurrent = editionsFromEpisodes, fromEpisodes = true)
    }

    private fun updateEditionChips() {
        b.chipEditionDub.isSelected = edition == "ita"
        b.chipEditionSub.isSelected = edition != null && edition != "ita"
    }

    private fun selectEdition(language: String?) {
        if (language == null || language !in editionOptions) return
        edition = language
        updateEditionChips()
        renderEpisodes()
        b.rvEpisodes.post { b.rvEpisodes.getChildAt(0)?.requestFocus() }
    }

    // ------------------------------------------------------------------ // SEASONS

    private fun loadSeasonStrip() {
        val anilistId = record.anilistId ?: 0L
        val token = ++seasonLoadToken
        seasonRecords = emptyList()
        b.seasonTrack.removeAllViews()
        if (anilistId <= 0L) {
            b.seasonSection.visibility = View.GONE
            return
        }
        b.seasonSection.visibility = View.VISIBLE
        b.tvSeasonStatus.text = "Caricamento stagioni…"
        lifecycleScope.launch {
            val related = try {
                AniListApi.animeSeasons(anilistId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token != seasonLoadToken) return@launch
                b.tvSeasonStatus.text = "Stagioni non disponibili"
                b.seasonTrack.removeAllViews()
                return@launch
            }
            if (token != seasonLoadToken) return@launch
            if (related.isEmpty()) {
                b.seasonSection.visibility = View.GONE
                return@launch
            }
            renderSeasonStrip(related)
        }
    }

    private fun renderSeasonStrip(related: List<AnimeSeason>) {
        seasonRecords = DetailControls.orderSeasons(record, related)
        b.tvSeasonStatus.text = ""
        b.seasonTrack.removeAllViews()
        val density = resources.displayMetrics.density
        val compact = useCompactDetailMetrics()
        for ((index, season) in seasonRecords.withIndex()) {
            val label = if (season.current) "Stai guardando" else "Stagione ${index + 1}"
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@DetailActivity, R.drawable.bg_season_card)
                isSelected = season.current
                if (compact) {
                    setPadding((8 * density).toInt(), (3 * density).toInt(), (8 * density).toInt(), (3 * density).toInt())
                } else {
                    setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
                }
                contentDescription = "$label · ${season.title}" +
                    if (season.year > 0) " · ${season.year}" else ""
                if (!season.current) {
                    isFocusable = true
                    isClickable = true
                    tvFocus(1.04f, false)
                    setOnClickListener { openSeason(season) }
                } else {
                    isFocusable = false
                    isClickable = false
                }
            }
            val labelView = TextView(this).apply {
                text = label.uppercase(Locale.ITALIAN)
                textSize = if (compact) 8f else 9f
                setTextColor(0xFFFF829C.toInt())
                setTypeface(typeface, Typeface.BOLD)
                letterSpacing = 0.06f
                maxLines = 1
            }
            val titleView = TextView(this).apply {
                text = season.title
                textSize = if (compact) 10f else 12f
                setTextColor(ContextCompat.getColor(this@DetailActivity, R.color.text))
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            card.addView(labelView)
            card.addView(titleView)
            if (season.year > 0) {
                val yearView = TextView(this).apply {
                    text = season.year.toString()
                    textSize = if (compact) 8.5f else 10f
                    setTextColor(ContextCompat.getColor(this@DetailActivity, R.color.muted))
                }
                card.addView(yearView)
            }
            val lp = LinearLayout.LayoutParams(
                ((if (compact) 140 else 200) * density).toInt(),
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = ((if (compact) 6 else 8) * density).toInt() }
            b.seasonTrack.addView(card, lp)
        }
    }

    private fun scrollSeasons(direction: Int) {
        val step = maxOf(b.seasonScroll.width * 0.75f, 240f * resources.displayMetrics.density).toInt()
        b.seasonScroll.smoothScrollBy(direction * step, 0)
    }

    private fun openSeason(season: SeasonEntry) {
        val title = season.title.trim()
        if (title.isEmpty()) {
            Toast.makeText(this, "Questa stagione non è presente nel catalogo", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val page = try {
                AnimeUnityApi.archive(query = title, page = 1)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(
                    this@DetailActivity,
                    "Impossibile aprire la stagione: ${e.message?.takeIf { it.isNotBlank() } ?: "errore di rete"}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            val items = page.items
            val wantedMalId = season.malId ?: 0L
            val byMalId = if (wantedMalId > 0L) items.firstOrNull { it.malId == wantedMalId } else null
            val match = byMalId ?: items.firstOrNull { it.title.trim().equals(title, ignoreCase = true) }
            if (match == null) {
                Toast.makeText(
                    this@DetailActivity,
                    "Questa stagione non è presente nel catalogo",
                    Toast.LENGTH_SHORT,
                ).show()
                return@launch
            }
            startActivity(
                Intent(this@DetailActivity, DetailActivity::class.java)
                    .putExtra(EXTRA_RECORD, match.toJson())
            )
            finish()
        }
    }

    // ------------------------------------------------------------------ // EPISODES

    private fun loadEpisodes() {
        b.errorBox.visibility = View.GONE
        b.tvDetailStatus.text = "Caricamento episodi…"
        lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) {
                runCatching { EpisodeCache.load(record.id) }.getOrNull()
            }
            if (cached != null && cached.blocks.isNotEmpty()) {
                episodeEntry = cached
                renderEntry(cached)
            }
            revalidate(cached)
        }
    }

    /** Fetches only the first page; the plan decides whether a tail refresh is needed. */
    private suspend fun revalidate(cached: EpisodeCacheEntry?) {
        revalidating = true
        val result = try {
            EpisodeRepository.revalidate(record, cached)
        } catch (e: CancellationException) {
            revalidating = false
            throw e
        } catch (e: Exception) {
            revalidating = false
            if (cached != null && cached.blocks.isNotEmpty()) {
                episodeEntry = cached
                renderEntry(cached)
                b.tvDetailStatus.text = "offline · dati in cache"
            } else {
                episodes = emptyList()
                episodeEntry = null
                adapter.submitCells(emptyList())
                b.tvEpisodeSummary.text = ""
                b.tvEpisodeEmpty.visibility = View.GONE
                b.tvDetailStatus.text = ""
                showError("Impossibile caricare gli episodi.\n${e.message ?: "Errore di rete"}") { loadEpisodes() }
            }
            return
        }
        revalidating = false
        episodeEntry = result.entry
        renderEntry(result.entry)
        if (result.tailFailed) {
            b.tvDetailStatus.text = "altri episodi non caricati · scorri per riprovare"
        }
    }

    private fun loadNextBlock() {
        if (loadingMore || revalidating) return
        val entry = episodeEntry ?: return
        val nextStart = EpisodeCachePolicy.nextBlockStart(entry) ?: return
        loadingMore = true
        lifecycleScope.launch {
            val updated = try {
                EpisodeRepository.loadBlock(record.id, nextStart)
            } catch (e: CancellationException) {
                loadingMore = false
                throw e
            } catch (e: Exception) {
                loadingMore = false
                b.tvDetailStatus.text = "altri episodi non caricati · scorri per riprovare"
                return@launch
            }
            loadingMore = false
            episodeEntry = updated
            renderEntry(updated)
        }
    }

    private fun renderEntry(entry: EpisodeCacheEntry) {
        val nextEpisodes = EpisodeCachePolicy.episodes(entry)
        val changed = nextEpisodes != episodes
        episodes = nextEpisodes
        if (changed && episodes.isNotEmpty()) updateEditionsFromEpisodes()
        renderEpisodes()
    }

    private fun renderEpisodes() {
        if (episodes.isEmpty()) {
            b.tvEpisodeSummary.text = ""
            adapter.submitCells(emptyList())
            b.tvEpisodeEmpty.visibility = View.GONE
            b.tvDetailStatus.text = ""
            showError("Nessun episodio disponibile per questo anime.") { loadEpisodes() }
            return
        }
        if (!editionsFromEpisodes) updateEditionsFromEpisodes()
        val watched = WatchStore.watchedEpisodeIdSet()
        val watchedCount = episodes.count { it.id in watched }
        val total = episodeEntry?.total ?: 0
        b.tvEpisodeSummary.text = DetailControls.episodeSummary(episodes.size, total)
        val remainingCount = (episodes.size - watchedCount).coerceAtLeast(0)
        b.chipEpAll.text = "Tutti · ${episodes.size}"
        b.chipEpWatched.text = "Visti · $watchedCount"
        b.chipEpUnwatched.text = "Da guardare · $remainingCount"
        updateEpisodeFilterSelection()

        val cells = ArrayList<Pair<Episode, VideoTrack?>>()
        for (episode in episodes) {
            val isWatched = episode.id in watched
            if (!DetailControls.matchesEpisode(episode.number, isWatched, episodeFilter, episodeQuery)) continue
            cells.add(episode to episode.trackFor(edition))
        }
        adapter.submitCells(cells)
        b.tvEpisodeEmpty.visibility = if (cells.isEmpty()) View.VISIBLE else View.GONE
        b.errorBox.visibility = View.GONE
        b.tvEpisodesLabel.text = "Episodi"
        val hasMore = episodeEntry?.let { EpisodeCachePolicy.nextBlockStart(it) != null } == true
        b.tvDetailStatus.text = if (hasMore) "scorri per altri episodi" else ""
    }

    private fun setEpisodeFilter(filter: EpisodeFilter) {
        episodeFilter = filter
        updateEpisodeFilterSelection()
        if (episodes.isNotEmpty()) renderEpisodes()
    }

    private fun updateEpisodeFilterSelection() {
        b.chipEpAll.isSelected = episodeFilter == EpisodeFilter.ALL
        b.chipEpUnwatched.isSelected = episodeFilter == EpisodeFilter.UNWATCHED
        b.chipEpWatched.isSelected = episodeFilter == EpisodeFilter.WATCHED
    }

    private fun showError(message: String, retry: () -> Unit) {
        retryAction = retry
        b.tvError.text = message
        b.errorBox.visibility = View.VISIBLE
        b.btnRetry.requestFocus()
    }

    private fun showOverlay(text: String) {
        b.tvOverlayText.text = text
        b.overlayProgress.visibility = View.VISIBLE
        b.overlayProgress.requestFocus()
    }

    private fun hideOverlay() {
        b.overlayProgress.visibility = View.GONE
        b.rvEpisodes.post {
            if (b.overlayProgress.visibility != View.VISIBLE) b.rvEpisodes.getChildAt(0)?.requestFocus()
        }
    }

    private fun onEpisodeClick(episode: Episode, track: VideoTrack) {
        if (busy) return
        busy = true
        showOverlay("Recupero qualità…")
        lifecycleScope.launch {
            val renditions = try {
                AnimeUnityApi.renditions(episode.id, track.id)
            } catch (e: CancellationException) {
                busy = false
                throw e
            } catch (e: Exception) {
                hideOverlay()
                busy = false
                Toast.makeText(
                    this@DetailActivity,
                    "Qualità non disponibili: ${e.message ?: "nessuna resa"}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            hideOverlay()
            busy = false
            if (renditions.isEmpty()) {
                Toast.makeText(
                    this@DetailActivity,
                    "Qualità non disponibili: nessuna resa",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            val defaultQuality = WatchStore.defaultQuality()
            if (defaultQuality != "auto") {
                val chosen = QualityPolicy.pickPreferred(renditions, defaultQuality) ?: renditions.first()
                resolveAndPlay(episode, track, chosen.quality)
                return@launch
            }
            val ordered = QualityPolicy.orderForDialog(renditions, defaultQuality)
            val labels = ordered.map { r ->
                val mb = Format.sizeMb(r.sizeKb)
                if (mb.isEmpty()) "${r.quality}p" else "${r.quality}p  ·  $mb"
            }.toTypedArray()
            AlertDialog.Builder(this@DetailActivity)
                .setTitle("Qualità · Ep ${episode.number}")
                .setItems(labels) { _, which -> resolveAndPlay(episode, track, ordered[which].quality) }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun resolveAndPlay(episode: Episode, track: VideoTrack, quality: Int) {
        if (busy) return
        busy = true
        showOverlay("Avvio dello streaming…")
        lifecycleScope.launch {
            val stream = try {
                AnimeUnityApi.resolve(track.id, quality)
            } catch (e: CancellationException) {
                busy = false
                throw e
            } catch (e: Exception) {
                hideOverlay()
                busy = false
                Toast.makeText(
                    this@DetailActivity,
                    "Avvio non riuscito: ${e.message ?: "errore di rete"}",
                    Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            hideOverlay()
            busy = false
            val request = PlayerRequest(
                url = stream.url,
                episodeId = episode.id,
                videoId = track.id,
                quality = stream.quality,
                expiresAtSec = stream.expiresAtSec,
                animeId = record.id,
                slug = record.slug,
                animeTitle = record.title,
                posterUrl = record.posterUrl,
                episodeNumber = episode.number,
                language = track.language,
                positionMs = 0L,
                malId = record.malId ?: 0L,
                recordJson = record.toJson(),
            )
            startActivity(request.toIntent(this@DetailActivity))
        }
    }

    /**
     * "Guarda ora": resumes this anime if in progress, otherwise picks the first unwatched
     * episode. The watched ids are snapshotted once (no JSON parsing per episode) and the
     * search covers the whole cached episode list. When every cached episode is already
     * watched, the next missing blocks are fetched before choosing, so long series do not
     * fall back to episode 1 while later episodes are still unwatched on the server.
     */
    private fun startWatching() {
        if (busy) return
        val inProgress = WatchStore.continueEntries().firstOrNull { it.animeId == record.id }
        if (inProgress != null) {
            ResumeHelper.resume(this, inProgress)
            return
        }
        val watched = WatchStore.watchedEpisodeIdSet()
        val cachedPick = EpisodeSequence.firstUnwatched(episodes, edition, watched)
        if (cachedPick != null) {
            onEpisodeClick(cachedPick.episode, cachedPick.track)
            return
        }
        val entry = episodeEntry
        val nextStart = entry?.let { EpisodeCachePolicy.nextBlockStart(it) }
        if (entry == null || nextStart == null) {
            if (episodes.isEmpty()) {
                retryAction?.invoke()
            } else {
                // Every known episode is watched: restart from the first playable one.
                val first = EpisodeSequence.playablePairs(episodes, edition).firstOrNull()
                if (first != null) onEpisodeClick(first.episode, first.track) else retryAction?.invoke()
            }
            return
        }

        busy = true
        showOverlay("Cerco il prossimo episodio…")
        lifecycleScope.launch {
            var currentEntry: EpisodeCacheEntry? = entry
            var chosen: PlayableEpisode? = null
            var guard = 0
            while (currentEntry != null && guard++ < MAX_BLOCKS_FOR_NEXT_UNWATCHED) {
                val start = EpisodeCachePolicy.nextBlockStart(currentEntry) ?: break
                val updated = try {
                    EpisodeRepository.loadBlock(record.id, start)
                } catch (e: CancellationException) {
                    busy = false
                    throw e
                } catch (e: Exception) {
                    hideOverlay()
                    busy = false
                    Toast.makeText(
                        this@DetailActivity,
                        "Impossibile caricare gli episodi successivi: ${e.message ?: "errore di rete"}",
                        Toast.LENGTH_LONG,
                    ).show()
                    return@launch
                }
                currentEntry = updated
                episodeEntry = updated
                renderEntry(updated)
                chosen = EpisodeSequence.firstUnwatched(episodes, edition, watched)
                if (chosen != null) break
            }
            hideOverlay()
            busy = false
            val pick = chosen ?: EpisodeSequence.playablePairs(episodes, edition).firstOrNull()
            if (pick != null) {
                onEpisodeClick(pick.episode, pick.track)
            } else {
                retryAction?.invoke()
            }
        }
    }

    companion object {
        const val EXTRA_RECORD = "record"
        private const val EPISODE_PREFETCH = 12
        private const val MAX_BLOCKS_FOR_NEXT_UNWATCHED = 20
    }
}
