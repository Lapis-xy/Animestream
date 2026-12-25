package com.animestream.tv

import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AnimeSeason
import com.animestream.tv.ui.AdvancedSearchFilters
import com.animestream.tv.ui.DetailControls
import com.animestream.tv.ui.EpisodeFilter
import com.animestream.tv.ui.ListControls
import com.animestream.tv.ui.SearchControls
import com.animestream.tv.ui.SearchFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the desktop-parity rules extracted from Home/Search/Detail/List. */
class UiControlsTest {

    private fun record(
        id: Long = 1L,
        title: String = "Titolo",
        year: String = "2020",
        score: String = "7.5",
        genres: List<String> = listOf("Action"),
        studios: List<String> = listOf("Studio A"),
        statuses: List<String> = listOf("ongoing"),
        episodeCount: Int = 12,
        malId: Long? = 10L,
    ) = AnimeRecord(
        id = id,
        slug = "slug-$id",
        title = title,
        type = "tv",
        year = year,
        score = score,
        plot = "",
        genres = genres,
        studios = studios,
        posterUrl = "",
        bannerUrl = "",
        posterColor = "#000000",
        languages = listOf("ita", "jpn"),
        statuses = statuses,
        episodeCount = episodeCount,
        anilistId = 20L,
        malId = malId,
    )

    // ------------------------------------------------------------------ // SEARCH

    @Test
    fun searchFiltersByGenreYearStudioAndSorts() {
        val items = listOf(
            record(id = 1, title = "Zeta", year = "2020", score = "8.0", genres = listOf("Action")),
            record(id = 2, title = "alfa", year = "2019", score = "9.0", genres = listOf("Drama")),
            record(id = 3, title = "Beta", year = "2021", score = "7.0", genres = listOf("Action", "Drama")),
        )
        assertEquals(
            listOf(3L),
            SearchControls.filteredItems(
                items,
                AdvancedSearchFilters(genre = "Action", year = "2021"),
            ).map { it.id },
        )
        assertEquals(
            listOf(2L, 3L),
            SearchControls.filteredItems(
                items,
                AdvancedSearchFilters(genre = "Drama", studio = "Studio A", sort = "score"),
            ).map { it.id },
        )
        assertEquals(
            listOf(3L, 1L, 2L),
            SearchControls.filteredItems(items, AdvancedSearchFilters(sort = "year")).map { it.id },
        )
        assertEquals(
            listOf(2L, 3L, 1L),
            SearchControls.filteredItems(items, AdvancedSearchFilters(sort = "title")).map { it.id },
        )
    }

    @Test
    fun searchStatusAndEmptyTextsMatchDesktop() {
        val none = AdvancedSearchFilters()
        assertEquals(
            "TENDENZA  ·  12 titoli",
            SearchControls.statusText("", 12, 12, SearchFilter.ALL, none, 1, 1),
        )
        assertEquals(
            "12 titoli",
            SearchControls.statusText("", 12, 12, SearchFilter.DUB, none, 1, 1),
        )
        assertEquals(
            "5 risultati per «naruto»",
            SearchControls.statusText("naruto", 5, 5, SearchFilter.ALL, none, 1, 1),
        )
        assertEquals(
            "Nessun risultato",
            SearchControls.statusText("", 0, 0, SearchFilter.ALL, none, 1, 1),
        )
        assertEquals(
            "2 risultati filtrati · 10 titoli caricati",
            SearchControls.statusText(
                "naruto",
                10,
                2,
                SearchFilter.ALL,
                AdvancedSearchFilters(sort = "score"),
                1,
                1,
            ),
        )
        assertEquals("Nessun risultato trovato", SearchControls.emptyHeading(false))
        assertEquals("Nessun anime corrisponde ai filtri selezionati", SearchControls.emptyHeading(true))
        assertEquals(listOf("One Piece", "Naruto", "Demon Slayer"), SearchControls.SUGGESTIONS)
    }

    @Test
    fun searchDedupeAndFilterOptionsKeepOrderAndItalianCollation() {
        val items = listOf(
            record(id = 7, title = "Uno"),
            record(id = 7, title = "Duplicato"),
            record(id = 8, title = "Due"),
            record(id = 9, title = "Tre"),
        )
        assertEquals(listOf(7L, 8L, 9L), SearchControls.dedupe(items).map { it.id })
        assertEquals(
            listOf("Action", "Drama"),
            SearchControls.filterOptions(
                listOf(record(genres = listOf("Drama", "Action")), record(genres = listOf("Action"))),
            ) { it.genres },
        )
    }

    // ------------------------------------------------------------------ // DETAIL

    @Test
    fun detailEditionsComeFromEpisodeLanguages() {
        val dub = DetailControls.editionSetup(listOf("jpn", "ita", "ita"))
        assertEquals(listOf("jpn", "ita"), dub.editions)
        assertEquals("ita", dub.selected)
        assertEquals(listOf("ita", "jpn"), dub.options)
        assertTrue(dub.showChips)

        val subOnly = DetailControls.editionSetup(listOf("jpn"))
        assertEquals("jpn", subOnly.selected)
        assertFalse(subOnly.showChips)

        val noIta = DetailControls.editionSetup(listOf("eng", "jpn"))
        assertEquals("eng", noIta.selected)
        assertTrue(noIta.showChips)

        // A user choice is preserved while that language still exists after refresh.
        assertEquals(
            "jpn",
            DetailControls.editionSetup(listOf("ita", "jpn"), current = "jpn", preserveCurrent = true).selected,
        )
        assertEquals(
            "ita",
            DetailControls.editionSetup(listOf("ita"), current = "jpn", preserveCurrent = true).selected,
        )
        assertNull(DetailControls.editionSetup(emptyList()).selected)
    }

    @Test
    fun detailSeasonsAreOrderedPrequelsCurrentSequels() {
        val current = record(id = 5, title = "Stagione 2", year = "2022", malId = 500L)
        val seasons = listOf(
            AnimeSeason(id = 1, malId = 102, title = "Sequel senza anno", relationType = "SEQUEL", seasonYear = 0, format = "TV"),
            AnimeSeason(id = 2, malId = 101, title = "Prequel", relationType = "PREQUEL", seasonYear = 2020, format = "TV"),
            AnimeSeason(id = 3, malId = 100, title = "Prequel senza anno", relationType = "PREQUEL", seasonYear = 0, format = "TV"),
            AnimeSeason(id = 4, malId = 102, title = "Sequel 2024", relationType = "SEQUEL", seasonYear = 2024, format = "TV"),
            AnimeSeason(id = 6, malId = 999, title = "Altro", relationType = "SPINOFF", seasonYear = 2021, format = "TV"),
        )
        val ordered = DetailControls.orderSeasons(current, seasons)
        assertEquals(
            listOf("Prequel", "Prequel senza anno", "Stagione 2", "Sequel 2024", "Sequel senza anno"),
            ordered.map { it.title },
        )
        assertEquals(listOf(2020, 0, 2022, 2024, 0), ordered.map { it.year })
        assertEquals(listOf(false, false, true, false, false), ordered.map { it.current })
        assertEquals(500L, ordered[2].malId)
    }

    @Test
    fun detailEpisodeSummaryStatusAndFilteringMatchDesktop() {
        assertEquals("12 episodi", DetailControls.episodeSummary(12, 12))
        assertEquals("12 episodi", DetailControls.episodeSummary(12, 0))
        assertEquals("30 episodi caricati · 120 totali", DetailControls.episodeSummary(30, 120))

        assertEquals("Visto", DetailControls.episodeStatus(watched = true, inProgress = true, available = true))
        assertEquals("Riprendi", DetailControls.episodeStatus(watched = false, inProgress = true, available = true))
        assertEquals("Disponibile", DetailControls.episodeStatus(watched = false, inProgress = false, available = true))
        assertEquals("Non disponibile", DetailControls.episodeStatus(watched = false, inProgress = false, available = false))

        assertTrue(DetailControls.matchesEpisode("12", false, EpisodeFilter.ALL, ""))
        assertTrue(DetailControls.matchesEpisode("12", false, EpisodeFilter.UNWATCHED, "1"))
        assertFalse(DetailControls.matchesEpisode("12", true, EpisodeFilter.UNWATCHED, ""))
        assertTrue(DetailControls.matchesEpisode("12", true, EpisodeFilter.WATCHED, "2"))
        assertFalse(DetailControls.matchesEpisode("12", false, EpisodeFilter.WATCHED, ""))
        assertFalse(DetailControls.matchesEpisode("12", true, EpisodeFilter.ALL, "99"))
    }

    // ------------------------------------------------------------------ // LIST

    @Test
    fun listStatsSummaryTitlesAndBadgesMatchDesktop() {
        assertEquals("00", ListControls.count(0))
        assertEquals("01", ListControls.count(1))
        assertEquals("12", ListControls.count(12))
        assertEquals("100", ListControls.count(100))

        assertEquals("1 episodio da riprendere · 2 anime in visione", ListControls.summary(1, 2, 3))
        assertEquals("3 episodi da riprendere · 0 anime in visione", ListControls.summary(3, 0, 4))
        assertEquals("0 anime in visione · 4 anime conclusi", ListControls.summary(0, 0, 4))

        assertEquals("Riprendi la visione", ListControls.sectionTitle(ListControls.TAB_CONTINUE))
        assertEquals("I tuoi anime in corso", ListControls.sectionTitle(ListControls.TAB_WATCHING))
        assertEquals("La prossima maratona", ListControls.sectionTitle(ListControls.TAB_PLAN))
        assertEquals("La collezione completata", ListControls.sectionTitle(ListControls.TAB_COMPLETED))

        assertEquals("In visione", ListControls.statusBadge(ListControls.TAB_WATCHING))
        assertEquals("Da vedere", ListControls.statusBadge(ListControls.TAB_PLAN))
        assertEquals("Concluso", ListControls.statusBadge(ListControls.TAB_COMPLETED))
        assertEquals("", ListControls.statusBadge(ListControls.TAB_CONTINUE))

        assertEquals("1 episodio", ListControls.continueSubheading(1))
        assertEquals("4 episodi", ListControls.continueSubheading(4))
    }

    @Test
    fun listEmptyCopyMatchesDesktop() {
        val cont = ListControls.emptyCopy(ListControls.TAB_CONTINUE)
        assertEquals("La prossima visione ti aspetta", cont.title)
        assertEquals(
            "Quando metti in pausa un episodio, lo ritroverai qui con i tuoi progressi.",
            cont.message,
        )
        assertEquals("Esplora gli anime", cont.cta)

        val plan = ListControls.emptyCopy(ListControls.TAB_PLAN)
        assertEquals("Fai spazio alle nuove storie", plan.title)
        assertEquals("Aggiungi un anime alla lista e lo ritroverai sempre qui.", plan.message)
        assertEquals("Scopri un anime", plan.cta)

        val watching = ListControls.emptyCopy(ListControls.TAB_WATCHING)
        assertEquals("Ancora nessuna maratona attiva", watching.title)
        assertEquals("Aggiungi un anime alla lista e lo ritroverai sempre qui.", watching.message)

        val completed = ListControls.emptyCopy(ListControls.TAB_COMPLETED)
        assertEquals("La tua collezione inizia da qui", completed.title)
        assertEquals("Gli anime che hai finito appariranno qui.", completed.message)
    }
}
