package com.animestream.tv

import android.app.Application
import android.os.Looper
import android.widget.ImageView
import com.animestream.tv.util.ImageLoader
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Base64
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageLoaderDedupeTest {

    private val onePixelPng: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="
    )

    @Test
    fun sameUrlAndSizeRequestedByTwoViewsIsDownloadedOnce() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBodyDelay(400, TimeUnit.MILLISECONDS).setBody(Buffer().write(onePixelPng)))
        server.start()
        try {
            val context = RuntimeEnvironment.getApplication()
            val first = ImageView(context)
            val second = ImageView(context)
            val url = server.url("/poster.png?token=1").toString()
            ImageLoader.load(first, url, 136, 190)
            ImageLoader.load(second, url, 136, 190)

            val request = server.takeRequest(10, TimeUnit.SECONDS)
            assertNotNull("la prima richiesta deve partire", request)
            assertNull(
                "nessuna seconda richiesta per lo stesso URL mentre la prima è in volo",
                server.takeRequest(500, TimeUnit.MILLISECONDS),
            )

            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun preloadAndLoadShareTheSameInFlightDownload() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBodyDelay(400, TimeUnit.MILLISECONDS).setBody(Buffer().write(onePixelPng)))
        server.start()
        try {
            val context = RuntimeEnvironment.getApplication()
            val view = ImageView(context)
            val url = server.url("/banner.png?token=2").toString()
            ImageLoader.preload(url, 640, 360)
            ImageLoader.load(view, url, 640, 360)

            assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))
            assertNull(server.takeRequest(500, TimeUnit.MILLISECONDS))

            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            runCatching { server.shutdown() }
        }
    }
}
