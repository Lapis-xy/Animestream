package com.animestream.tv

import com.animestream.tv.data.AuthSession
import com.animestream.tv.data.DeviceTokenResult
import com.animestream.tv.data.GoogleDriveSyncBackend
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleDriveSyncBackendTest {

    private fun backendFor(server: MockWebServer, now: Long = 1_000_000L) = GoogleDriveSyncBackend(
        clientId = "cid",
        clientSecret = "csecret",
        deviceCodeUrl = server.url("/device/code").toString(),
        tokenUrl = server.url("/token").toString(),
        driveApi = server.url("/drive/v3").toString().trimEnd('/'),
        uploadApi = server.url("/upload/drive/v3").toString().trimEnd('/'),
        clock = { now },
    )

    @Test
    fun deviceFlowHandlesPendingAuthorizationThenRefresh(): Unit = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val now = 1_000_000L
            val backend = backendFor(server, now)
            server.enqueue(
                MockResponse().setBody(
                    """{"device_code":"dev-1","user_code":"ABCD-EFGH","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""
                )
            )
            val challenge = backend.requestDeviceCode()
            assertEquals("dev-1", challenge.deviceCode)
            assertEquals("ABCD-EFGH", challenge.userCode)
            assertEquals("https://www.google.com/device", challenge.verificationUrl)
            assertEquals(1800, challenge.expiresInSec)
            assertEquals(5, challenge.intervalSec)
            val codeRequest = server.takeRequest()
            assertEquals("POST", codeRequest.method)
            assertEquals("/device/code", codeRequest.path)
            val codeBody = codeRequest.body.readUtf8()
            assertTrue(codeBody.contains("client_id=cid"))
            assertTrue(codeBody.contains("scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fdrive.file"))

            server.enqueue(MockResponse().setResponseCode(428).setBody("""{"error":"authorization_pending"}"""))
            assertEquals(DeviceTokenResult.Pending(), backend.pollDeviceToken("dev-1"))
            val poll1 = server.takeRequest()
            assertEquals("/token", poll1.path)
            val pollBody = poll1.body.readUtf8()
            assertTrue(pollBody.contains("client_secret=csecret"))
            assertTrue(pollBody.contains("device_code=dev-1"))
            assertTrue(pollBody.contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))

            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"authorization_pending"}"""))
            assertEquals(DeviceTokenResult.Pending(), backend.pollDeviceToken("dev-1"))
            server.takeRequest()

            server.enqueue(
                MockResponse().setBody("""{"access_token":"at-1","refresh_token":"rt-1","expires_in":3600,"token_type":"Bearer"}""")
            )
            server.enqueue(
                MockResponse().setBody("""{"user":{"displayName":"Mario Rossi","emailAddress":"mario@example.com","permissionId":"perm-9"}}""")
            )
            val authorized = backend.pollDeviceToken("dev-1") as DeviceTokenResult.Authorized
            assertEquals("perm-9", authorized.session.accountId)
            assertEquals("Mario Rossi", authorized.session.displayName)
            assertEquals("at-1", authorized.session.token)
            assertEquals("rt-1", authorized.session.refreshToken)
            assertEquals(now, authorized.session.linkedAtMs)
            assertEquals(now + 3_600_000L, authorized.session.expiresAtMs)
            server.takeRequest() // token
            val about = server.takeRequest()
            assertEquals("GET", about.method)
            assertTrue(about.path!!.startsWith("/drive/v3/about"))
            assertEquals("Bearer at-1", about.getHeader("Authorization"))

            server.enqueue(MockResponse().setBody("""{"access_token":"at-2","expires_in":1800,"refresh_token":"rt-2"}"""))
            val refreshed = backend.refreshSession(authorized.session)
            assertNotNull(refreshed)
            assertEquals("at-2", refreshed!!.token)
            assertEquals("rt-2", refreshed.refreshToken)
            assertEquals("perm-9", refreshed.accountId)
            assertEquals("Mario Rossi", refreshed.displayName)
            assertEquals(now + 1_800_000L, refreshed.expiresAtMs)
            val refreshRequest = server.takeRequest()
            assertEquals("/token", refreshRequest.path)
            val refreshBody = refreshRequest.body.readUtf8()
            assertTrue(refreshBody.contains("grant_type=refresh_token"))
            assertTrue(refreshBody.contains("refresh_token=rt-1"))
            assertTrue(refreshBody.contains("client_id=cid"))
            assertTrue(refreshBody.contains("client_secret=csecret"))

            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"invalid_grant"}"""))
            assertNull(backend.refreshSession(authorized.session))
            server.takeRequest()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deviceFlowRejectsAccessDeniedAndBadClient() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = backendFor(server)
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"access_denied"}"""))
            val denied = backend.pollDeviceToken("dev") as DeviceTokenResult.Failed
            assertEquals("Accesso negato", denied.message)
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"expired_token"}"""))
            val expired = backend.pollDeviceToken("dev") as DeviceTokenResult.Failed
            assertTrue(expired.message.contains("scaduto"))
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"invalid_client","error_description":"Unauthorized"}"""))
            val badClient = backend.pollDeviceToken("dev") as DeviceTokenResult.Failed
            assertTrue(badClient.message.contains("Unauthorized"))
            server.takeRequest()

            server.enqueue(
                MockResponse().setResponseCode(400).setBody(
                    """{"error":"invalid_scope","error_description":"Invalid device flow scope"}"""
                )
            )
            val scopeError = try {
                backend.requestDeviceCode()
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull(scopeError)
            assertTrue(scopeError!!.message!!.contains("Invalid device flow scope"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun verificationUriCompleteWinsAndSlowDownIsDistinctFromPending(): Unit = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = backendFor(server)
            server.enqueue(
                MockResponse().setBody(
                    """{"device_code":"dev-2","user_code":"WXYZ","verification_uri_complete":"https://www.google.com/device?user_code=WXYZ","verification_url":"https://legacy/device","verification_uri":"https://fallback/device","expires_in":600,"interval":5}"""
                )
            )
            val challenge = backend.requestDeviceCode()
            assertEquals("https://www.google.com/device?user_code=WXYZ", challenge.verificationUrl)
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"slow_down"}"""))
            val slow = backend.pollDeviceToken("dev-2")
            assertEquals(DeviceTokenResult.Pending(slowDown = true), slow)
            server.takeRequest()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun existingSnapshotIsDownloadedWithEtagAndUpdatedWithIfMatch() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = backendFor(server)
            val snapshot = byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 1, 2, 3)

            server.enqueue(MockResponse().setBody("""{"files":[{"id":"f1","modifiedTime":"2026-12-21T10:00:00Z"}]}"""))
            server.enqueue(MockResponse().setBody(Buffer().write(snapshot)).setHeader("ETag", "\"etag-1\""))
            assertTrue(backend.downloadSnapshot("at-1")!!.contentEquals(snapshot))
            val list = server.takeRequest()
            assertEquals("GET", list.method)
            val listUrl = list.requestUrl!!
            assertEquals("/drive/v3/files", listUrl.encodedPath)
            assertEquals("name = 'animestream-sync.json.gz' and trashed = false", listUrl.queryParameter("q"))
            assertEquals("drive", listUrl.queryParameter("spaces"))
            assertEquals("modifiedTime desc", listUrl.queryParameter("orderBy"))
            assertEquals("Bearer at-1", list.getHeader("Authorization"))
            val media = server.takeRequest()
            assertEquals("GET", media.method)
            assertEquals("/drive/v3/files/f1", media.requestUrl!!.encodedPath)
            assertEquals("media", media.requestUrl!!.queryParameter("alt"))

            val updated = byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 9, 9, 9)
            server.enqueue(MockResponse().setBody("""{"id":"f1"}""").setHeader("ETag", "\"etag-2\""))
            assertTrue(backend.uploadSnapshot("at-1", updated))
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals("/upload/drive/v3/files/f1", patch.requestUrl!!.encodedPath)
            assertEquals("media", patch.requestUrl!!.queryParameter("uploadType"))
            assertEquals("Bearer at-1", patch.getHeader("Authorization"))
            assertEquals("\"etag-1\"", patch.getHeader("If-Match"))
            assertTrue(patch.body.readByteArray().contentEquals(updated))

            // Remote changed in the meantime: If-Match prevents overwriting the newer copy.
            server.enqueue(MockResponse().setResponseCode(412))
            assertFalse(backend.uploadSnapshot("at-1", updated))
            val conflict = server.takeRequest()
            assertEquals("\"etag-2\"", conflict.getHeader("If-Match"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun missingSnapshotCreatesMultipartFileThenPatchesIt() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = backendFor(server)
            server.enqueue(MockResponse().setBody("""{"files":[]}"""))
            assertNull(backend.downloadSnapshot("at-1"))
            assertEquals("GET", server.takeRequest().method)

            val payload = byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 4, 5, 6)
            // uploadSnapshot looks the file up again (the cache is empty) before creating it.
            server.enqueue(MockResponse().setBody("""{"files":[]}"""))
            server.enqueue(MockResponse().setBody("""{"id":"f2"}""").setHeader("ETag", "\"etag-3\""))
            assertTrue(backend.uploadSnapshot("at-1", payload))
            val lookup = server.takeRequest()
            assertEquals("GET", lookup.method)
            assertEquals("/drive/v3/files", lookup.requestUrl!!.encodedPath)
            val create = server.takeRequest()
            assertEquals("POST", create.method)
            assertEquals("/upload/drive/v3/files", create.requestUrl!!.encodedPath)
            assertEquals("multipart", create.requestUrl!!.queryParameter("uploadType"))
            assertTrue(create.getHeader("Content-Type")!!.startsWith("multipart/related"))
            val createBytes = create.body.readByteArray()
            val latin = String(createBytes, Charsets.ISO_8859_1)
            assertTrue(latin.contains("\"name\":\"animestream-sync.json.gz\""))
            assertTrue(latin.contains(String(payload, Charsets.ISO_8859_1)))

            // The created file id/etag are cached, so the next upload is a media PATCH.
            val payload2 = byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 7, 8, 9)
            server.enqueue(MockResponse().setBody("""{"id":"f2"}""").setHeader("ETag", "\"etag-4\""))
            assertTrue(backend.uploadSnapshot("at-1", payload2))
            val patch = server.takeRequest()
            assertEquals("PATCH", patch.method)
            assertEquals("/upload/drive/v3/files/f2", patch.requestUrl!!.encodedPath)
            assertEquals("\"etag-3\"", patch.getHeader("If-Match"))
            assertTrue(patch.body.readByteArray().contentEquals(payload2))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deletedFileReturnsNullAndAuthErrorsAreReadable() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = backendFor(server)
            server.enqueue(MockResponse().setBody("""{"files":[{"id":"f1"}]}"""))
            server.enqueue(MockResponse().setResponseCode(404))
            assertNull(backend.downloadSnapshot("at-1"))
            server.takeRequest()
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":401}}"""))
            val authError = try {
                backend.downloadSnapshot("expired")
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull(authError)
            assertEquals(GoogleDriveSyncBackend.AUTH_EXPIRED_MESSAGE, authError!!.message)
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(500))
            val serverError = try {
                backend.downloadSnapshot("at-1")
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull(serverError)
            assertTrue(serverError!!.message!!.contains("500"))
        } finally {
            server.shutdown()
        }
    }
}
