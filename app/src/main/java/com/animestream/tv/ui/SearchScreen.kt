package com.animestream.tv.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.animestream.tv.R
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeUnityApi
import com.animestream.tv.databinding.ScreenSearchBinding
import com.animestream.tv.util.tvFocus
import kotlinx.coroutines.launch

/**
 * Search + browse grid. Query goes to `/api/archive?query=`; "Doppiati" asks the API for
 * `language=ita`; "Sottotitolati" is applied on the returned page (the API cannot express
 * "not dubbed"). With an empty box it shows what is trending so the tab is never blank.
 */
class SearchScreen(private val activity: MainActivity) : Screen {

    private enum class Filter { ALL, DUB, SUB }

    private val b = ScreenSearchBinding.inflate(LayoutInflater.from(activity))
    override val view: View get() = b.root

    private val adapter = AnimeCardAdapter(isGrid = true) { openDetail(activity, it) }
    private var filter = Filter.ALL
    private var searchToken = 0
    private var loadedOnce = false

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

    private fun doSearch() {
        hideKeyboard()
        val query = b.etQuery.text?.toString()?.trim().orEmpty()
        val token = ++searchToken
        b.progress.visibility = View.VISIBLE
        b.tvStatus.text = "Ricerca in corso…"
        b.tvStatus.isFocusable = false
        b.tvStatus.isClickable = false
        b.tvStatus.setOnClickListener(null)
        activity.lifecycleScope.launch {
            val result = runCatching {
                val page = when {
                    query.isNotEmpty() ->
                        AnimeUnityApi.archive(query = query, language = if (filter == Filter.DUB) "ita" else null)
                    filter == Filter.DUB -> AnimeUnityApi.archive(language = "ita", sortBy = "members")
                    else -> AnimeUnityApi.archive(sortBy = "members")
                }
                var items: List<AnimeRecord> = page.items
                if (filter == Filter.SUB) items = items.filter { !it.dubbed }
                items
            }
            if (token != searchToken) return@launch
            b.progress.visibility = View.GONE
            result.onSuccess { items ->
                adapter.submit(items)
                b.tvStatus.text = when {
                    items.isEmpty() -> "Nessun risultato"
                    query.isEmpty() && filter == Filter.ALL -> "Di tendenza  ·  ${items.size} titoli"
                    query.isEmpty() -> "${items.size} titoli"
                    else -> "${items.size} risultati per «$query»"
                }
            }.onFailure { e ->
                adapter.submit(emptyList())
                b.tvStatus.text = "⚠ ${e.message ?: "Errore di rete"} — premi OK per riprovare"
                b.tvStatus.isFocusable = true
                b.tvStatus.isClickable = true
                b.tvStatus.setOnClickListener { doSearch() }
            }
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
