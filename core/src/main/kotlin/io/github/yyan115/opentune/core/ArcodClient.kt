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
        val ids = findQobuzIds(track)
        for (id in ids.dropLast(1)) {
            try {
                return@withContext openStream(id, quality, token)
            } catch (error: ServiceException) {
                // Another release of the same recording may be playable.
                if (error.problem != Problem.ARCOD_HTTP || error.status !in listOf(404, 410)) throw error
            }
        }
        openStream(ids.last(), quality, token)
    }

    private fun openStream(id: String, quality: AudioQuality, token: String?): StreamInfo {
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
        return StreamInfo(uri = media, mimeType = mime, codec = codec, quality = quality.name, provider = AudioProvider.ARCOD)
    }

    private fun findQobuzIds(track: Track): List<String> {
        if (track.durationMs <= 0) throw noMatch()
        val isrc = normalizeIsrc(track.isrc)
        val primaryArtist = track.artist.substringBefore(", ").trim()
        // A title suffix can suppress valid results whose version is stored separately by Qobuz.
        // Strip it for discovery only. It remains part of the match when no ISRC is available.
        val baseTitle = track.title.replace(Regex("""\s+\([^()]+\)$"""), "")
        val query = listOf(isrc, "${track.title} ${track.artist}", "$baseTitle $primaryArtist", "${track.title} ${track.album}")
            .filter(String::isNotBlank).distinctBy(::normalize).take(4)
        var metadataMatch: String? = null
        for (text in query) {
            val candidates = searchQobuz(text).filter { candidate ->
                val seconds = candidate.optLong("duration")
                seconds > 0 && abs(seconds * 1000 - track.durationMs) <= 2000 &&
                    (if (isrc.isNotBlank()) isrc == normalizeIsrc(candidate.optString("isrc"))
                    else matchesMetadata(track, candidate, primaryArtist))
            }.distinctBy { it.optString("id") }
            if (isrc.isNotBlank() && candidates.isNotEmpty()) {
                return candidates.sortedByDescending { sameAlbum(track, it) }.take(3).map { it.optString("id") }
            }
            if (isrc.isBlank()) {
                for (candidate in candidates) {
                    val id = candidate.optString("id")
                    if (metadataMatch != null && metadataMatch != id) throw noMatch()
                    metadataMatch = id
                }
            }
        }
        return metadataMatch?.let(::listOf) ?: throw noMatch()
    }

    private fun searchQobuz(text: String): List<JSONObject> {
        val search = BASE.newBuilder().addPathSegments("api/get-music")
            .addQueryParameter("q", text)
            .addQueryParameter("source", "qobuz").addQueryParameter("offset", "0").build()
        val tracks = json(Request.Builder().url(search).build(), SEARCH_RESPONSE_BYTES)
            .optJSONObject("data")?.optJSONObject("tracks")?.optJSONArray("items") ?: return emptyList()
        return (0 until tracks.length()).mapNotNull(tracks::optJSONObject).filter {
            it.optBoolean("streamable", true) && it.optString("id").matches(QOBUZ_ID)
        }
    }

    private fun matchesMetadata(track: Track, candidate: JSONObject, primaryArtist: String): Boolean {
        val title = candidate.optString("title")
        val version = candidate.optString("version").takeIf { it.isNotBlank() && it != "null" }
        val fullTitle = if (version != null && !title.contains(version, ignoreCase = true)) "$title ($version)" else title
        val artist = candidate.optJSONObject("performer")?.optString("name").orEmpty()
        return normalize(fullTitle) == normalize(track.title) &&
            artist.isNotBlank() && normalize(artist) in setOf(normalize(primaryArtist), normalize(track.artist)) &&
            sameAlbum(track, candidate)
    }

    private fun sameAlbum(track: Track, candidate: JSONObject): Boolean = track.album.isNotBlank() &&
        normalize(candidate.optJSONObject("album")?.optString("title").orEmpty()) == normalize(track.album)

    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("(\\p{IsLatin})\\p{M}+"), "$1")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun normalizeIsrc(value: String) = value.trim().replace("-", "").uppercase(Locale.ROOT)
        .takeIf(ISRC::matches).orEmpty()

    private fun noMatch() = ServiceException(404, "No verified Qobuz match for this TIDAL track.", Problem.TRACK_UNAVAILABLE)

    private fun json(request: Request, limit: Long = 128_000): JSONObject = http.newCall(request).execute().use {
        if (!it.isSuccessful) throw ServiceException(it.code, "ArcoD returned HTTP ${it.code}.", Problem.ARCOD_HTTP, it.header("Retry-After"))
        try {
            val body = it.peekBody(limit + 1)
            if (body.contentLength() > limit) throw ServiceException(502, "ArcoD returned too much data.", Problem.STREAM_INVALID)
            JSONObject(body.string())
        } catch (_: org.json.JSONException) {
            throw ServiceException(502, "ArcoD returned an invalid response.", Problem.STREAM_INVALID)
        }
    }

    private companion object {
        val BASE = "https://arcod.xyz/".toHttpUrl()
        val QOBUZ_ID = Regex("[0-9]+")
        val ISRC = Regex("[A-Z]{2}[A-Z0-9]{3}[0-9]{7}")
        const val SEARCH_RESPONSE_BYTES = 2_000_000L
    }
}
