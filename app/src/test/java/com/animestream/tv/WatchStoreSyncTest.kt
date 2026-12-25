package com.animestream.tv

import android.app.Application
import com.animestream.tv.data.AnimeRecord
import com.animestream.tv.data.AuthRepository
import com.animestream.tv.data.AuthSession
import com.animestream.tv.data.AuthTokenCodec
import com.animestream.tv.data.CloudSyncBackend
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.DeviceCodeChallenge
import com.animestream.tv.data.DeviceTokenResult
import com.animestream.tv.data.EpisodeCache
import com.animestream.tv.data.EpisodeCacheStore
import com.animestream.tv.data.EpisodeIndexEntry
import com.animestream.tv.data.ListStatus
import com.animestream.tv.data.RemovedContinueEntry
import com.animestream.tv.data.SyncManager
import com.animestream.tv.data.SyncOutcome
import com.animestream.tv.data.SyncPayload
import com.animestream.tv.data.SyncPayloadCodec
import com.animestream.tv.data.WatchStore
import com.animestream.tv.util.AvatarStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

// Plain Application instead of the manifest's App: App.onCreate() fires a fire-and-forget
// requestSync() that would race with the state reset in @Before and leak across tests.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WatchStoreSyncTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var backend: InMemoryBackend

    private class InMemoryBackend(var remote: ByteArray? = null) : CloudSyncBackend {
        var uploads = 0
        var failDownload = false
        var onUpload: (() -> Unit)? = null
        var refreshTo: AuthSession? = null
        var lastToken: String? = null

        override suspend fun requestDeviceCode(): DeviceCodeChallenge = error("non usato")
        override suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult = error("non usato")

        override suspend fun downloadSnapshot(token: String): ByteArray? {
            lastToken = token
            if (failDownload) throw IOException("offline")
            return remote
        }

        override suspend fun refreshSession(session: AuthSession): AuthSession? = refreshTo

        override suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean {
            uploads++
            remote = gzipPayload
            onUpload?.invoke()
            return true
        }
    }

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        WatchStore.resetForTests()
        AuthRepository.resetForTests()
        SyncManager.resetForTests()
        EpisodeCache.resetForTests()
        WatchStore.init(app)
        AuthRepository.init(app)
        SyncManager.init(app)
        WatchStore.clearAll()
        SyncManager.clearDirty()
        EpisodeCache.initForTests(EpisodeCacheStore(File(temp.root, "episode-cache")))
        backend = InMemoryBackend()
        SyncManager.setBackend(backend)
    }

    private fun entry(episodeId: Long, updatedAt: Long, position: Long = 1_000L, animeId: Long = 12) = ContinueEntry(
        animeId = animeId,
        slug = "one-piece",
        title = "One Piece",
        posterUrl = "p",
        episodeId = episodeId,
        videoId = episodeId * 10,
        episodeNumber = episodeId.toString(),
        language = "ita",
        quality = 1080,
        positionMs = position,
        durationMs = 1_400_000L,
        updatedAt = updatedAt,
    )

    @Test
    fun localChangesRaiseDirtyFlagAndTimestamp() {
        SyncManager.clearDirty()
        assertFalse(SyncManager.isDirty())
        val before = WatchStore.updatedAt()
        WatchStore.saveProgress(entry(101, updatedAt = 500L))
        assertTrue(SyncManager.isDirty())
        assertTrue(WatchStore.updatedAt() >= before)
        assertEquals(listOf(101L), WatchStore.continueEntries().map { it.episodeId })
        assertEquals(setOf(101L), WatchStore.continueEpisodeIds())

        WatchStore.markCompleted(101L)
        assertTrue(WatchStore.isWatched(101L))
        assertTrue(WatchStore.continueEntries().isEmpty())
        assertTrue(WatchStore.watchedEpisodeIdSet().contains(101L))
        assertTrue(WatchStore.watchedIds().contains(101L))

        SyncManager.clearDirty()
        assertFalse(SyncManager.isDirty())
        WatchStore.removeContinue(999L) // nothing removed -> nothing changed
        assertFalse(SyncManager.isDirty())
    }

    @Test
    fun applyMergedWritesRemoteStateAndTimestamp() {
        val merged = SyncPayload(
            continueEntries = listOf(entry(7, updatedAt = 900L, position = 4_000L)),
            watchedIds = listOf(5L, 3L, 5L, 0L),
            episodeIndex = emptyList(),
            updatedAtMs = 5_000L,
        )
        WatchStore.applyMerged(merged)
        assertEquals(listOf(7L), WatchStore.continueEntries().map { it.episodeId })
        assertEquals(listOf(3L, 5L), WatchStore.watchedIds())
        assertEquals(5_000L, WatchStore.updatedAt())
        assertFalse(SyncManager.isDirty())
    }

    @Test
    fun syncMergesLocalAndRemoteClearsDirtyAndSkipsSecondUpload() = runBlocking {
        val remote = SyncPayload(
            continueEntries = listOf(entry(101, updatedAt = 800L, position = 9_000L)),
            watchedIds = listOf(2L, 3L),
            episodeIndex = listOf(EpisodeIndexEntry(12, "One Piece", "p", 1180, 700L)),
            updatedAtMs = 800L,
        )
        backend.remote = SyncPayloadCodec.encode(remote)

        WatchStore.markCompleted(55L)
        WatchStore.saveProgress(entry(202, updatedAt = 300L, position = 1_500L, animeId = 13))
        assertTrue(SyncManager.isDirty())

        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        val outcome = SyncManager.syncNow()
        assertTrue(outcome is SyncOutcome.Synced)
        assertTrue((outcome as SyncOutcome.Synced).uploaded)
        assertFalse(SyncManager.isDirty())
        assertTrue(SyncManager.lastSyncAt() > 0L)
        assertEquals(1, backend.uploads)

        // Local state is the deterministic merge: newest continue entry for ep 101, union watched.
        val localCont = WatchStore.continueEntries()
        assertEquals(9_000L, localCont.first { it.episodeId == 101L }.positionMs)
        assertTrue(localCont.any { it.episodeId == 202L })
        assertEquals(listOf(2L, 3L, 55L), WatchStore.watchedIds())

        // Remote copy is the uploaded merged payload.
        val uploaded = SyncPayloadCodec.decode(backend.remote!!)!!
        assertEquals(localCont, uploaded.continueEntries)
        assertEquals(listOf(2L, 3L, 55L), uploaded.watchedIds)
        assertEquals(1180, uploaded.episodeIndex.first { it.animeId == 12L }.totalEpisodes)
        assertEquals("One Piece", uploaded.episodeIndex.first { it.animeId == 12L }.title)

        // Nothing changed since: the second sync is a no-op on the wire.
        val second = SyncManager.syncNow()
        assertTrue(second is SyncOutcome.Synced)
        assertFalse((second as SyncOutcome.Synced).uploaded)
        assertEquals(1, backend.uploads)
    }

    @Test
    fun localChangeDuringSyncIsFoldedAndPushedByTheSecondPass() = runBlocking {
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        var fired = false
        backend.onUpload = {
            // Simulates playback saving progress while the upload was in flight.
            if (!fired) {
                fired = true
                WatchStore.saveProgress(entry(404, updatedAt = 50L, position = 7_000L))
            }
        }
        val outcome = SyncManager.syncNow()
        assertTrue(outcome is SyncOutcome.Synced)
        assertFalse(SyncManager.isDirty())
        assertEquals(2, backend.uploads)
        assertTrue(WatchStore.continueEntries().any { it.episodeId == 404L })
        val uploaded = SyncPayloadCodec.decode(backend.remote!!)!!
        assertTrue(uploaded.continueEntries.any { it.episodeId == 404L })
    }

    @Test
    fun offlineSyncKeepsLocalStateAndDirtyFlag() = runBlocking {
        backend.failDownload = true
        WatchStore.saveProgress(entry(303, updatedAt = 100L))
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        val outcome = SyncManager.syncNow()
        assertTrue(outcome is SyncOutcome.Failed)
        assertTrue(SyncManager.isDirty())
        assertEquals(listOf(303L), WatchStore.continueEntries().map { it.episodeId })
        assertEquals(0, backend.uploads)
    }

    @Test
    fun syncWithoutSessionOrBackendIsReportedAsOffline() = runBlocking {
        assertTrue(SyncManager.syncNow() is SyncOutcome.NotLoggedIn)
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        SyncManager.setBackend(null)
        assertTrue(SyncManager.syncNow() is SyncOutcome.NotConfigured)
    }

    @Test
    fun expiredGoogleSessionIsRefreshedBeforeSyncing() = runBlocking {
        val expired = AuthSession(
            accountId = "acc",
            displayName = "Marco",
            token = "old-token",
            linkedAtMs = 1L,
            refreshToken = "rt-1",
            expiresAtMs = 500L,
        )
        AuthRepository.saveSession(expired)
        backend.refreshTo = expired.copy(
            token = "new-token",
            expiresAtMs = System.currentTimeMillis() + 3_600_000L,
        )
        val outcome = SyncManager.syncNow()
        assertTrue(outcome is SyncOutcome.Synced)
        assertEquals("new-token", backend.lastToken)
        assertEquals("new-token", AuthRepository.session()!!.token)
        assertEquals("rt-1", AuthRepository.session()!!.refreshToken)
    }

    @Test
    fun saveProgressCollapsesSameAnimeAddsTombstonesAndBlocksStaleResurrection() {
        SyncManager.clearDirty()
        WatchStore.saveProgress(entry(101, updatedAt = 500L, animeId = 13))
        WatchStore.saveProgress(entry(202, updatedAt = 300L, position = 1_500L, animeId = 13))
        assertEquals(listOf(202L), WatchStore.continueEntries().map { it.episodeId })
        val replaced = WatchStore.removedContinueEntries().first { it.episodeId == 101L }
        assertTrue(replaced.removedAtMs > 501L)
        assertEquals(ListStatus.WATCHING, WatchStore.savedStatusOf(13L))
        assertTrue(SyncManager.isDirty())

        // Completing the episode leaves a removal tombstone newer than the old save.
        WatchStore.markCompleted(202L)
        assertTrue(WatchStore.continueEntries().isEmpty())
        val completed = WatchStore.removedContinueEntries().first { it.episodeId == 202L }
        assertTrue(completed.removedAtMs > 300L)
        assertTrue(WatchStore.isWatched(202L))

        // A stale save cannot resurrect it, and invalid ids are ignored.
        WatchStore.saveProgress(entry(202, updatedAt = 1L))
        WatchStore.saveProgress(entry(0L, updatedAt = 9_000L))
        assertTrue(WatchStore.continueEntries().isEmpty())
        assertEquals(listOf(202L), WatchStore.watchedIds())
    }

    @Test
    fun setAnimeStatusValidatesStatusAndIgnoresInvalidId() {
        WatchStore.setAnimeStatus(record(77L), "watching", nowMs = 100L)
        assertEquals(ListStatus.WATCHING, WatchStore.savedStatusOf(77L))
        WatchStore.setAnimeStatus(record(77L), "not-a-status", nowMs = 200L)
        assertEquals(ListStatus.REMOVED, WatchStore.savedAnimeEntries(includeRemoved = true).first().status)
        assertNull(WatchStore.savedStatusOf(77L))
        WatchStore.setAnimeStatus(record(0L), "watching", nowMs = 300L)
        assertEquals(1, WatchStore.savedAnimeEntries(includeRemoved = true).size)
    }

    @Test
    fun applyMergedCollapsesDuplicateAnimesAndWritesRemovalTombstones() {
        val payload = SyncPayload(
            continueEntries = listOf(
                entry(901, updatedAt = 500L, animeId = 21),
                entry(902, updatedAt = 400L, animeId = 21),
                entry(903, updatedAt = 300L, animeId = 22),
            ),
            removedContinue = listOf(RemovedContinueEntry(904L, 1L)),
            updatedAtMs = 100L,
        )
        WatchStore.applyMerged(payload)
        assertEquals(listOf(901L, 903L), WatchStore.continueEntries().map { it.episodeId })
        val tomb = WatchStore.removedContinueEntries().first { it.episodeId == 902L }
        assertTrue(tomb.removedAtMs > 500L)
        assertTrue(WatchStore.removedContinueEntries().any { it.episodeId == 904L })
        assertTrue(WatchStore.updatedAt() >= tomb.removedAtMs)
    }

    @Test
    fun playerPreferenceDefaultsAndTimingValidation() {
        assertFalse(WatchStore.volumeBoostEnabled())
        assertFalse(WatchStore.autoPlayNext())
        assertEquals(WatchStore.AUTO_NEXT_ENDING_END, WatchStore.autoNextTiming())
        WatchStore.setAutoNextTiming("garbage")
        assertEquals(WatchStore.AUTO_NEXT_ENDING_END, WatchStore.autoNextTiming())
        WatchStore.setAutoNextTiming(WatchStore.AUTO_NEXT_ENDING_START)
        assertEquals(WatchStore.AUTO_NEXT_ENDING_START, WatchStore.autoNextTiming())
        WatchStore.setVolumeBoostEnabled(true)
        WatchStore.setAutoPlayNext(true)
        assertTrue(WatchStore.volumeBoostEnabled())
        assertTrue(WatchStore.autoPlayNext())
    }

    @Test
    fun localAvatarChangeIsTimestampedAndUploaded() = runBlocking {
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        assertTrue(AvatarStore.applySyncedSnapshot(app, TINY_PNG_BASE64, 100L))
        SyncManager.markAvatarChanged()
        val first = SyncManager.avatarUpdatedAtMs()
        assertTrue(first > 100L)
        assertTrue(SyncManager.isDirty())
        SyncManager.markAvatarChanged()
        val second = SyncManager.avatarUpdatedAtMs()
        assertTrue(second > first)

        val outcome = SyncManager.syncNow()
        assertTrue(outcome is SyncOutcome.Synced)
        assertFalse(SyncManager.isDirty())
        val uploaded = SyncPayloadCodec.decode(backend.remote!!)!!
        assertEquals(second, uploaded.avatarUpdatedAtMs)
        assertTrue(uploaded.avatarData.isNotEmpty())
        assertEquals(second, SyncManager.avatarUpdatedAtMs())
    }

    @Test
    fun newerRemoteEmptyAvatarRemovesLocalImage() = runBlocking {
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        assertTrue(AvatarStore.applySyncedSnapshot(app, TINY_PNG_BASE64, 100L))
        SyncManager.markAvatarChanged()
        val localAt = SyncManager.avatarUpdatedAtMs()
        val remoteAt = localAt + 50L
        backend.remote = SyncPayloadCodec.encode(
            SyncPayload(avatarData = "", avatarUpdatedAtMs = remoteAt, updatedAtMs = remoteAt)
        )
        assertTrue(SyncManager.syncNow() is SyncOutcome.Synced)
        assertFalse(AvatarStore.hasCustomAvatar(app))
        assertEquals(remoteAt, SyncManager.avatarUpdatedAtMs())
    }

    @Test
    fun invalidSyncedAvatarFailsSyncAndKeepsLocalState() = runBlocking {
        AuthRepository.saveSession(AuthSession("acc", "Marco", "tok", 1L))
        backend.remote = SyncPayloadCodec.encode(
            SyncPayload(avatarData = "not-valid-base64!", avatarUpdatedAtMs = 999L, updatedAtMs = 999L)
        )
        val error = try {
            SyncManager.syncNow()
            null
        } catch (e: Exception) {
            e
        }
        assertTrue(error is IllegalStateException)
        assertEquals("Immagine profilo sincronizzata non valida", error!!.message)
        assertFalse(AvatarStore.hasCustomAvatar(app))
    }

    private fun record(id: Long) = AnimeRecord(
        id = id, slug = "s-$id", title = "Anime $id", type = "tv", year = "2020", score = "8",
        plot = "", genres = emptyList(), studios = emptyList(), posterUrl = "p",
        bannerUrl = "b", posterColor = "", languages = listOf("ita"), statuses = emptyList(),
        episodeCount = 12, anilistId = null, malId = null,
    )

    private companion object {
        // 1x1 PNG decoded and re-encoded as JPEG by AvatarStore.
        const val TINY_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AuthRepositoryTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        AuthRepository.resetForTests()
        AuthRepository.init(app)
        AuthRepository.logout()
    }

    @Test
    fun exportedTokenCanBeImportedOnAnotherDevice() {
        val session = AuthSession("acc-1", "Marco", "bearer-123", 1_700_000_000_000L)
        AuthRepository.saveSession(session)
        val token = AuthRepository.exportToken()
        assertEquals(session, AuthTokenCodec.decode(token!!))

        AuthRepository.logout()
        assertNull(AuthRepository.session())
        assertTrue(AuthRepository.importToken(token))
        assertEquals(session, AuthRepository.session())
        assertFalse(AuthRepository.importToken("garbage"))
        assertFalse(AuthRepository.importToken(""))
    }

    @Test
    fun deviceLoginStoresTheSessionOnlyWhenAuthorized() = runBlocking {
        val authorizedSession = AuthSession("acc-2", "TV", "tok-2", 42L)
        var nextResult: DeviceTokenResult = DeviceTokenResult.Pending()
        val backend = object : CloudSyncBackend {
            override suspend fun requestDeviceCode() = DeviceCodeChallenge("dev", "USER", "https://x/device", 300, 3)
            override suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult = nextResult
            override suspend fun downloadSnapshot(token: String): ByteArray? = null
            override suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean = true
        }
        val challenge = AuthRepository.beginDeviceLogin(backend)
        assertEquals("USER", challenge.userCode)
        assertTrue(AuthRepository.pollDeviceLogin(backend, challenge) is DeviceTokenResult.Pending)
        assertNull(AuthRepository.session())

        nextResult = DeviceTokenResult.Authorized(authorizedSession)
        assertTrue(AuthRepository.pollDeviceLogin(backend, challenge) is DeviceTokenResult.Authorized)
        assertEquals(authorizedSession, AuthRepository.session())

        AuthRepository.logout()
        assertNull(AuthRepository.session())
    }
}
