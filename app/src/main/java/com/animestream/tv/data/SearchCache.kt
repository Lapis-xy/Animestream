package com.animestream.tv.data

/**
 * Small in-memory LRU cache for search/browse pages, keyed by filter + query + page.
 * Repeated searches, filter switches and back-navigation within the TTL are served without
 * touching the network (and without consuming the portal rate limit).
 */
class SearchCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be > 0" }
        require(ttlMs > 0L) { "ttlMs must be > 0" }
    }

    private data class Entry(val page: ArchivePage, val storedAtMs: Long)

    // Access-order LinkedHashMap: reads move the entry to the most-recent end.
    private val entries = LinkedHashMap<String, Entry>(maxEntries, 0.75f, true)

    @Synchronized
    fun get(key: String): ArchivePage? {
        val entry = entries[key] ?: return null
        if (nowMs() - entry.storedAtMs > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry.page
    }

    @Synchronized
    fun put(key: String, page: ArchivePage) {
        entries.remove(key)
        entries[key] = Entry(page, nowMs())
        while (entries.size > maxEntries) {
            val oldest = entries.entries.iterator().next()
            entries.remove(oldest.key)
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_TTL_MS = 5L * 60L * 1000L
        const val DEFAULT_MAX_ENTRIES = 16
    }
}
