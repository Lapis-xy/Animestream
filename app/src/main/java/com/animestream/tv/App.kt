package com.animestream.tv

import android.app.Application
import com.animestream.tv.data.ArchiveCache
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.GoogleDriveSyncBackend
import com.animestream.tv.data.HttpCloudSyncBackend
import com.animestream.tv.data.LegacyTls
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.TrailerCache
import com.animestream.tv.data.WatchStore
import com.animestream.tv.util.ImageLoader

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Only cheap registrations happen on the main thread. Parsing the bundled roots and
        // installing Conscrypt is moved to a background thread (or the first IO call).
        LegacyTls.install(this)
        WatchStore.init(this)
        ArchiveCache.init(this)
        EpisodeCache.init(this)
        TrailerCache.init(this)
        ImageLoader.init(this)
        AuthRepository.init(this)
        val syncUrl = BuildConfig.SYNC_BASE_URL
        val driveId = BuildConfig.GOOGLE_DRIVE_CLIENT_ID
        val driveSecret = BuildConfig.GOOGLE_DRIVE_CLIENT_SECRET
        val backend = when {
            syncUrl.isNotBlank() -> HttpCloudSyncBackend(syncUrl)
            driveId.isNotBlank() && driveSecret.isNotBlank() -> GoogleDriveSyncBackend(driveId, driveSecret)
            else -> null
        }
        SyncManager.init(this, backend)
        Thread({ runCatching { LegacyTls.warmUp() } }, "animestream-tls-warmup").apply {
            isDaemon = true
            start()
        }
        SyncManager.requestSync()
    }
}
