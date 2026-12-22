package com.animestream.tv

import com.animestream.tv.data.DeviceTokenResult
import com.animestream.tv.data.HttpCloudSyncBackend
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpCloudSyncBackendTest {

    @Test
    fun deviceLoginSnapshotDownloadAndUploadFollowTheContract() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val backend = HttpCloudSyncBackend(server.url("/api/").toString())

            server.enqueue(
                MockResponse().setBody(
                    """{"device_code":"dev-1","user_code":"ABCD-EFGH","verification_uri":"https://sync.example/device","expires_in":300,"interval":4}"""
                )
            )
            val challenge = backend.requestDeviceCode()
            assertEquals("dev-1", challenge.deviceCode)
            assertEquals("ABCD-EFGH", challenge.userCode)
            assertEquals("https://sync.example/device", challenge.verificationUrl)
            assertEquals(300, challenge.expiresInSec)
            assertEquals(4, challenge.intervalSec)
            val codeRequest = server.takeRequest()
            assertEquals("POST", codeRequest.method)
            assertEquals("/api/device/code", codeRequest.path)

            server.enqueue(MockResponse().setResponseCode(202))
            assertEquals(DeviceTokenResult.Pending(), backend.pollDeviceToken("dev-1"))
            server.takeRequest() // pending poll

            server.enqueue(
                MockResponse().setBody("""{"access_token":"tok-9","account_id":"acc-7","display_name":"Marco"}""")
            )
            val authorized = backend.pollDeviceToken("dev-1") as DeviceTokenResult.Authorized
            assertEquals("acc-7", authorized.session.accountId)
            assertEquals("Marco", authorized.session.displayName)
            assertEquals("tok-9", authorized.session.token)
            assertTrue(authorized.session.linkedAtMs > 0L)
            server.takeRequest() // authorized poll

            server.enqueue(MockResponse().setResponseCode(204))
            assertNull(backend.downloadSnapshot("tok-9"))
            val emptyGet = server.takeRequest()
            assertEquals("GET", emptyGet.method)
            assertEquals("/api/sync", emptyGet.path)
            assertEquals("Bearer tok-9", emptyGet.getHeader("Authorization"))

            val payload = byteArrayOf(0x1f, 0x8b.toByte(), 0x08, 0x00, 1, 2, 3)
            server.enqueue(MockResponse().setResponseCode(200).setBody("stored"))
            assertTrue(backend.uploadSnapshot("tok-9", payload))
            val put = server.takeRequest()
            assertEquals("PUT", put.method)
            assertEquals("/api/sync", put.path)
            assertEquals("Bearer tok-9", put.getHeader("Authorization"))
            assertTrue(put.body.readByteArray().contentEquals(payload))

            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
            assertTrue(backend.downloadSnapshot("tok-9")!!.contentEquals(payload))
            server.takeRequest()

            server.enqueue(MockResponse().setResponseCode(500))
            val failure = try {
                backend.downloadSnapshot("tok-9")
                null
            } catch (e: Exception) {
                e
            }
            assertNotNull(failure)
        } finally {
            server.shutdown()
        }
    }
}
