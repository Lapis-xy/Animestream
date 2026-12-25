package com.animestream.tv.ui

import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeSeason
import java.util.Locale

enum class EpisodeFilter { ALL, UNWATCHED, WATCHED }

/** One card in the Detail "La saga" strip (either the current anime or a related season). */
data class SeasonEntry(
    val malId: Long?,
    val title: String,
    val year: Int,
    val current: Boolean,
    val record: AnimeRecord? = null,
)

data class EditionSetup(
    val editions: List<String>,
    val options: List<String>,
    val selected: String?,
    val showChips: Boolean,
)

/**
 * Pure detail-screen rules matching desktop `detail.js`: editions derived from the episode
 * video languages, season ordering around the current anime, and episode summaries/filters.
 */
object DetailControls {
    fun editionSetup(
        languages: List<String>,
        current: String? = null,
        preserveCurrent: Boolean = false,
    ): EditionSetup {
        val editions = languages.map { it.lowercase(Locale.ROOT) }
            .filter { it.isNotBlank() }
            .distinct()
        val hasIta = editions.contains("ita")
        val selected = when {
            !hasIta -> editions.firstOrNull { it != "ita" } ?: editions.firstOrNull()
            preserveCurrent && current != null && editions.contains(current) -> current
            else -> "ita"
        }
        val options = ArrayList<String>()
        if (hasIta) options.add("ita")
        editions.firstOrNull { it != "ita" }?.let { options.add(it) }
        return EditionSetup(editions, options, selected, editions.size > 1)
    }

    fun orderSeasons(record: AnimeRecord, related: List<AnimeSeason>): List<SeasonEntry> {
        fun yearOf(season: AnimeSeason): Int = if (season.seasonYear > 0) season.seasonYear else 0
        val sortKey = compareBy<AnimeSeason> {
            val year = yearOf(it)
            if (year > 0) year else Int.MAX_VALUE
        }
        val prequels = related.filter { it.relationType.equals("PREQUEL", ignoreCase = true) }
            .sortedWith(sortKey)
        val sequels = related.filter { it.relationType.equals("SEQUEL", ignoreCase = true) }
            .sortedWith(sortKey)
        val entries = ArrayList<SeasonEntry>(prequels.size + sequels.size + 1)
        for (season in prequels) {
            entries.add(SeasonEntry(season.malId, season.title, yearOf(season), current = false))
        }
        entries.add(
            SeasonEntry(
                malId = record.malId,
                title = record.title,
                year = record.year.toIntOrNull() ?: 0,
                current = true,
                record = record,
            )
        )
        for (season in sequels) {
            entries.add(SeasonEntry(season.malId, season.title, yearOf(season), current = false))
        }
        return entries
    }

    fun episodeSummary(loaded: Int, total: Int): String {
        val currentCount = if (total > 0) total else loaded
        return if (loaded < currentCount) {
            "$loaded episodi caricati · $currentCount totali"
        } else {
            "$currentCount episodi"
        }
    }

    fun episodeStatus(watched: Boolean, inProgress: Boolean, available: Boolean): String = when {
        watched -> "Visto"
        inProgress -> "Riprendi"
        available -> "Disponibile"
        else -> "Non disponibile"
    }

    fun matchesEpisode(
        number: String,
        watched: Boolean,
        filter: EpisodeFilter,
        query: String,
    ): Boolean {
        if (filter == EpisodeFilter.WATCHED && !watched) return false
        if (filter == EpisodeFilter.UNWATCHED && watched) return false
        return query.isEmpty() || number.lowercase(Locale.ROOT).contains(query)
    }
}
