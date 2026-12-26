package com.animestream.tv.ui

import android.content.Context
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.R
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ArchivePage
import com.animestream.tv.data.PagingPolicy
import com.animestream.tv.data.SearchCache
import com.animestream.tv.databinding.ScreenSearchBinding
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Search + browse grid matching desktop 1.9.0: 250ms debounced query, clear button, advanced
 * genre/year/studio filters with sorting, deduped paging, "Carica altri risultati", and the
 * suggestion empty state. Query/filter state lives here and survives tab switches.
 */
class SearchScreen(private val activity: MainActivity) : Screen {

    private val b = ScreenSearchBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val adapter = AnimeCardAdapter(isGrid = true) { openDetail(activity, it) }
    private val cache = SearchCache()
    private var filter = SearchFilter.ALL
    private var searchToken = 0
    private var loadedOnce = false

    private var currentQuery = ""
    private var currentPage = 1
    private var lastPage = 1
    private var loading = false
    private var loadingMore = false

    private var items: List<AnimeRecord> = emptyList()
    private var displayedItems: List<AnimeRecord> = emptyList()
    private var advancedFilters = AdvancedSearchFilters()
    private var hasSearchResult = false
    private var retryAction: (() -> Unit)? = null
    private var lastRetryAtMs = 0L
    private var populatingSpinners = false
    private var suppressWatcher = false

    private val searchDelayRunnable = Runnable { doSearch() }

    private val queryWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            if (suppressWatcher) return
            scheduleSearch()
        }
    }

    init {
        val metrics = activity.resources.displayMetrics
        b.searchBackdropFrame.layoutParams = b.searchBackdropFrame.layoutParams.apply {
            height = minOf((0.95f * metrics.heightPixels).toInt(), (0.54f * metrics.widthPixels).toInt())
        }
        b.rvResults.layoutManager = GridLayoutManager(activity, spanCount())
        b.rvResults.adapter = adapter
        b.rvResults.itemAnimator = null

        b.btnSearch.tvFocus(1.05f, false)
        b.btnClearSearch.tvFocus(1.06f, false)
        listOf(b.chipAll, b.chipDub, b.chipSub, b.btnAdvancedFilters, b.btnResetFilters, b.btnLoadMore)
            .forEach { it.tvFocus(1.05f, false) }
        b.chipAll.isSelected = true

        buildSuggestions()
        attachSpinner(b.spinnerGenre, { advancedFilters.genre }) {
            advancedFilters = advancedFilters.copy(genre = it)
        }
        attachSpinner(b.spinnerYear, { advancedFilters.year }) {
            advancedFilters = advancedFilters.copy(year = it)
        }
        attachSpinner(b.spinnerStudio, { advancedFilters.studio }) {
            advancedFilters = advancedFilters.copy(studio = it)
        }
        attachSpinner(b.spinnerSort, { advancedFilters.sort }) {
            advancedFilters = advancedFilters.copy(sort = it)
        }
        populateInitialSpinners()

        b.btnSearch.setOnClickListener { doSearch() }
        b.btnClearSearch.setOnClickListener {
            setQueryText("")
            syncClearButton()
            b.etQuery.requestFocus()
            scheduleSearch()
        }
        b.etQuery.addTextChangedListener(queryWatcher)
        b.etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                b.etQuery.removeCallbacks(searchDelayRunnable)
                doSearch()
                true
            } else {
                false
            }
        }
        b.etQuery.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    b.chipAll.requestFocus()
                    true
                }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> {
                    b.etQuery.removeCallbacks(searchDelayRunnable)
                    doSearch()
                    true
                }
                else -> false
            }
        }
        b.chipAll.setOnClickListener { setFilter(SearchFilter.ALL) }
        b.chipDub.setOnClickListener { setFilter(SearchFilter.DUB) }
        b.chipSub.setOnClickListener { setFilter(SearchFilter.SUB) }
        b.btnAdvancedFilters.setOnClickListener { toggleAdvancedPanel() }
        b.btnResetFilters.setOnClickListener { resetAdvancedFilters() }
        b.btnLoadMore.setOnClickListener { loadNextPage() }
        b.tvStatus.setOnClickListener { retryAction?.invoke() }

        b.rvResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                val lastVisible = lm.findLastVisibleItemPosition()
                val total = adapter.itemCountNow()
                val retry = retryAction
                if (retry != null) {
                    val nearBottom = total > 0 && lastVisible >= total - 2
                    if (nearBottom) {
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastRetryAtMs >= 700L) {
                            lastRetryAtMs = now
                            retry()
                        }
                    }
                    return
                }
                if (PagingPolicy.shouldLoadMore(
                        lastVisibleItem = lastVisible,
                        itemCount = total,
                        loading = loading || loadingMore,
                        hasMore = currentPage < lastPage,
                    )
                ) {
                    loadNextPage()
                }
            }
        })
    }

    private fun spanCount(): Int {
        val availableDp = (activity.resources.configuration.screenWidthDp - 82).coerceAtLeast(320)
        return (availableDp / 156).coerceAtLeast(2)
    }

    private fun buildSuggestions() {
        val density = activity.resources.displayMetrics.density
        b.suggestionsContainer.removeAllViews()
        for (title in SearchControls.SUGGESTIONS) {
            val chip = TextView(activity).apply {
                text = title
                textSize = 12f
                setTextColor(0xFFFFFFFF.toInt())
                setBackgroundResource(R.drawable.bg_search_suggestion)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(
                    (14 * density).toInt(),
                    (7 * density).toInt(),
                    (14 * density).toInt(),
                    (7 * density).toInt(),
                )
                isFocusable = true
                isClickable = true
                tvFocus(1.05f, false)
                setOnClickListener {
                    setQueryText(title)
                    scheduleSearch()
                    b.etQuery.requestFocus()
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = (8 * density).toInt(); marginEnd = (8 * density).toInt() }
            b.suggestionsContainer.addView(chip, lp)
        }
    }

    private fun populateInitialSpinners() {
        populateSpinner(b.spinnerGenre, listOf(""), listOf("Tutti"), "")
        populateSpinner(b.spinnerYear, listOf(""), listOf("Tutti"), "")
        populateSpinner(b.spinnerStudio, listOf(""), listOf("Tutti"), "")
        populateSpinner(
            b.spinnerSort,
            SORT_VALUES,
            SORT_LABELS,
            "",
        )
    }

    private fun populateSpinner(spinner: Spinner, entries: List<String>, labels: List<String>, selected: String) {
        val spinnerAdapter = ArrayAdapter(activity, R.layout.item_spinner, labels)
        spinnerAdapter.setDropDownViewResource(R.layout.item_spinner_dropdown)
        spinner.adapter = spinnerAdapter
        spinner.tag = entries
        val position = entries.indexOf(selected).let { if (it >= 0) it else 0 }
        spinner.setSelection(position, false)
    }

    private fun attachSpinner(spinner: Spinner, get: () -> String, set: (String) -> Unit) {
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (populatingSpinners) return
                val entries = spinner.tag as? List<String> ?: return
                val value = entries.getOrNull(position).orEmpty()
                if (value == get()) return
                set(value)
                renderGrid()
                updateStatus()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun populateAdvancedFilters() {
        populatingSpinners = true
        try {
            val genreOptions = SearchControls.filterOptions(items) { it.genres }
            if (advancedFilters.genre.isNotEmpty() && advancedFilters.genre !in genreOptions) {
                advancedFilters = advancedFilters.copy(genre = "")
            }
            populateSpinner(
                b.spinnerGenre,
                listOf("") + genreOptions,
                listOf("Tutti") + genreOptions,
                advancedFilters.genre,
            )

            val yearOptions = SearchControls.filterOptions(items) { record ->
                if (record.year.isNotBlank()) listOf(record.year) else emptyList()
            }
            if (advancedFilters.year.isNotEmpty() && advancedFilters.year !in yearOptions) {
                advancedFilters = advancedFilters.copy(year = "")
            }
            populateSpinner(
                b.spinnerYear,
                listOf("") + yearOptions,
                listOf("Tutti") + yearOptions,
                advancedFilters.year,
            )

            val studioOptions = SearchControls.filterOptions(items) { it.studios }
            if (advancedFilters.studio.isNotEmpty() && advancedFilters.studio !in studioOptions) {
                advancedFilters = advancedFilters.copy(studio = "")
            }
            populateSpinner(
                b.spinnerStudio,
                listOf("") + studioOptions,
                listOf("Tutti") + studioOptions,
                advancedFilters.studio,
            )

            if (advancedFilters.sort !in SORT_VALUES) {
                advancedFilters = advancedFilters.copy(sort = "")
            }
            populateSpinner(b.spinnerSort, SORT_VALUES, SORT_LABELS, advancedFilters.sort)
        } finally {
            populatingSpinners = false
        }
    }

    private fun resetAdvancedFilters() {
        advancedFilters = AdvancedSearchFilters()
        populatingSpinners = true
        try {
            listOf(b.spinnerGenre, b.spinnerYear, b.spinnerStudio, b.spinnerSort).forEach { spinner ->
                spinner.setSelection(0, false)
            }
        } finally {
            populatingSpinners = false
        }
        renderGrid()
        updateStatus()
    }

    private fun toggleAdvancedPanel() {
        val expanded = b.advancedPanel.visibility == View.VISIBLE
        b.advancedPanel.visibility = if (expanded) View.GONE else View.VISIBLE
        b.btnAdvancedFilters.isSelected = !expanded
        b.btnAdvancedFilters.text = if (expanded) "Filtri avanzati ▾" else "Filtri avanzati ▴"
    }

    private fun setFilter(newFilter: SearchFilter) {
        b.etQuery.removeCallbacks(searchDelayRunnable)
        filter = newFilter
        b.chipAll.isSelected = newFilter == SearchFilter.ALL
        b.chipDub.isSelected = newFilter == SearchFilter.DUB
        b.chipSub.isSelected = newFilter == SearchFilter.SUB
        doSearch()
    }

    private fun setQueryText(text: String) {
        suppressWatcher = true
        try {
            b.etQuery.setText(text)
            b.etQuery.setSelection(b.etQuery.text?.length ?: 0)
        } finally {
            suppressWatcher = false
        }
    }

    private fun syncClearButton() {
        b.btnClearSearch.visibility =
            if (b.etQuery.text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(b.etQuery.windowToken, 0)
    }

    private fun setStatusAction(action: (() -> Unit)?) {
        retryAction = action
        b.tvStatus.isFocusable = action != null
        b.tvStatus.isClickable = action != null
        b.tvStatus.setOnClickListener(if (action != null) View.OnClickListener { action() } else null)
        b.tvStatus.setTextColor(
            ContextCompat.getColor(activity, if (action != null) R.color.error_accent else R.color.text_soft)
        )
        if (action == null && b.tvStatus.isFocused) {
            b.tvStatus.post {
                if (adapter.itemCountNow() > 0) {
                    b.rvResults.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                        ?: b.etQuery.requestFocus()
                } else {
                    b.etQuery.requestFocus()
                }
            }
        }
    }

    private suspend fun fetchPage(query: String, page: Int): ArchivePage {
        // Capture the filter at call time: changing chips while a request is in flight must
        // not mix pages/cache entries of different filters.
        val activeFilter = filter
        val cacheKey = "${activeFilter.name}|$query|$page"
        cache.get(cacheKey)?.let { return it }
        val result = when {
            query.isNotEmpty() ->
                AnimeUnityApi.archive(query = query, language = if (activeFilter == SearchFilter.DUB) "ita" else null, page = page)
            activeFilter == SearchFilter.DUB -> AnimeUnityApi.archive(language = "ita", sortBy = "members", page = page)
            else -> AnimeUnityApi.archive(sortBy = "members", page = page)
        }
        val pageResult = if (activeFilter == SearchFilter.SUB) result.copy(items = result.items.filter { !it.dubbed }) else result
        cache.put(cacheKey, pageResult)
        return pageResult
    }

    private fun scheduleSearch() {
        b.etQuery.removeCallbacks(searchDelayRunnable)
        searchToken++
        syncClearButton()
        b.tvStatus.visibility = View.VISIBLE
        b.tvStatus.text = "Ricerca in corso…"
        setStatusAction(null)
        b.progress.visibility = View.VISIBLE
        b.etQuery.postDelayed(searchDelayRunnable, SEARCH_DEBOUNCE_MS)
    }

    private fun renderGrid() {
        displayedItems = SearchControls.filteredItems(items, advancedFilters)
        adapter.submit(displayedItems)
        val showEmpty = hasSearchResult && displayedItems.isEmpty()
        b.emptyState.visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (showEmpty) {
            b.tvEmptyTitle.text = SearchControls.emptyHeading(items.isNotEmpty())
            b.tvEmptySubtitle.text = SearchControls.EMPTY_SUBTITLE
        }
        b.btnLoadMore.visibility =
            if (hasSearchResult && currentPage < lastPage) View.VISIBLE else View.GONE
    }

    private fun updateStatus() {
        setStatusAction(null)
        val text = SearchControls.statusText(
            query = currentQuery,
            loadedCount = items.size,
            displayedCount = displayedItems.size,
            filter = filter,
            filters = advancedFilters,
            currentPage = currentPage,
            lastPage = lastPage,
        )
        b.tvStatus.text = text
        b.tvStatus.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun doSearch() {
        b.etQuery.removeCallbacks(searchDelayRunnable)
        hideKeyboard()
        val query = b.etQuery.text?.toString()?.trim().orEmpty()
        val token = ++searchToken
        currentQuery = query
        currentPage = 1
        lastPage = 1
        loading = true
        loadingMore = false
        retryAction = null
        b.progress.visibility = View.VISIBLE
        b.tvStatus.visibility = View.VISIBLE
        b.tvStatus.text = "Ricerca in corso…"
        setStatusAction(null)
        activity.lifecycleScope.launch {
            val result = try {
                Result.success(fetchPage(query, 1))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (token != searchToken) return@launch
            loading = false
            b.progress.visibility = View.GONE
            result.onSuccess { page ->
                val raw = page.items
                items = SearchControls.dedupe(raw)
                currentPage = maxOf(page.currentPage, 1)
                lastPage = maxOf(page.lastPage, currentPage)
                hasSearchResult = true
                populateAdvancedFilters()
                renderGrid()
                updateStatus()
                b.rvResults.scrollToPosition(0)
                // A page can be empty only after the client-side "Sottotitolati" filter:
                // keep fetching until something is shown or there are no more pages.
                if (raw.isEmpty() && currentPage < lastPage) loadNextPage()
            }.onFailure { e ->
                items = emptyList()
                hasSearchResult = true
                renderGrid()
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Errore di rete"
                b.tvStatus.visibility = View.VISIBLE
                b.tvStatus.text = "Errore: $msg - premi Invio per riprovare"
                setStatusAction { doSearch() }
            }
        }
    }

    private fun loadNextPage() {
        if (loading || loadingMore) return
        if (currentPage >= lastPage) return
        val token = searchToken
        val next = currentPage + 1
        val query = currentQuery
        loadingMore = true
        activity.lifecycleScope.launch {
            val result = try {
                Result.success(fetchPage(query, next))
            } catch (e: CancellationException) {
                loadingMore = false
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            loadingMore = false
            if (token != searchToken) return@launch
            result.onSuccess { page ->
                val raw = page.items
                val seen = items.mapTo(HashSet()) { it.id }
                val fresh = raw.filter { seen.add(it.id) }
                items = items + fresh
                currentPage = maxOf(page.currentPage, next)
                lastPage = maxOf(page.lastPage, currentPage)
                populateAdvancedFilters()
                renderGrid()
                updateStatus()
                if (raw.isEmpty() && currentPage < lastPage) loadNextPage()
            }.onFailure { e ->
                // Keep the results already on screen; the TV user can press OK on the
                // status line (or scroll again) to retry the failed page.
                val msg = e.message?.takeIf { it.isNotBlank() } ?: "Errore di rete"
                b.tvStatus.visibility = View.VISIBLE
                b.tvStatus.text =
                    "Errore: $msg - ${items.size} titoli - premi Invio per riprovare"
                setStatusAction { loadNextPage() }
            }
        }
    }

    override fun onShown() {
        syncClearButton()
        if (!loadedOnce) {
            loadedOnce = true
            doSearch()
        }
    }

    override fun onHidden() = Unit

    override fun focusInitial() {
        // Returning with results: keep the grid scroll and focus the first visible card.
        // Otherwise start from the query box as usual.
        val lm = b.rvResults.layoutManager as? GridLayoutManager
        val firstVisible = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        if (adapter.itemCountNow() > 0 && firstVisible != RecyclerView.NO_POSITION) {
            b.rvResults.post {
                b.rvResults.findViewHolderForAdapterPosition(firstVisible)?.itemView?.requestFocus()
                    ?: b.etQuery.requestFocus()
            }
        } else {
            b.etQuery.requestFocus()
        }
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 250L
        val SORT_VALUES = listOf("", "title", "year", "score")
        val SORT_LABELS = listOf("Rilevanza", "Titolo A–Z", "Anno più recente", "Voto più alto")
    }
}
