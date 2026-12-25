package com.animestream.tv.ui

import com.animestream.tv.data.AnimeRecord
import java.text.Collator
import java.util.Locale

enum class SearchFilter { ALL, DUB, SUB }

/** Desktop 1.9.0 advanced search filters, keyed by the same values as the select controls. */
data class AdvancedSearchFilters(
    val genre: String = "",
    val year: String = "",
    val studio: String = "",
    val sort: String = "",
) {
    val isActive: Boolean
        get() = genre.isNotEmpty() || year.isNotEmpty() || studio.isNotEmpty() || sort.isNotEmpty()
}

/**
 * Pure filtering/sorting/status logic for Search, kept out of the Android views so it can be
 * unit-tested against the desktop `search.js` behaviour.
 */
object SearchControls {
    private val italian: Collator = Collator.getInstance(Locale.ITALIAN)

    private fun compareItalian(a: String, b: String): Int {
        val compared = italian.compare(a.lowercase(Locale.ITALIAN), b.lowercase(Locale.ITALIAN))
        return if (compared != 0) compared else a.compareTo(b, ignoreCase = true)
    }

    fun filteredItems(
        items: List<AnimeRecord>,
        filters: AdvancedSearchFilters,
    ): List<AnimeRecord> {
        val result = items.filter { record ->
            (filters.genre.isEmpty() || record.genres.contains(filters.genre)) &&
                (filters.year.isEmpty() || record.year == filters.year) &&
                (filters.studio.isEmpty() || record.studios.contains(filters.studio))
        }.toMutableList()
        when (filters.sort) {
            "title" -> result.sortWith { a, b -> compareItalian(a.title, b.title) }
            "year" -> result.sortWith(compareByDescending<AnimeRecord> { it.year.toDoubleOrNull() ?: 0.0 })
            "score" -> result.sortWith(compareByDescending<AnimeRecord> { it.score.toDoubleOrNull() ?: 0.0 })
        }
        return result
    }

    fun filterOptions(
        items: List<AnimeRecord>,
        values: (AnimeRecord) -> List<String>,
    ): List<String> =
        items.flatMap(values)
            .filter { it.isNotBlank() }
            .distinct()
            .sortedWith { a, b -> compareItalian(a, b) }

    /** De-duplicates a page by anime id, preserving the first occurrence (desktop `Number(id)`). */
    fun dedupe(items: List<AnimeRecord>): List<AnimeRecord> {
        val seen = HashSet<Long>()
        return items.filter { seen.add(it.id) }
    }

    fun statusText(
        query: String,
        loadedCount: Int,
        displayedCount: Int,
        filter: SearchFilter,
        filters: AdvancedSearchFilters,
        currentPage: Int,
        lastPage: Int,
    ): String {
        if (filters.isActive) {
            return "$displayedCount risultati filtrati · $loadedCount titoli caricati"
        }
        return when {
            loadedCount == 0 && currentPage >= lastPage -> "Nessun risultato"
            query.isEmpty() && filter == SearchFilter.ALL -> "TENDENZA  ·  $loadedCount titoli"
            query.isEmpty() -> "$loadedCount titoli"
            else -> "$loadedCount risultati per «$query»"
        }
    }

    fun emptyHeading(hasLoadedItems: Boolean): String =
        if (hasLoadedItems) "Nessun anime corrisponde ai filtri selezionati" else "Nessun risultato trovato"

    const val EMPTY_SUBTITLE = "Prova a modificare la ricerca o dai un’occhiata a questi titoli:"
    val SUGGESTIONS = listOf("One Piece", "Naruto", "Demon Slayer")
}
