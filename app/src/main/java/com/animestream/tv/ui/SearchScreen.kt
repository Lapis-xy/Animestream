package com.animestream.tv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.data.ArchivePage
import com.animestream.tv.data.PagingPolicy
import com.animestream.tv.databinding.ScreenSearchBinding
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Search + browse grid. Query goes to `/api/archive?query=`; "Doppiati" asks the API for
 * `language=ita`; "Sottotitolati" is applied on every returned page (the API cannot
 * express "not dubbed"). With an empty box it shows what is trending so the tab is never
 * blank. Reaching the bottom of the grid fetches the next page (infinite scroll).
 */
class SearchScreen(private val activity: MainActivity) : Screen {

    private enum class Filter { ALL, DUB, SUB }

    private val b = ScreenSearchBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val adapter = AnimeCardAdapter(isGrid = true) { openDetail(activity, it) }
    private var filter = Filter.ALL
    private var searchToken = 0
    private var loadedOnce = false

    private var currentQuery = ""
    private var currentPage = 1
    private var lastPage = 1
    private var loading = false
    private var loadingMore = false

    init {
        b.rvResults.layoutManager = GridLayoutManager(activity, spanCount())
        b.rvResults.adapter = adapter
        b.rvResults.itemAnimator = null

        b.btnSearch.tvFocus(1.05f, false)
        listOf(b.chipAll, b.chipDub, b.chipSub).forEach { it.tvFocus(1.05f, false) }
        b.chipAll.isSelected = true

        b.btnSearch.setOnClickListener { doSearch() }
        b.chipAll.setOnClickListener { setFilter(Filter.ALL) }
        b.chipDub.setOnClickListener { setFilter(Filter.DUB) }
        b.chipSub.setOnClickListener { setFilter(Filter.SUB) }
        b.etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                doSearch()
                true
            } else {
                false
            }
        }
        b.rvResults.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val lm = recyclerView.layoutManager as? GridLayoutManager ?: return
                val lastVisible = lm.findLastVisibleItemPosition()
                if (PagingPolicy.shouldLoadMore(
                        lastVisibleItem = lastVisible,
                        itemCount = adapter.itemCountNow(),
                        loading = loading || loadingMore,
                        hasMore = currentPage < lastPage,
                    )
                ) {
                    loadNextPage()
                }
            }
        })
    }

    private fun spanCount(): Int =
        (activity.resources.configuration.screenWidthDp / 156).coerceAtLeast(2)

    private fun setFilter(newFilter: Filter) {
        filter = newFilter
        b.chipAll.isSelected = newFilter == Filter.ALL
        b.chipDub.isSelected = newFilter == Filter.DUB
        b.chipSub.isSelected = newFilter == Filter.SUB
        doSearch()
    }

    private fun hideKeyboard() {
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(b.etQuery.windowToken, 0)
    }

    private fun setStatusAction(action: (() -> Unit)?) {
        b.tvStatus.isFocusable = action != null
        b.tvStatus.isClickable = action != null
        b.tvStatus.setOnClickListener(if (action != null) View.OnClickListener { action() } else null)
    }

    private suspend fun fetchPage(query: String, page: Int): ArchivePage {
        val result = when {
            query.isNotEmpty() ->
                AnimeUnityApi.archive(query = query, language = if (filter == Filter.DUB) "ita" else null, page = page)
            filter == Filter.DUB -> AnimeUnityApi.archive(language = "ita", sortBy = "members", page = page)
            else -> AnimeUnityApi.archive(sortBy = "members", page = page)
        }
        return if (filter == Filter.SUB) result.copy(items = result.items.filter { !it.dubbed }) else result
    }

    private fun doSearch() {
        hideKeyboard()
        val query = b.etQuery.text?.toString()?.trim().orEmpty()
        val token = ++searchToken
        currentQuery = query
        currentPage = 1
        lastPage = 1
        loading = true
        loadingMore = false
        b.progress.visibility = View.VISIBLE
        b.tvStatus.text = "Ricerca in corso…"
        setStatusAction(null)
        activity.lifecycleScope.launch {
            val result = try {
                Result.success(fetchPage(query, 1))
            } catch (e: CancellationException) {
                loading = false
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (token != searchToken) return@launch
            loading = false
            b.progress.visibility = View.GONE
            result.onSuccess { page ->
                adapter.submit(page.items)
                currentPage = maxOf(page.currentPage, 1)
                lastPage = maxOf(page.lastPage, currentPage)
                updateStatus(query, adapter.itemCountNow())
                // A page can be empty only after the client-side "Sottotitolati" filter:
                // keep fetching until something is shown or there are no more pages.
                if (page.items.isEmpty() && currentPage < lastPage) loadNextPage()
            }.onFailure { e ->
                adapter.submit(emptyList())
                b.tvStatus.text = "⚠ ${e.message ?: "Errore di rete"} — premi OK per riprovare"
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
                adapter.append(page.items)
                currentPage = maxOf(page.currentPage, next)
                lastPage = maxOf(page.lastPage, currentPage)
                updateStatus(query, adapter.itemCountNow())
                if (page.items.isEmpty() && currentPage < lastPage) loadNextPage()
            }.onFailure { e ->
                // Keep the results already on screen; the TV user can press OK on the
                // status line (or scroll again) to retry the failed page.
                b.tvStatus.text =
                    "⚠ ${e.message ?: "Errore di rete"} · ${adapter.itemCountNow()} titoli — premi OK per riprovare"
                setStatusAction { loadNextPage() }
            }
        }
    }

    private fun updateStatus(query: String, count: Int) {
        setStatusAction(null)
        b.tvStatus.text = when {
            count == 0 && currentPage >= lastPage -> "Nessun risultato"
            query.isEmpty() && filter == Filter.ALL -> "Di tendenza  ·  $count titoli"
            query.isEmpty() -> "$count titoli"
            else -> "$count risultati per «$query»"
        }
    }

    override fun onShown() {
        if (!loadedOnce) {
            loadedOnce = true
            doSearch()
        }
    }

    override fun onHidden() = Unit

    override fun focusInitial() {
        b.etQuery.requestFocus()
    }
}
