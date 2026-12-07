package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

class ArcodClientTest {
    @Test fun triesGuestBeforeSendingTheArcodToken() = runBlocking {
        val requests = mutableListOf<String?>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val token = request.header("Authorization")
            requests += token
            assertEquals("arcod.xyz", request.url.host)
            assertEquals("/api/player/stream/123", request.url.encodedPath)
            assertEquals("6", request.url.queryParameter("quality"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (token == null) 403 else 200).message(if (token == null) "Forbidden" else "OK")
                .body("""{"url":"https://api.arcod.xyz/v2/stream/play","mimeType":"audio/flac"}""".toResponseBody()).build()
        }.build()

        val stream = ArcodClient(http).stream("123", AudioQuality.LOSSLESS, "example-token")
        assertEquals(listOf(null, "example-token"), requests)
        assertEquals("flac", stream.codec)
    }
}
