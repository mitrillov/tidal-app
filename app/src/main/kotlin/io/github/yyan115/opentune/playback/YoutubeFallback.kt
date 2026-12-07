package io.github.yyan115.opentune.playback

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.Problem
import io.github.yyan115.opentune.core.AudioProvider
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.StreamInfo
import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

@androidx.media3.common.util.UnstableApi
class YoutubeFallback(private val app: OpenTuneApp) {
    suspend fun stream(track: Track, preferAccount: Boolean = false): StreamInfo = withTimeoutOrNull(35_000) {
        runInterruptible(Dispatchers.IO) {
            try {
                val cookies = app.sessions.youtubeCookies()
                if (preferAccount && cookies != null) resolve(track, cookies) ?: resolve(track, null)
                else resolve(track, null) ?: cookies?.let { resolve(track, it) }
            } catch (error: InterruptedException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
    } ?: throw unavailable()

    private fun resolve(track: Track, cookies: String?): StreamInfo? {
        val dl = YoutubeDL.getInstance()
        dl.init(app)
        val file = cookies?.let { File.createTempFile("yt-session-", ".txt", app.cacheDir) }
        try {
            if (file != null) file.writeText(cookies)
            val query = listOf(track.artist, track.title, track.album).filter(String::isNotBlank).distinct().joinToString(" ")
            val search = request("ytsearch8:$query", file)
            search.addOption("--flat-playlist")
            search.addOption("--dump-single-json")
            val entries = execute(dl, search)?.optJSONArray("entries") ?: return null
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                val id = entry.optString("id")
                if (!VIDEO_ID.matches(id) || !matches(track, entry)) continue
                val lookup = request("https://music.youtube.com/watch?v=$id", file)
                lookup.addOption("--no-playlist")
                lookup.addOption("--dump-single-json")
                lookup.addOption("-f", "bestaudio[protocol=https][ext=m4a]/bestaudio[protocol=https][ext=webm]")
                val result = execute(dl, lookup) ?: continue
                if (!matches(track, result)) continue
                val url = result.optString("url").toHttpUrlOrNull()?.takeIf {
                    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.host.endsWith(".googlevideo.com")
                } ?: continue
                val mime = if (result.optString("ext") == "m4a") "audio/mp4" else "audio/webm"
                return StreamInfo(uri = url.toString(), mimeType = mime, codec = result.optString("acodec"),
                    quality = "YouTube Music", provider = AudioProvider.YOUTUBE_MUSIC)
            }
            return null
        } finally {
            file?.delete()
        }
    }

    private fun request(url: String, cookies: File?) = YoutubeDLRequest(url).apply {
        addOption("--ignore-config")
        addOption("--no-warnings")
        addOption("--socket-timeout", "8")
        addOption("--retries", "0")
        addOption("--extractor-retries", "0")
        cookies?.let { addOption("--cookies", it.absolutePath) }
    }

    private fun execute(dl: YoutubeDL, request: YoutubeDLRequest) = try {
        JSONObject(dl.execute(request).out)
    } catch (error: InterruptedException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private fun matches(track: Track, item: JSONObject): Boolean {
        val artist = normalize(track.artist)
        val channel = normalize(item.optString("channel").ifBlank { item.optString("uploader") })
        val title = normalize(item.optString("title")).removeSuffix(" official audio").removeSuffix(" audio")
        val duration = item.optDouble("duration", -1.0) * 1000
        return artist.isNotEmpty() && track.durationMs > 0 && duration > 0 && abs(track.durationMs - duration) <= 5000 &&
            (channel == artist || channel == "$artist topic" || channel == "${artist}vevo" || normalize(item.optString("artist")) == artist) &&
            (title == normalize(track.title) || title == "$artist ${normalize(track.title)}")
    }

    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun unavailable() = ServiceException(0, "No playable YouTube Music match was found.", Problem.YOUTUBE_UNAVAILABLE)

    private companion object {
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
