package com.animestream.tv.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.animestream.tv.util.AvatarStore

/**
 * Account sync orchestrator. Offline-first: if the user is not logged in, the build has no
 * sync backend configured, or the network is down, everything keeps working locally and
 * the dirty flag stays set until a later sync succeeds.
 *
 * Changes made locally while a sync is in flight are folded into the merged payload and
 * pushed by a bounded second pass, so watch progress is never overwritten by a stale
 * snapshot.
 */
object SyncManager {

    private const val PREFS = "anime_stream_sync"
    private const val KEY_DIRTY = "dirty_v1"
    private const val KEY_LAST_SYNC = "last_sync_v1"
    private const val KEY_AVATAR_UPDATED_AT = "avatar_updated_at_v1"
    private const val MAX_PASSES = 2

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null

    @Volatile
    private var avatarUpdatedAtMs: Long = 0L

    @Volatile
    private var backend: CloudSyncBackend? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    @Volatile
    private var requestInFlight = false

    @Volatile
    private var dirtyGeneration = 0L

    fun init(context: Context, cloudBackend: CloudSyncBackend? = null) {
        val app = context.applicationContext
        appContext = app
        if (prefs == null) {
            val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            var ts = p.getLong(KEY_AVATAR_UPDATED_AT, 0L)
            if (ts <= 0L) ts = AvatarStore.lastModifiedAtMs(app)
            avatarUpdatedAtMs = ts.coerceAtLeast(0L)
        }
        if (cloudBackend != null) backend = cloudBackend
    }

    fun setBackend(cloudBackend: CloudSyncBackend?) {
        backend = cloudBackend
    }

    fun backend(): CloudSyncBackend? = backend

    val isConfigured: Boolean get() = backend != null

    fun markDirty() {
        dirtyGeneration++
        prefs?.edit()?.putBoolean(KEY_DIRTY, true)?.apply()
    }

    /** Records a local avatar change with a strictly newer timestamp than any previous one. */
    @Synchronized
    fun markAvatarChanged() {
        avatarUpdatedAtMs = maxOf(System.currentTimeMillis(), avatarUpdatedAtMs + 1L)
        prefs?.edit()?.putLong(KEY_AVATAR_UPDATED_AT, avatarUpdatedAtMs)?.apply()
        markDirty()
    }

    fun avatarUpdatedAtMs(): Long = avatarUpdatedAtMs

    fun isDirty(): Boolean = prefs?.getBoolean(KEY_DIRTY, false) ?: false

    fun clearDirty() {
        prefs?.edit()?.putBoolean(KEY_DIRTY, false)?.apply()
    }

    fun lastSyncAt(): Long = prefs?.getLong(KEY_LAST_SYNC, 0L) ?: 0L

    /** Fire-and-forget sync on an application-level scope (never holds an Activity/Context). */
    fun requestSync() {
        if (requestInFlight) return
        if (AuthRepository.session() == null || backend == null) return
        requestInFlight = true
        scope.launch {
            var retry = false
            try {
                val outcome = syncNow()
                retry = outcome is SyncOutcome.Synced && isDirty()
            } finally {
                requestInFlight = false
                if (retry) requestSync()
            }
        }
    }

    suspend fun syncNow(): SyncOutcome = mutex.withLock {
        val stored = AuthRepository.session() ?: return@withLock SyncOutcome.NotLoggedIn
        val cloud = backend ?: return@withLock SyncOutcome.NotConfigured
        // Refresh the OAuth token first when needed (Google Drive access tokens last ~1 hour).
        var session = AuthRepository.ensureFreshSession(cloud) ?: stored
        var retriedAfter401 = false
        var lastOutcome: SyncOutcome = SyncOutcome.Failed("Sincronizzazione non riuscita")
        var pass = 0
        while (pass < MAX_PASSES) {
            pass++
            val local = buildLocalPayload()
            val generation = dirtyGeneration
            var outcome = SyncEngine.syncOnce(local, session.token, cloud)
            if (
                outcome is SyncOutcome.Failed &&
                outcome.message == GoogleDriveSyncBackend.AUTH_EXPIRED_MESSAGE &&
                !retriedAfter401 &&
                session.refreshToken.isNotBlank()
            ) {
                retriedAfter401 = true
                val refreshed = try {
                    cloud.refreshSession(session)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (refreshed != null) {
                    AuthRepository.saveSession(refreshed)
                    session = refreshed
                    outcome = SyncEngine.syncOnce(local, session.token, cloud)
                }
            }
            if (outcome !is SyncOutcome.Synced) return@withLock outcome

            // Fold any local change that happened during the network round trip.
            val latest = buildLocalPayload()
            val merged = if (latest != local) SyncMergePolicy.merge(latest, outcome.merged) else outcome.merged
            if (merged.avatarUpdatedAtMs > 0L) {
                val context = appContext
                    ?: throw IllegalStateException("Immagine profilo sincronizzata non valida")
                if (!AvatarStore.applySyncedSnapshot(context, merged.avatarData, merged.avatarUpdatedAtMs)) {
                    throw IllegalStateException("Immagine profilo sincronizzata non valida")
                }
            }
            avatarUpdatedAtMs = merged.avatarUpdatedAtMs
            prefs?.edit()?.putLong(KEY_AVATAR_UPDATED_AT, avatarUpdatedAtMs)?.apply()
            WatchStore.applyMerged(merged)
            EpisodeCache.mergeIndex(merged.episodeIndex)
            if (merged.nickname.isNotBlank() && merged.nicknameUpdatedAtMs > session.nicknameUpdatedAtMs) {
                val updatedSession = session.copy(
                    nickname = merged.nickname,
                    nicknameUpdatedAtMs = merged.nicknameUpdatedAtMs,
                )
                AuthRepository.saveSession(updatedSession)
                session = updatedSession
            }
            prefs?.edit()?.putLong(KEY_LAST_SYNC, System.currentTimeMillis())?.apply()

            val clean = dirtyGeneration == generation && latest == local
            if (clean) {
                prefs?.edit()?.putBoolean(KEY_DIRTY, false)?.apply()
                return@withLock outcome
            }
            // Local change arrived mid-sync: keep the flag set and push it in the next pass.
            prefs?.edit()?.putBoolean(KEY_DIRTY, true)?.apply()
            lastOutcome = outcome.copy(merged = merged)
        }
        lastOutcome
    }

    private fun buildLocalPayload(): SyncPayload {
        val entries = WatchStore.continueEntries()
        val removed = WatchStore.removedContinueEntries()
        val watched = WatchStore.watchedIds().sorted()
        val index = EpisodeCache.indexEntries(SyncMergePolicy.MAX_EPISODE_INDEX)
        val saved = WatchStore.savedAnimeEntries(includeRemoved = true)
        val session = AuthRepository.session()
        val updatedAt = maxOf(
            WatchStore.updatedAt(),
            entries.maxOfOrNull { it.updatedAt } ?: 0L,
            removed.maxOfOrNull { it.removedAtMs } ?: 0L,
            index.maxOfOrNull { it.updatedAtMs } ?: 0L,
            saved.maxOfOrNull { it.updatedAtMs } ?: 0L,
            session?.nicknameUpdatedAtMs ?: 0L,
            avatarUpdatedAtMs,
        )
        val avatarData = appContext?.let { AvatarStore.loadBase64(it) }.orEmpty()
        return SyncPayload(
            version = SyncPayloadCodec.CURRENT_VERSION,
            continueEntries = entries,
            watchedIds = watched,
            episodeIndex = index,
            updatedAtMs = updatedAt,
            nickname = session?.nickname.orEmpty(),
            nicknameUpdatedAtMs = session?.nicknameUpdatedAtMs ?: 0L,
            savedAnime = saved,
            removedContinue = removed,
            avatarData = avatarData,
            avatarUpdatedAtMs = avatarUpdatedAtMs,
        )
    }

    @VisibleForTesting
    fun resetForTests() {
        prefs = null
        appContext = null
        avatarUpdatedAtMs = 0L
        backend = null
        requestInFlight = false
        dirtyGeneration = 0L
    }
}
