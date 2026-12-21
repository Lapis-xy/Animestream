package com.animestream.tv.data

/** Scroll-triggered pagination rule shared by the search grid and the episode grid. */
object PagingPolicy {
    const val DEFAULT_PREFETCH_DISTANCE = 6

    fun shouldLoadMore(
        lastVisibleItem: Int,
        itemCount: Int,
        loading: Boolean,
        hasMore: Boolean,
        prefetchDistance: Int = DEFAULT_PREFETCH_DISTANCE,
    ): Boolean {
        if (loading || !hasMore) return false
        if (itemCount <= 0 || lastVisibleItem < 0) return false
        return lastVisibleItem >= itemCount - prefetchDistance.coerceAtLeast(1)
    }
}
