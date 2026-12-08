package io.github.yyan115.opentune.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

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

    suspend fun stream(track: Track, quality: AudioQuality, token: String?): StreamInfo = withContext(Dispatchers.IO) {
        val id = findQobuzId(track)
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
            if (token.isNullOrBlank() || error.status !in listOf(401, 403)) throw error
            json(request.header("Authorization", token).build())
        }
        val mime = data.optString("mimeType")
        if (data.has("trackId") && data.optString("trackId") != id) throw noMatch()
        val codec = when (mime) {
            "audio/flac", "audio/x-flac" -> "flac"
            "audio/mpeg" -> "mp3"
            else -> throw ServiceException(502, "ArcoD returned an unsupported audio type.", Problem.STREAM_UNSUPPORTED)
        }
        if (tier != "5" && codec != "flac") throw ServiceException(406, "ArcoD returned lossy audio.", Problem.ARCOD_LOSSY)
        val media = data.optString("url")
        try {
            StreamManifest.requireHttps(media)
        } catch (_: java.net.URISyntaxException) {
            throw ServiceException(502, "ArcoD returned an invalid URL.", Problem.STREAM_INVALID)
        }
        // The lookup can succeed even when the media host refuses the signed URL.
        // A one-byte request checks that before the player commits to this source.
        val probe = Request.Builder().url(media).header("Range", "bytes=0-0").build()
        http.newCall(probe).execute().use {
            if (!it.isSuccessful) throw ServiceException(it.code, "ArcoD media returned HTTP ${it.code}.", Problem.ARCOD_HTTP, it.header("Retry-After"))
        }
        StreamInfo(uri = media, mimeType = mime, codec = codec, quality = quality.name, provider = AudioProvider.ARCOD)
    }

    private fun findQobuzId(track: Track): String {
        val search = BASE.newBuilder().addPathSegments("api/get-music")
            .addQueryParameter("q", "${track.title} ${track.artist}")
            .addQueryParameter("source", "qobuz").addQueryParameter("offset", "0").build()
        val tracks = json(Request.Builder().url(search).build())
            .optJSONObject("data")?.optJSONObject("tracks")?.optJSONArray("items") ?: throw noMatch()
        val candidates = (0 until tracks.length()).mapNotNull(tracks::optJSONObject).filter {
            it.optBoolean("streamable", true) && it.optString("id").all(Char::isDigit) && it.optString("id").isNotEmpty()
        }
        val isrc = track.isrc.trim()
        val matches = candidates.filter { candidate ->
            val seconds = candidate.optLong("duration")
            if (seconds <= 0 || track.durationMs <= 0 || abs(seconds * 1000 - track.durationMs) > 2000) return@filter false
            if (isrc.isNotEmpty()) return@filter isrc.equals(candidate.optString("isrc"), ignoreCase = true)

            val title = candidate.optString("title")
            val version = candidate.optString("version").takeIf { it.isNotBlank() && it != "null" }
            val fullTitle = if (version != null && !title.contains(version, ignoreCase = true)) "$title ($version)" else title
            normalize(fullTitle) == normalize(track.title) &&
                normalize(candidate.optJSONObject("performer")?.optString("name").orEmpty()) == normalize(track.artist) &&
                sameAlbum(track, candidate)
        }.distinctBy { it.optString("id") }
        val match = if (isrc.isNotEmpty()) matches.firstOrNull { sameAlbum(track, it) } ?: matches.firstOrNull()
            else matches.singleOrNull()
        return match?.optString("id") ?: throw noMatch()
    }

    private fun sameAlbum(track: Track, candidate: JSONObject): Boolean = track.album.isNotBlank() &&
        normalize(candidate.optJSONObject("album")?.optString("title").orEmpty()) == normalize(track.album)

    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKC)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun noMatch() = ServiceException(404, "No verified Qobuz match for this TIDAL track.", Problem.TRACK_UNAVAILABLE)

    private fun json(request: Request): JSONObject = http.newCall(request).execute().use {
        if (!it.isSuccessful) throw ServiceException(it.code, "ArcoD returned HTTP ${it.code}.", Problem.ARCOD_HTTP, it.header("Retry-After"))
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
