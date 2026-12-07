package io.github.yyan115.opentune.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.util.Base64

/** Resolves TIDAL track IDs through a Monochrome-compatible HiFi API. */
class MonochromeClient(http: OkHttpClient) {
    private val http = http.newBuilder().followSslRedirects(false).build()

    suspend fun stream(endpoint: String, id: String, quality: AudioQuality): StreamInfo = withContext(Dispatchers.IO) {
        val base = parseEndpoint(endpoint)
            ?: throw ServiceException(0, "Enter a valid HTTPS Monochrome API URL.", Problem.STREAM_INVALID)
        val format = when (quality) {
            AudioQuality.HI_RES_LOSSLESS -> "FLAC_HIRES"
            AudioQuality.LOSSLESS -> "FLAC"
            AudioQuality.HIGH -> "AACLC"
            AudioQuality.LOW -> "HEAACV1"
        }
        val manifestUrl = lookup(base, "trackManifests/", id, quality)
            .addQueryParameter("adaptive", "false").addQueryParameter("formats", format).build()
        val stream = try {
            val modern = get(manifestUrl, "application/json").use { response ->
                if (response.code in setOf(404, 405, 501)) null else signedManifest(readJson(response), format, quality)
            }
            modern ?: get(lookup(base, "track/", id, quality).build(), "application/json").use { response ->
                StreamManifest.parse(readJson(response))
            }
        } catch (_: org.json.JSONException) {
            throw invalidResponse()
        } catch (_: org.xml.sax.SAXException) {
            throw invalidResponse()
        } catch (_: IllegalArgumentException) {
            throw invalidResponse()
        }
        if (quality in setOf(AudioQuality.LOSSLESS, AudioQuality.HI_RES_LOSSLESS) &&
            !stream.codec.equals("flac", ignoreCase = true) && !stream.codec.equals("alac", ignoreCase = true)) {
            throw ServiceException(406, "The Monochrome API returned lossy audio. Choose High quality to allow it.", Problem.MONOCHROME_LOSSY)
        }
        stream
    }

    private fun lookup(base: HttpUrl, path: String, id: String, quality: AudioQuality) = base.newBuilder()
        .addPathSegments(path).addQueryParameter("id", id).addQueryParameter("quality", quality.name)

    private fun get(url: HttpUrl, accept: String) = http.newCall(
        Request.Builder().url(url).header("Accept", accept).build()
    ).execute()

    private fun readJson(response: Response): JSONObject {
        val json = JSONObject(readBody(response))
        val data = json.optJSONObject("data") ?: return json
        return data.optJSONObject("data") ?: data
    }

    private fun signedManifest(payload: JSONObject, format: String, quality: AudioQuality): StreamInfo {
        val attributes = payload.getJSONObject("attributes")
        val url = attributes.getString("uri").toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty()
        } ?: throw invalidResponse()
        val (body, mimeType, finalUrl) = get(url, "application/dash+xml, application/vnd.tidal.bts, application/json").use {
            val body = readBody(it)
            val mimeType = if (body.contains("<MPD")) "application/dash+xml" else "application/vnd.tidal.bts"
            Triple(body, mimeType, it.request.url)
        }
        val stream = StreamManifest.parse(JSONObject().apply {
            put("manifest", Base64.getEncoder().encodeToString(body.toByteArray()))
            put("manifestMimeType", mimeType)
            put("assetPresentation", attributes.optString("trackPresentation", "FULL"))
            val formats = attributes.optJSONArray("formats")
            if (formats == null || formats.length() == 0 || (0 until formats.length()).any { formats.optString(it) == format }) {
                put("audioQuality", quality.name)
            }
            val track = attributes.optJSONObject("trackAudioNormalizationData")
            val album = attributes.optJSONObject("albumAudioNormalizationData")
            put("trackReplayGain", track?.opt("replayGain"))
            put("trackPeakAmplitude", track?.opt("peakAmplitude"))
            put("albumReplayGain", album?.opt("replayGain"))
            put("albumPeakAmplitude", album?.opt("peakAmplitude"))
        })
        // Keep the manifest URL as the base for relative DASH segment paths.
        return if (stream.dashManifest != null) stream.copy(uri = finalUrl.toString()) else stream
    }

    private fun readBody(response: Response): String {
        if (!response.isSuccessful) {
            throw ServiceException(response.code, "The Monochrome API returned HTTP ${response.code}.", Problem.MONOCHROME_HTTP)
        }
        val body = response.peekBody(MAX_RESPONSE_BYTES + 1)
        if (body.contentLength() > MAX_RESPONSE_BYTES) throw invalidResponse()
        return body.string()
    }

    private fun invalidResponse() = ServiceException(502, "The Monochrome API returned an invalid playback response.", Problem.STREAM_INVALID)

    companion object {
        private const val MAX_RESPONSE_BYTES = 3_000_000L

        fun isValidEndpoint(value: String): Boolean = parseEndpoint(value) != null

        private fun parseEndpoint(value: String) = value.trim().toHttpUrlOrNull()?.takeIf {
            it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
        }
    }
}
