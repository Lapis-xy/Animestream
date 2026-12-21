package com.animestream.tv

import android.app.Application
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.HttpCloudSyncBackend
import com.animestream.tv.data.LegacyTls
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.WatchStore
import com.animestream.tv.util.ImageLoader

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Legacy TLS must be ready before the first OkHttp client (API, images, player) is built.
        LegacyTls.init(this)
        WatchStore.init(this)
        EpisodeCache.init(this)
        ImageLoader.init(this)
        AuthRepository.init(this)
        val syncUrl = BuildConfig.SYNC_BASE_URL
        SyncManager.init(this, if (syncUrl.isNotBlank()) HttpCloudSyncBackend(syncUrl) else null)
        SyncManager.requestSync()
    }
}
