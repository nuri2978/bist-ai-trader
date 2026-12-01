package com.bistaitrader.core.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Small suspend wrapper over OkHttp that maps HTTP failures to [DataSourceException]. */
class HttpFetcher(val client: OkHttpClient = defaultClient()) {

    data class Body(val text: String, val dateHeaderMs: Long?)

    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), licensed: Boolean = false): Body {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val resp = try { client.newCall(req).await() } catch (e: IOException) { throw DataSourceException.Network(e) }
        resp.use { r ->
            val code = r.code
            if (!r.isSuccessful) {
                val retry = r.header("Retry-After")?.trim()?.toLongOrNull()
                throw when {
                    licensed && (code == 401 || code == 403) -> DataSourceException.Unauthorized(code)
                    code == 429 || code == 403 -> DataSourceException.RateLimited(code, retry)
                    else -> DataSourceException.Http(code)
                }
            }
            val text = try { r.body?.string().orEmpty() } catch (e: IOException) { throw DataSourceException.Network(e) }
            return Body(text, r.headers.getDate("Date")?.time)
        }
    }

    companion object {
        /** Identifies the app honestly; no cookies, no login. */
        const val USER_AGENT = "BistAiTrader/1.0 (Android; personal use)"

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { cont.resume(response) }
    })
}
