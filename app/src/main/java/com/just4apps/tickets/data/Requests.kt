package com.just4apps.tickets.data

import com.just4apps.tickets.model.asText
import com.just4apps.tickets.model.field
import com.just4apps.tickets.model.text
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** [retryAt] is only set if GitHub's limit of requests was reached. Nothing is sent before that time. */
class ApiException(val code: Int, message: String, val retryAt: Instant? = null) : Exception("GitHub $code: $message") {
    val reason = message
    val rateLimited get() = retryAt != null
}

/** Sends requests to GitHub, and none while GitHub wants the app to wait */
class Requests(private val authorization: String) {
    /** GitHub may ban an app that goes on sending requests after it reached the limit */
    @Volatile private var blockedUntil: Instant = Instant.MIN

    /** Cancelling the coroutine also ends the request, so a time limit works on a bad connection */
    suspend fun <T> execute(request: Request.Builder, read: (Response) -> T): T {
        val retryAt = blockedUntil
        val now = Instant.now()
        // it's never further away, unless somebody set the clock of the device back
        if (now < retryAt && retryAt <= now.plusSeconds(MAX_WAIT)) throw ApiException(429, "Waiting for GitHub's rate limit", retryAt)
        request.header("Authorization", authorization).header("User-Agent", "RepoTickets")
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request.build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) =
                    continuation.resumeWith(runCatching { response.use { checked(it, read) } })
            })
        }
    }

    private fun <T> checked(response: Response, read: (Response) -> T): T {
        if (!response.isSuccessful) throw response.toException()
        return try {
            read(response)
        } catch (e: IllegalArgumentException) {
            // something else, such as the sign-in page of a public Wi-Fi network
            throw IOException("Unexpected response", e)
        }
    }

    /** The API explains problems in JSON, and the Git server in plain text */
    private fun Response.toException(): ApiException {
        val text = body.string()
        val message = runCatching { (Json.parseToJsonElement(text) as JsonObject).describeError() }.getOrNull()
            ?: text.lineSequence().first().take(200).takeIf { body.contentType()?.subtype == "plain" }
        val limited = code == 429 || code == 403 &&
            (header("x-ratelimit-remaining") == "0" || header("retry-after") != null || message?.contains("rate limit", true) == true)
        return ApiException(code, message?.ifEmpty { null } ?: "HTTP $code", if (limited) waitingTime() else null)
    }

    /** Until when GitHub wants the app to wait. Uses the difference to GitHub's clock, because the device's can be wrong. */
    private fun Response.waitingTime(): Instant {
        val now = Instant.now()
        val reset = header("x-ratelimit-reset")?.toLongOrNull()?.takeIf { header("x-ratelimit-remaining") == "0" }
        val seconds = header("retry-after")?.toLongOrNull()
            ?: reset?.let { it - (headers.getDate("Date")?.toInstant() ?: now).epochSecond }
            ?: DEFAULT_WAIT
        return now.plusSeconds(seconds.coerceIn(1, MAX_WAIT)).also { blockedUntil = maxOf(blockedUntil, it) }
    }

    private fun JsonObject.describeError(): String {
        val details = (field("errors") as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().map { it.text("message") }.filter { it.isNotEmpty() }
        return (listOf(field("message").asText()) + details).joinToString(": ")
    }

    private companion object {
        /** In seconds. GitHub counts per hour, and recommends a minute if it doesn't say how long to wait. */
        const val MAX_WAIT = 3600L
        const val DEFAULT_WAIT = 60L

        val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }
}
