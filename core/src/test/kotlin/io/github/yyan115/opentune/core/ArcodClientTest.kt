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
                assertEquals(track.isrc, request.url.queryParameter("q"))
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

    @Test fun searchesWithShorterMetadataAfterAnIsrcMissAndReadsLargeResponses() = runBlocking {
        val queries = mutableListOf<String>()
        val fullTrack = track.copy(title = "The Song (Remaster)", artist = "The Artist, Guest")
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            val body = when (request.url.encodedPath) {
                "/api/get-music" -> {
                    val search = request.url.queryParameter("q").orEmpty()
                    queries += search
                    if (search == "The Song The Artist") org.json.JSONObject(results).put("padding", "x".repeat(200_000)).toString()
                    else """{"data":{"tracks":{"items":[]}}}"""
                }
                "/api/player/stream/456" -> """{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac"}"""
                "/v2/stream/play" -> "f"
                else -> error("Unexpected request")
            }
            response.body(body.toResponseBody()).build()
        }.build()
        val stream = ArcodClient(http).stream(fullTrack, AudioQuality.LOSSLESS, null)
        assertEquals(AudioProvider.ARCOD, stream.provider)
        assertEquals(listOf(track.isrc, "The Song (Remaster) The Artist, Guest", "The Song The Artist"), queries)
    }

    @Test fun withoutIsrcRequiresTheVersionArtistAlbumAndDuration() = runBlocking {
        val recording = track.copy(title = "A Song (Live)", artist = "Enaid, Guest", isrc = "")
        val items = """{"data":{"tracks":{"items":[
            {"id":123,"title":"A Song","duration":180,"performer":{"name":"Enaïd"},"album":{"title":"The Album"}},
            {"id":789,"title":"A Song","version":"Live","duration":180,"performer":{"name":"An Impostor"},"album":{"title":"The Album"}},
            {"id":456,"title":"A Song","version":"Live","duration":180,"performer":{"name":"Enaïd"},"album":{"title":"The Album"}}
        ]}}}"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.encodedPath) {
                "/api/get-music" -> items
                "/api/player/stream/456" -> """{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac"}"""
                "/v2/stream/play" -> "f"
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        assertEquals(AudioProvider.ARCOD, ArcodClient(http).stream(recording, AudioQuality.LOSSLESS, null).provider)
    }

    @Test fun triesAnotherReleaseOfTheSameRecordingWhenTheFirstIsUnavailable() = runBlocking {
        val attempted = mutableListOf<String>()
        val search = """{"data":{"tracks":{"items":[
            {"id":456,"isrc":"USAAA1234567","duration":180,"album":{"title":"The Album"}},
            {"id":789,"isrc":"USAAA1234567","duration":181,"album":{"title":"A Compilation"}}
        ]}}}"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            if (path.startsWith("/api/player/stream/")) attempted += path.substringAfterLast('/')
            val (code, body) = when (path) {
                "/api/get-music" -> 200 to search
                "/api/player/stream/456" -> 404 to "{}"
                "/api/player/stream/789" -> 200 to """{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac","trackId":789}"""
                "/v2/stream/play" -> 206 to "f"
                else -> error("Unexpected request")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Response")
                .body(body.toResponseBody()).build()
        }.build()
        assertEquals(AudioProvider.ARCOD, ArcodClient(http).stream(track, AudioQuality.LOSSLESS, null).provider)
        assertEquals(listOf("456", "789"), attempted)
    }
}
