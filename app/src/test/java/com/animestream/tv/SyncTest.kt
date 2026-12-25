package com.animestream.tv

import com.animestream.tv.data.AuthSession
import com.animestream.tv.data.AuthTokenCodec
import com.animestream.tv.data.CloudSyncBackend
import com.animestream.tv.data.ContinueEntry
import com.animestream.tv.data.DeviceCodeChallenge
import com.animestream.tv.data.DeviceTokenResult
import com.animestream.tv.data.EpisodeIndexEntry
import com.animestream.tv.data.SyncEngine
import com.animestream.tv.data.SyncMergePolicy
import com.animestream.tv.data.SyncOutcome
import com.animestream.tv.data.SyncPayload
import com.animestream.tv.data.SyncPayloadCodec
import com.animestream.tv.data.gzip
import com.animestream.tv.data.toJson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SyncCodecTest {

    private fun entry(id: Long, updatedAt: Long, position: Long = 1_000L) = ContinueEntry(
        animeId = 12,
        slug = "one-piece",
        title = "One Piece",
        posterUrl = "https://img/p.jpg",
        episodeId = id,
        videoId = id * 10,
        episodeNumber = id.toString(),
        language = "ita",
        quality = 1080,
        positionMs = position,
        durationMs = 1_400_000L,
        updatedAt = updatedAt,
    )

    private fun payload() = SyncPayload(
        version = 1,
        continueEntries = listOf(entry(1, 100L), entry(2, 200L, 2_000L)),
        watchedIds = listOf(10L, 11L, 12L),
        episodeIndex = listOf(EpisodeIndexEntry(12, "One Piece", "https://img/p.jpg", 1180, 500L)),
        updatedAtMs = 500L,
    )

    @Test
    fun payloadRoundTripsThroughGzipJson() {
        val original = payload()
        val encoded = SyncPayloadCodec.encode(original)
        assertEquals(0x1f, encoded[0].toInt() and 0xff)
        assertEquals(0x8b, encoded[1].toInt() and 0xff)
        assertEquals(original, SyncPayloadCodec.decode(encoded))
    }

    @Test
    fun gzipKeepsThePayloadSmall() {
        val many = SyncPayload(
            version = 1,
            continueEntries = (1L..30L).map { entry(it, 1_000L + it, 5_000L) },
            watchedIds = (1L..500L).toList(),
            episodeIndex = emptyList(),
            updatedAtMs = 9_000L,
        )
        val raw = many.toJson().toString().toByteArray(Charsets.UTF_8)
        val encoded = SyncPayloadCodec.encode(many)
        assertTrue("atteso ${encoded.size} < ${raw.size / 2}", encoded.size < raw.size / 2)
        assertEquals(many, SyncPayloadCodec.decode(encoded))
    }

    @Test
    fun corruptTruncatedOrFuturePayloadsAreRejected() {
        assertNull(SyncPayloadCodec.decode(byteArrayOf(1, 2, 3)))
        val encoded = SyncPayloadCodec.encode(payload())
        assertNull(SyncPayloadCodec.decode(encoded.copyOf(encoded.size / 2)))
        val future = gzip("""{"version":2,"updatedAtMs":1}""".toByteArray())
        assertNull(SyncPayloadCodec.decode(future))
    }

    @Test
    fun oversizedDecompressedPayloadIsRejected() {
        val huge = ByteArray(4 * 1024 * 1024 + 1024) { ' '.code.toByte() }
        assertNull(SyncPayloadCodec.decode(gzip(huge)))
    }

    @Test
    fun accountTokenRoundTripsAndRejectsInvalidInput() {
        val session = AuthSession("acc-1", "Marco", "secret-token", 123_456L)
        val token = AuthTokenCodec.encode(session)
        assertEquals(session, AuthTokenCodec.decode(token))
        assertEquals(session, AuthTokenCodec.decode("  $token\n"))
        assertNull(AuthTokenCodec.decode("not-a-token"))
        assertNull(AuthTokenCodec.decode(""))
        assertNull(AuthTokenCodec.decode(AuthTokenCodec.encode(session.copy(token = " "))))

        val drive = session.copy(refreshToken = "refresh-1", expiresAtMs = 9_999_999L)
        assertEquals(drive, AuthTokenCodec.decode(AuthTokenCodec.encode(drive)))
    }

    @Test
    fun avatarFieldsRoundTripOnlyWhenPresent() {
        val withAvatar = payload().copy(avatarData = "aGVsbG8=", avatarUpdatedAtMs = 1234L)
        assertEquals(withAvatar, SyncPayloadCodec.decode(SyncPayloadCodec.encode(withAvatar)))
        val without = SyncPayloadCodec.decode(SyncPayloadCodec.encode(payload()))!!
        assertEquals("", without.avatarData)
        assertEquals(0L, without.avatarUpdatedAtMs)
    }
}

class SyncMergePolicyTest {

    private fun entry(
        id: Long,
        updatedAt: Long,
        position: Long = 1_000L,
        duration: Long = 10_000L,
    ) = ContinueEntry(
        animeId = id,
        slug = "s",
        title = "t",
        posterUrl = "p",
        episodeId = id,
        videoId = id,
        episodeNumber = id.toString(),
        language = "ita",
        quality = 720,
        positionMs = position,
        durationMs = duration,
        updatedAt = updatedAt,
    )

    @Test
    fun newestTimestampWinsAndEqualTimestampsPreferTheGreaterAdvance() {
        val older = entry(1, updatedAt = 100L, position = 9_000L)
        val newer = entry(1, updatedAt = 200L, position = 1_000L)
        val merged = SyncMergePolicy.merge(
            SyncPayload(continueEntries = listOf(older), updatedAtMs = 100L),
            SyncPayload(continueEntries = listOf(newer), updatedAtMs = 200L),
        )
        assertEquals(listOf(newer), merged.continueEntries)
        assertEquals(200L, merged.updatedAtMs)

        val short = entry(2, updatedAt = 300L, position = 1_000L)
        val long = entry(2, updatedAt = 300L, position = 5_000L)
        val tie = SyncMergePolicy.merge(
            SyncPayload(continueEntries = listOf(short), updatedAtMs = 300L),
            SyncPayload(continueEntries = listOf(long), updatedAtMs = 300L),
        )
        assertEquals(listOf(long), tie.continueEntries)
    }

    @Test
    fun mergeIsCommutativeIdempotentAndAbsorbing() {
        val a = SyncPayload(
            continueEntries = listOf(entry(1, 100L), entry(2, 300L, position = 2_000L)),
            watchedIds = listOf(9L, 3L, 5L),
            episodeIndex = listOf(
                EpisodeIndexEntry(1, "A", "pa", 100, 10L),
                EpisodeIndexEntry(2, "B", "pb", 50, 20L),
            ),
            updatedAtMs = 300L,
        )
        val b = SyncPayload(
            continueEntries = listOf(entry(2, 300L, position = 4_000L), entry(3, 200L)),
            watchedIds = listOf(5L, 7L),
            episodeIndex = listOf(
                EpisodeIndexEntry(2, "B2", "pb2", 60, 15L),
                EpisodeIndexEntry(3, "C", "pc", 10, 30L),
            ),
            updatedAtMs = 250L,
        )
        val ab = SyncMergePolicy.merge(a, b)
        val ba = SyncMergePolicy.merge(b, a)

        assertEquals(ab, ba)
        assertEquals(ab, SyncMergePolicy.merge(ab, ab))
        assertEquals(ab, SyncMergePolicy.merge(ab, a))
        assertEquals(ab, SyncMergePolicy.merge(a, ab))
        assertEquals(listOf(3L, 5L, 7L, 9L), ab.watchedIds)
        assertEquals(entry(2, 300L, position = 4_000L), ab.continueEntries.first { it.episodeId == 2L })
        assertEquals(60, ab.episodeIndex.first { it.animeId == 2L }.totalEpisodes)
        assertEquals(300L, ab.updatedAtMs)
    }

    @Test
    fun capsKeepThePayloadBounded() {
        val local = SyncPayload(
            continueEntries = (1L..30L).map { entry(it, 100L + it) },
            watchedIds = (1L..2500L).toList(),
            updatedAtMs = 1L,
        )
        val remote = SyncPayload(
            continueEntries = (31L..50L).map { entry(it, 100L + it) },
            watchedIds = (2001L..3500L).toList(),
            updatedAtMs = 1L,
        )
        val merged = SyncMergePolicy.merge(local, remote)
        assertEquals(SyncMergePolicy.MAX_CONTINUE, merged.continueEntries.size)
        assertEquals(50L, merged.continueEntries.first().episodeId)
        assertEquals(11L, merged.continueEntries.last().episodeId)
        assertEquals(SyncMergePolicy.MAX_WATCHED, merged.watchedIds.size)
        assertTrue(merged.watchedIds.contains(3500L))
        assertFalse(merged.watchedIds.contains(1L))
    }

    @Test
    fun duplicateAnimeEntriesCollapseAndAddRemovalTombstones() {
        val newer = entry(101, 500L).copy(animeId = 12)
        val older = entry(102, 400L).copy(animeId = 12)
        val other = entry(103, 300L).copy(animeId = 13)
        val local = SyncPayload(continueEntries = listOf(newer, older, other), updatedAtMs = 600L)
        val remote = SyncPayload()
        val merged = SyncMergePolicy.merge(local, remote)
        assertEquals(listOf(101L, 103L), merged.continueEntries.map { it.episodeId })
        val tomb = merged.removedContinue.single { it.episodeId == 102L }
        assertEquals(601L, tomb.removedAtMs)
        assertEquals(601L, merged.updatedAtMs)
        assertEquals(merged, SyncMergePolicy.merge(remote, local))
    }

    @Test
    fun avatarMergeUsesTimestampThenLexicographicTieBreak() {
        val local = SyncPayload(avatarData = "BBB", avatarUpdatedAtMs = 100L)
        val older = SyncPayload(avatarData = "AAA", avatarUpdatedAtMs = 90L)
        assertEquals(local.avatarData, SyncMergePolicy.merge(local, older).avatarData)
        assertEquals(100L, SyncMergePolicy.merge(older, local).avatarUpdatedAtMs)

        val tieRemote = SyncPayload(avatarData = "CCC", avatarUpdatedAtMs = 100L)
        assertEquals("CCC", SyncMergePolicy.merge(local, tieRemote).avatarData)
        assertEquals("CCC", SyncMergePolicy.merge(tieRemote, local).avatarData)

        val newer = SyncPayload(avatarData = "", avatarUpdatedAtMs = 200L)
        val merged = SyncMergePolicy.merge(local, newer)
        assertEquals("", merged.avatarData)
        assertEquals(200L, merged.avatarUpdatedAtMs)
    }
}

class SyncEngineTest {

    private class FakeBackend(
        var remote: ByteArray? = null,
        var uploadOk: Boolean = true,
        var failDownload: Boolean = false,
    ) : CloudSyncBackend {
        var uploads = 0

        override suspend fun requestDeviceCode(): DeviceCodeChallenge = error("non usato")
        override suspend fun pollDeviceToken(deviceCode: String): DeviceTokenResult = error("non usato")

        override suspend fun downloadSnapshot(token: String): ByteArray? {
            if (failDownload) throw IOException("offline")
            return remote
        }

        override suspend fun uploadSnapshot(token: String, gzipPayload: ByteArray): Boolean {
            uploads++
            if (!uploadOk) return false
            remote = gzipPayload
            return true
        }
    }

    private fun entry(id: Long, updatedAt: Long, position: Long = 1_000L) = ContinueEntry(
        animeId = 1, slug = "s", title = "t", posterUrl = "p", episodeId = id, videoId = id,
        episodeNumber = id.toString(), language = "ita", quality = 720,
        positionMs = position, durationMs = 10_000L, updatedAt = updatedAt,
    )

    private val local = SyncPayload(
        continueEntries = listOf(entry(10, updatedAt = 200L)),
        watchedIds = listOf(1L, 2L),
        episodeIndex = listOf(EpisodeIndexEntry(1, "T", "p", 100, 50L)),
        updatedAtMs = 200L,
    )

    @Test
    fun firstSyncUploadsTheLocalSnapshot() = runBlocking {
        val backend = FakeBackend(remote = null)
        val outcome = SyncEngine.syncOnce(local, "tok", backend) as SyncOutcome.Synced
        assertTrue(outcome.uploaded)
        assertEquals(local, outcome.merged)
        assertEquals(1, backend.uploads)
        assertEquals(local, SyncPayloadCodec.decode(backend.remote!!))
    }

    @Test
    fun remoteSupersetIsAbsorbedWithoutUpload() = runBlocking {
        val remote = SyncPayload(
            continueEntries = listOf(entry(10, updatedAt = 400L, position = 8_000L)),
            watchedIds = listOf(1L, 2L, 3L),
            episodeIndex = listOf(EpisodeIndexEntry(1, "T", "p", 150, 300L)),
            updatedAtMs = 400L,
        )
        val backend = FakeBackend(remote = SyncPayloadCodec.encode(remote))
        val outcome = SyncEngine.syncOnce(local, "tok", backend) as SyncOutcome.Synced
        assertFalse(outcome.uploaded)
        assertEquals(0, backend.uploads)
        assertEquals(remote, outcome.merged)
    }

    @Test
    fun divergentRemoteIsMergedAndUploaded() = runBlocking {
        val remote = SyncPayload(
            continueEntries = listOf(entry(10, updatedAt = 400L, position = 8_000L)),
            watchedIds = listOf(3L),
            episodeIndex = listOf(EpisodeIndexEntry(1, "T", "p", 150, 300L)),
            updatedAtMs = 400L,
        )
        val backend = FakeBackend(remote = SyncPayloadCodec.encode(remote))
        val outcome = SyncEngine.syncOnce(local, "tok", backend) as SyncOutcome.Synced
        assertTrue(outcome.uploaded)
        assertEquals(1, backend.uploads)
        assertEquals(listOf(1L, 2L, 3L), outcome.merged.watchedIds)
        assertEquals(8_000L, outcome.merged.continueEntries.first().positionMs)
        assertEquals(150, outcome.merged.episodeIndex.first().totalEpisodes)
        assertEquals(outcome.merged, SyncPayloadCodec.decode(backend.remote!!))
    }

    @Test
    fun offlineCorruptRemoteAndFailedUploadAreReportedWithoutLosingData() = runBlocking {
        val offline = FakeBackend(failDownload = true)
        assertTrue(SyncEngine.syncOnce(local, "tok", offline) is SyncOutcome.Failed)
        assertEquals(0, offline.uploads)

        val corrupt = FakeBackend(remote = byteArrayOf(9, 8, 7))
        assertTrue(SyncEngine.syncOnce(local, "tok", corrupt) is SyncOutcome.Failed)
        assertEquals(0, corrupt.uploads)

        val uploadFails = FakeBackend(remote = null, uploadOk = false)
        assertTrue(SyncEngine.syncOnce(local, "tok", uploadFails) is SyncOutcome.Failed)
        assertEquals(1, uploadFails.uploads)
    }
}
