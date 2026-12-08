package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class ArcodClientTest {
    private val track = Track("123", "The Song", "The Artist", "The Album", durationMs = 180_000, isrc = "USAAA1234567")
    private val results = """{"data":{"tracks":{"items":[
        {"id":123,"title":"Wrong Recording","isrc":"GBBBB1234567","duration":180},
        {"id":456,"title":"The Song","isrc":"USAAA1234567","duration":180}
    ]}}}"""

    @Test fun triesGuestBeforeSendingTheArcodToken() = runBlocking {
        val requests = mutableListOf<String?>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val token = request.header("Authorization")
            if (request.url.encodedPath == "/api/get-music") {
                assertEquals("qobuz", request.url.queryParameter("source"))
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(results.toResponseBody()).build()
            }
            if (request.url.host == "api.arcod.xyz") {
                assertEquals(null, token)
                assertEquals("bytes=0-0", request.header("Range"))
                return@addInterceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(206).message("Partial Content").body("f".toResponseBody()).build()
            }
            requests += token
            assertEquals("arcod.xyz", request.url.host)
            assertEquals("/api/player/stream/456", request.url.encodedPath)
            assertEquals("6", request.url.queryParameter("quality"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (token == null) 403 else 200).message(if (token == null) "Forbidden" else "OK")
                .body("""{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac"}""".toResponseBody()).build()
        }.build()

        val stream = ArcodClient(http).stream(track, AudioQuality.LOSSLESS, "example-token")
        assertEquals(listOf(null, "example-token"), requests)
        assertEquals("flac", stream.codec)
    }

    @Test fun lookupSuccessDoesNotHideMediaRefusal() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val media = request.url.host == "api.arcod.xyz"
            val payload = if (request.url.encodedPath == "/api/get-music") results
                else """{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac","trackId":"456"}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (media) 403 else 200).message(if (media) "Forbidden" else "OK")
                .body(payload.toResponseBody()).build()
        }.build()
        val failure = runCatching { ArcodClient(http).stream(track, AudioQuality.LOSSLESS, null) }.exceptionOrNull() as ServiceException
        assertEquals(403, failure.status)
        assertEquals(Problem.ARCOD_HTTP, failure.problem)
    }

    @Test fun neverStreamsAMetadataMatchWithADifferentIsrc() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/get-music", request.url.encodedPath)
            val wrong = results.replace("USAAA1234567", "GBBBB0000001")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(wrong.toResponseBody()).build()
        }.build()
        val failure = runCatching { ArcodClient(http).stream(track, AudioQuality.LOSSLESS, null) }.exceptionOrNull() as ServiceException
        assertEquals(Problem.TRACK_UNAVAILABLE, failure.problem)
    }

    @Test fun rateLimitKeepsRetryAfterAndDoesNotRetryWithTheAccount() = runBlocking {
        var streamRequests = 0
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            if (request.url.encodedPath == "/api/get-music") {
                response.code(200).message("OK").body(results.toResponseBody()).build()
            } else {
                streamRequests++
                assertEquals(null, request.header("Authorization"))
                response.code(429).message("Too Many Requests").header("Retry-After", "90").body("{}".toResponseBody()).build()
            }
        }.build()
        val failure = runCatching { ArcodClient(http).stream(track, AudioQuality.LOSSLESS, "example-token") }.exceptionOrNull() as ServiceException
        assertEquals(429, failure.status)
        assertEquals("90", failure.retryAfter)
        assertEquals(1, streamRequests)
    }
}
