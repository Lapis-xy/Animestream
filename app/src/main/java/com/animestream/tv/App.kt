package com.animestream.tv

import android.app.Application
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.GoogleDriveSyncBackend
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
        val driveId = BuildConfig.GOOGLE_DRIVE_CLIENT_ID
        val driveSecret = BuildConfig.GOOGLE_DRIVE_CLIENT_SECRET
        val backend = when {
            syncUrl.isNotBlank() -> HttpCloudSyncBackend(syncUrl)
            driveId.isNotBlank() && driveSecret.isNotBlank() -> GoogleDriveSyncBackend(driveId, driveSecret)
            else -> null
        }
        SyncManager.init(this, backend)
        SyncManager.requestSync()
    }
}
