package com.animestream.tv.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.Episode
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.EpisodeCacheEntry
import com.animestream.tv.data.EpisodeCachePolicy
import com.animestream.tv.data.EpisodeRepository
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.PagingPolicy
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

/**
 * Anime page: banner, plot, edition chips (Italian dub / original sub when both exist),
 * trailer button and the episode grid. Picking an episode asks the portal for its
 * renditions, lets the user choose the quality and resolves a signed stream URL to play.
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
    private var busy = false
    private var loadingMore = false
    private var revalidating = false
    private var retryAction: (() -> Unit)? = null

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

        bindHeader()
        setupEditions()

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

        b.btnWatch.tvFocus(1.05f, false)
        b.btnListStatus.tvFocus(1.05f, false)
        b.chipEditionDub.tvFocus(1.05f, false)
        b.chipEditionSub.tvFocus(1.05f, false)
        b.btnRetry.tvFocus(1.05f, false)

        b.btnWatch.setOnClickListener { startWatching() }
        b.btnListStatus.setOnClickListener { openListStatusDialog() }
        b.chipEditionDub.setOnClickListener { selectEdition(editionOptions.getOrNull(0)) }
        b.chipEditionSub.setOnClickListener { selectEdition(editionOptions.getOrNull(1)) }
        b.btnRetry.setOnClickListener { retryAction?.invoke() }

        refreshListStatusButton()
        loadEpisodes()
        b.root.post { if (currentFocus == null) b.btnWatch.requestFocus() }
    }

    override fun onResume() {
        super.onResume()
        refreshListStatusButton()
        if (::adapter.isInitialized && episodes.isNotEmpty()) adapter.refreshWatchState()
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

    private fun bindHeader() {
        b.tvTitle.text = record.title
        b.tvMeta.text = record.metaLine()
        b.tvGenres.text = (record.genres + record.studios).joinToString("  ·  ")
        if (b.tvGenres.text.isNullOrBlank()) b.tvGenres.visibility = View.GONE
        if (record.plot.isBlank()) {
            b.tvPlot.visibility = View.GONE
        } else {
            b.tvPlot.text = record.plot
        }
        parseHexColor(record.posterColor)?.let {
            b.imgBanner.setBackgroundColor(it)
            b.imgPoster.setBackgroundColor(it)
        }
        val density = resources.displayMetrics.density
        val widthPx = resources.displayMetrics.widthPixels.coerceAtMost(1280)
        ImageLoader.load(
            b.imgBanner,
            record.bannerUrl.ifBlank { record.posterUrl },
            widthPx,
            (160 * density).toInt(),
        )
        ImageLoader.load(
            b.imgPoster,
            record.posterUrl,
            (86 * density).toInt(),
            (120 * density).toInt(),
        )
    }

    /** Two editions only when the anime exists both dubbed (ita) and in another language. */
    private fun setupEditions() {
        val langs = record.languages
        val hasIta = langs.any { it == "ita" }
        val other = if (langs.any { it == "jpn" }) "jpn" else langs.firstOrNull { it != "ita" }
        val options = ArrayList<String>()
        if (hasIta) options.add("ita")
        if (other != null) options.add(other)
        editionOptions = if (options.size > 1) options else emptyList()
        edition = editionOptions.firstOrNull()
        val showChips = editionOptions.size > 1
        b.chipEditionDub.visibility = if (showChips) View.VISIBLE else View.GONE
        b.chipEditionSub.visibility = if (showChips) View.VISIBLE else View.GONE
        updateEditionChips()
    }

    private fun updateEditionChips() {
        b.chipEditionDub.isSelected = edition == "ita"
        b.chipEditionSub.isSelected = edition != null && edition != "ita"
    }

    private fun selectEdition(language: String?) {
        edition = language
        updateEditionChips()
        renderEpisodes()
        b.rvEpisodes.post { b.rvEpisodes.getChildAt(0)?.requestFocus() }
    }

    // ------------------------------------------------------------------ // EPISODES

    private fun loadEpisodes() {
        b.errorBox.visibility = View.GONE
        b.tvDetailStatus.text = "caricamento episodi…"
        lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) {
                runCatching { EpisodeCache.load(record.id) }.getOrNull()
            }
            if (cached != null && cached.blocks.isNotEmpty()) {
                episodeEntry = cached
                renderEntry(cached, append = false)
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
                renderEntry(cached, append = false)
                b.tvDetailStatus.text = "offline · dati in cache"
            } else {
                episodes = emptyList()
                episodeEntry = null
                adapter.submit(emptyList())
                b.tvEpisodesLabel.text = "Episodi"
                b.tvDetailStatus.text = ""
                showError("Impossibile caricare gli episodi.\n${e.message ?: "Errore di rete"}") { loadEpisodes() }
            }
            return
        }
        revalidating = false
        episodeEntry = result.entry
        renderEntry(result.entry, append = false)
        if (result.tailFailed) {
            b.tvDetailStatus.text = "aggiornamento non riuscito · riapri la scheda per riprovare"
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
            renderEntry(updated, append = true)
        }
    }

    private fun renderEntry(entry: EpisodeCacheEntry, append: Boolean) {
        episodes = EpisodeCachePolicy.episodes(entry)
        renderEpisodes(append)
    }

    private fun renderEpisodes(append: Boolean = false) {
        if (episodes.isEmpty()) {
            b.tvEpisodesLabel.text = "Episodi"
            b.tvDetailStatus.text = ""
            showError("Nessun episodio disponibile per questo anime.") { loadEpisodes() }
            return
        }
        var pairs = episodes.mapNotNull { ep -> ep.trackFor(edition)?.let { ep to it } }
        if (pairs.isEmpty() && edition != null) {
            // The chosen edition's language never appears on the tracks: keep the episodes.
            edition = null
            updateEditionChips()
            pairs = episodes.mapNotNull { ep -> ep.trackFor(null)?.let { ep to it } }
        }
        b.errorBox.visibility = View.GONE
        if (append) {
            val existing = adapter.current()
            if (pairs.size > existing.size && pairs.subList(0, existing.size) == existing) {
                adapter.append(pairs.subList(existing.size, pairs.size))
            } else {
                adapter.submit(pairs)
            }
        } else {
            adapter.submit(pairs)
        }
        b.tvEpisodesLabel.text = "Episodi (${pairs.size})"
        val hasMore = episodeEntry?.let { EpisodeCachePolicy.nextBlockStart(it) != null } == true
        val editionLabel = when {
            editionOptions.size > 1 && edition == "ita" -> "edizione doppiata"
            editionOptions.size > 1 && edition != null -> "edizione sottotitolata"
            else -> ""
        }
        b.tvDetailStatus.text = when {
            hasMore && editionLabel.isNotEmpty() -> "$editionLabel · scorri per altri"
            hasMore -> "scorri per altri episodi"
            else -> editionLabel
        }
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
            )
            startActivity(request.toIntent(this@DetailActivity))
        }
    }

    /** "Guarda ora": resumes this anime if in progress, otherwise starts the first unwatched episode. */
    private fun startWatching() {
        val inProgress = WatchStore.continueEntries().firstOrNull { it.animeId == record.id }
        if (inProgress != null) {
            ResumeHelper.resume(this, inProgress)
            return
        }
        val pairs = adapter.current()
        if (pairs.isEmpty()) {
            if (episodes.isEmpty()) retryAction?.invoke()
            return
        }
        val pick = pairs.firstOrNull { !WatchStore.isWatched(it.first.id) } ?: pairs.first()
        onEpisodeClick(pick.first, pick.second)
    }

    companion object {
        const val EXTRA_RECORD = "record"
        private const val EPISODE_PREFETCH = 12
    }
}
