package com.animestream.tv.ui

/** Empty-state copy for a List tab, matching desktop `list.js`. */
data class ListEmptyCopy(
    val mark: String,
    val title: String,
    val message: String,
    val cta: String,
)

/**
 * Pure "La mia lista" rules matching desktop 1.9.0: zero-padded stat counts, header
 * summary, section titles, status badge labels, continue subheading and empty states.
 */
object ListControls {
    const val TAB_CONTINUE = "continue"
    const val TAB_WATCHING = "watching"
    const val TAB_PLAN = "plan"
    const val TAB_COMPLETED = "completed"

    fun count(value: Int): String = value.coerceAtLeast(0).toString().padStart(2, '0')

    fun summary(continueCount: Int, watchingCount: Int, completedCount: Int): String {
        if (continueCount > 0) {
            val episodes = if (continueCount == 1) {
                "1 episodio da riprendere"
            } else {
                "$continueCount episodi da riprendere"
            }
            return "$episodes · $watchingCount anime in visione"
        }
        return "$watchingCount anime in visione · $completedCount anime conclusi"
    }

    fun sectionTitle(tab: String): String = when (tab) {
        TAB_WATCHING -> "I tuoi anime in corso"
        TAB_PLAN -> "La prossima maratona"
        TAB_COMPLETED -> "La collezione completata"
        else -> "Riprendi la visione"
    }

    fun statusBadge(tab: String): String = when (tab) {
        TAB_WATCHING -> "In visione"
        TAB_PLAN -> "Da vedere"
        TAB_COMPLETED -> "Concluso"
        else -> ""
    }

    fun continueSubheading(count: Int): String =
        if (count == 1) "1 episodio" else "$count episodi"

    fun emptyCopy(tab: String): ListEmptyCopy = when (tab) {
        TAB_CONTINUE -> ListEmptyCopy(
            mark = "◷",
            title = "La prossima visione ti aspetta",
            message = "Quando metti in pausa un episodio, lo ritroverai qui con i tuoi progressi.",
            cta = "Esplora gli anime",
        )
        TAB_PLAN -> ListEmptyCopy(
            mark = "🔖",
            title = "Fai spazio alle nuove storie",
            message = "Aggiungi un anime alla lista e lo ritroverai sempre qui.",
            cta = "Scopri un anime",
        )
        TAB_WATCHING -> ListEmptyCopy(
            mark = "🔖",
            title = "Ancora nessuna maratona attiva",
            message = "Aggiungi un anime alla lista e lo ritroverai sempre qui.",
            cta = "Scopri un anime",
        )
        else -> ListEmptyCopy(
            mark = "🏆",
            title = "La tua collezione inizia da qui",
            message = "Gli anime che hai finito appariranno qui.",
            cta = "Scopri un anime",
        )
    }
}
