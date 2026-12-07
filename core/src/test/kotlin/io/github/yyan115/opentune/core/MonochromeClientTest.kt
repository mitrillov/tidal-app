package io.github.yyan115.opentune.core

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64

class MonochromeClientTest {
    @Test fun resolvesWrappedHiFiManifestWithoutTidalCredentials() = runBlocking {
        val audioUrl = "https://media.example.test/song.flac"
        val manifest = """{"urls":["$audioUrl"],"codecs":"flac","mimeType":"audio/flac","encryptionType":"NONE"}"""
        val payload = JSONObject().put("data", JSONObject()
            .put("audioQuality", "LOSSLESS")
            .put("manifestMimeType", "application/vnd.tidal.bts")
            .put("manifest", Base64.getEncoder().encodeToString(manifest.toByteArray())))
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("123", request.url.queryParameter("id"))
            assertEquals("LOSSLESS", request.url.queryParameter("quality"))
            assertNull(request.header("Authorization"))
            val modern = request.url.encodedPath == "/hifi/trackManifests/"
            if (modern) assertEquals("FLAC", request.url.queryParameter("formats"))
            else assertEquals("/hifi/track/", request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (modern) 404 else 200).message(if (modern) "Not Found" else "OK")
                .body(payload.toString().toResponseBody("application/json".toMediaType())).build()
        }.build()

        val stream = MonochromeClient(http).stream("https://api.example.test/hifi", "123", AudioQuality.LOSSLESS)
        assertEquals(audioUrl, stream.uri)
        assertEquals("flac", stream.codec)
    }

    @Test fun resolvesSignedDashManifestWithItsBaseUrl() = runBlocking {
        val signedUrl = "https://media.example.test/playback/manifest.mpd?signature=example"
        val payload = """{"data":{"attributes":{"uri":"$signedUrl","formats":["FLAC"]}}}"""
        val manifest = """<MPD><Period><AdaptationSet><Representation codecs="flac" audioSamplingRate="44100"/></AdaptationSet></Period></MPD>"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertNull(request.header("Authorization"))
            val body = if (request.url.toString() == signedUrl) manifest else {
                assertEquals("/trackManifests/", request.url.encodedPath)
                payload
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()

        val stream = MonochromeClient(http).stream("https://api.example.test/", "123", AudioQuality.LOSSLESS)
        assertEquals(signedUrl, stream.uri)
        assertEquals(manifest, stream.dashManifest)
        assertEquals(44100, stream.sampleRate)
    }
}
