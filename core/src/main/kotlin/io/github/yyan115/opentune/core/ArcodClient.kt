package io.github.yyan115.opentune.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class ArcodClient(http: OkHttpClient) {
    private val http = http.newBuilder().followRedirects(false)
        .callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()

    suspend fun login(email: String, password: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().put("email", email).put("password", password)
        val request = Request.Builder().url(BASE.resolve("/api/auth/login")!!)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        json(request).optString("token").takeIf(String::isNotBlank)
            ?: throw ServiceException(502, "ArcoD returned no session token.", Problem.ARCOD_HTTP)
    }

    suspend fun stream(id: String, quality: AudioQuality, token: String?): StreamInfo = withContext(Dispatchers.IO) {
        val tier = when (quality) {
            AudioQuality.HI_RES_LOSSLESS -> "27"
            AudioQuality.LOSSLESS -> "6"
            AudioQuality.HIGH, AudioQuality.LOW -> "5"
        }
        val url = BASE.newBuilder().addPathSegments("api/player/stream").addPathSegment(id)
            .addQueryParameter("quality", tier).build()
        val request = Request.Builder().url(url)
        val data = try {
            json(request.build())
        } catch (error: ServiceException) {
            if (token.isNullOrBlank() || error.status !in listOf(401, 403, 429)) throw error
            json(request.header("Authorization", token).build())
        }
        val mime = data.optString("mimeType")
        val codec = when (mime) {
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mpeg" -> "mp3"
            else -> throw ServiceException(502, "ArcoD returned an unsupported audio type.", Problem.STREAM_UNSUPPORTED)
        }
        if (tier != "5" && codec != "flac") throw ServiceException(406, "ArcoD returned lossy audio.", Problem.MONOCHROME_LOSSY)
        val media = data.optString("url")
        try {
            StreamManifest.requireHttps(media)
        } catch (_: java.net.URISyntaxException) {
            throw ServiceException(502, "ArcoD returned an invalid URL.", Problem.STREAM_INVALID)
        }
        StreamInfo(uri = media, mimeType = mime, codec = codec, quality = quality.name)
    }

    private fun json(request: Request): JSONObject = http.newCall(request).execute().use {
        if (!it.isSuccessful) throw ServiceException(it.code, "ArcoD returned HTTP ${it.code}.", Problem.ARCOD_HTTP)
        try {
            JSONObject(it.peekBody(128_000).string())
        } catch (_: org.json.JSONException) {
            throw ServiceException(502, "ArcoD returned an invalid response.", Problem.STREAM_INVALID)
        }
    }

    private companion object {
        val BASE = "https://arcod.xyz/".toHttpUrl()
    }
}
