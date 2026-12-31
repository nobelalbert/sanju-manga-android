package com.sanju.manga.providers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

sealed class HttpOutcome {
    data class Success(val code: Int, val body: String, val latencyMs: Long, val finalUrl: String) : HttpOutcome()
    data class HttpError(val code: Int, val message: String, val latencyMs: Long) : HttpOutcome()
    data class Timeout(val message: String, val latencyMs: Long) : HttpOutcome()
    data class NetworkError(val message: String, val latencyMs: Long) : HttpOutcome()
}

object HttpResilience {
    private val retryCodes = setOf(429, 502, 503, 504)

    suspend fun executeWithRetry(
        client: OkHttpClient,
        request: Request,
        callTimeoutMs: Long = 12_000L,
        maxRetries: Int = 2
    ): HttpOutcome {
        val start = System.nanoTime()
        fun elapsed() = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

        try {
            val timedClient = client.newBuilder()
                .callTimeout(callTimeoutMs, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()
            var attempt = 0
            while (true) {
                val outcome = try {
                    withContext(Dispatchers.IO) {
                        timedClient.newCall(request).execute().use { response ->
                            if (response.isSuccessful) {
                                val body = response.body?.string().orEmpty()
                                HttpOutcome.Success(response.code, body, elapsed(), response.request.url.toString())
                            } else {
                                val message = response.message.ifBlank { "HTTP ${response.code}" }
                                HttpOutcome.HttpError(response.code, message, elapsed())
                            }
                        }
                    }
                } catch (error: IOException) {
                    // OkHttp call deadlines use InterruptedIOException("timeout").
                    if (error is SocketTimeoutException ||
                        (error is InterruptedIOException && error.message == "timeout")
                    ) {
                        HttpOutcome.Timeout(error.message ?: "Timed out", elapsed())
                    } else {
                        HttpOutcome.NetworkError(error.message ?: "Network error", elapsed())
                    }
                }
                if (attempt >= maxRetries || outcome is HttpOutcome.Success ||
                    (outcome is HttpOutcome.HttpError && outcome.code !in retryCodes)
                ) return outcome

                delay(300L * (attempt + 1))
                attempt++
            }
        } catch (error: Exception) {
            return HttpOutcome.NetworkError(error.message ?: "Network error", elapsed())
        }
    }
}

fun HttpOutcome.toProviderStatus(): Pair<ProviderStatus, String> = when (this) {
    is HttpOutcome.Success -> ProviderStatus.ONLINE to ProviderStatus.ONLINE.label
    is HttpOutcome.Timeout -> ProviderStatus.TIMEOUT to message
    is HttpOutcome.NetworkError -> ProviderStatus.NETWORK_ERROR to message
    is HttpOutcome.HttpError -> {
        val status = if (code in 500..599) ProviderStatus.SERVER_ERROR else ProviderStatus.UNAVAILABLE
        status to message
    }
}
