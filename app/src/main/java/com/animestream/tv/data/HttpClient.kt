package com.animestream.tv.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One structured HTTP client for the whole app (API, trailers, images, sync) with a shared
 * connection pool and the legacy-compatible TLS stack. ExoPlayer uses [media], derived from
 * the same pool/TLS configuration, so the old TV boxes only open one set of connections and
 * one TLS handshake path.
 */
object HttpClient {

    private const val CONNECT_TIMEOUT_S = 12L
    private const val READ_TIMEOUT_S = 25L
    private const val WRITE_TIMEOUT_S = 15L
    private const val CALL_TIMEOUT_S = 60L

    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
            .connectTimeout(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_S, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT_S, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_S, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .sslSocketFactory(LegacyTls.socketFactory(), LegacyTls.trustManager())
            .build()
    }

    /** Same pool and TLS stack; the 3xx response is returned to the caller instead of followed. */
    val noRedirects: OkHttpClient by lazy {
        base.newBuilder().followRedirects(false).build()
    }

    /** Same pool and TLS stack, tuned for long media reads (no overall call timeout). */
    val media: OkHttpClient by lazy {
        base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
}

/** Suspending cancellation-aware bridge over OkHttp's enqueue API. */
suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : okhttp3.Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}
