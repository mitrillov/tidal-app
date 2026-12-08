package io.github.yyan115.opentune.playback

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLException
import io.github.yyan115.opentune.BuildConfig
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
    private val downloader by lazy {
        YoutubeDL.getInstance().also { dl ->
            dl.init(app)
            // Replace the older extractor bundled with the Android Python wrapper.
            val directory = File(app.noBackupFilesDir, "youtubedl-android/yt-dlp")
            val version = File(directory, "opentune-version")
            val executable = File(directory, "yt-dlp")
            if (!executable.isFile || !version.isFile || version.readText() != BuildConfig.YT_DLP_VERSION) {
                val pending = File(directory, "yt-dlp.opentune")
                try {
                    app.assets.open("yt-dlp").use { input -> pending.outputStream().use(input::copyTo) }
                    android.system.Os.rename(pending.path, executable.path)
                    version.writeText(BuildConfig.YT_DLP_VERSION)
                } finally {
                    pending.delete()
                }
            }
        }
    }

    suspend fun stream(track: Track, forDownload: Boolean = false): StreamInfo = withTimeoutOrNull(45_000) {
        runInterruptible(Dispatchers.IO) {
            try {
                val cookies = app.sessions.youtubeCookies()
                resolve(track, null, forDownload) ?: cookies?.let { resolve(track, it, forDownload) }
            } catch (error: InterruptedException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
    } ?: throw unavailable()

    data class DownloadedAudio(val extension: String, val codec: String)

    suspend fun download(videoId: String, target: File, progress: (Int) -> Unit): DownloadedAudio = runInterruptible(Dispatchers.IO) {
        require(VIDEO_ID.matches(videoId))
        val cookies = app.sessions.youtubeCookies()
        var failure: YoutubeDLException? = null
        for (session in listOfNotNull(cookies).let { listOf(null) + it }) {
            for (format in listOf(DOWNLOAD_FORMAT, "bestaudio[ext=m4a]")) {
                try {
                    if (BuildConfig.DEBUG) android.util.Log.d("OpenTuneDownload", "YouTube candidate $videoId, guest: ${session == null}")
                    return@runInterruptible downloadFile(videoId, target, session, format, progress)
                } catch (error: YoutubeDLException) {
                    failure = error
                    target.delete()
                }
            }
        }
        throw downloadFailure(checkNotNull(failure))
    }

    private fun downloadFile(videoId: String, target: File, cookies: String?, format: String, progress: (Int) -> Unit): DownloadedAudio {
        val file = cookies?.let { File.createTempFile("yt-session-", ".txt", app.cacheDir).apply { writeText(it) } }
        try {
            val download = request("https://music.youtube.com/watch?v=$videoId", file).apply {
                addOption("--no-playlist")
                addOption("--no-simulate")
                addOption("--no-part")
                addOption("--force-overwrites")
                addOption("--progress")
                addOption("--max-filesize", "2G")
                addOption("-f", format)
                addOption("-o", target.absolutePath)
                addOption("--print", "after_move:%(ext)s:%(acodec)s")
            }
            val result = downloader.execute(download, callback = { percent, _, _ ->
                if (percent >= 0) progress(percent.toInt().coerceIn(0, 100))
            })
            val formatLine = result.out.lineSequence().map(String::trim).lastOrNull { it.startsWith("m4a:") || it.startsWith("webm:") }
            if (!target.isFile || target.length() == 0L || formatLine == null) throw unavailable()
            return DownloadedAudio(formatLine.substringBefore(':'), formatLine.substringAfter(':'))
        } finally {
            file?.delete()
        }
    }

    private fun downloadFailure(error: YoutubeDLException): Exception =
        if (error.message.orEmpty().contains("403")) ServiceException(403, "YouTube declined the download.", Problem.YOUTUBE_DOWNLOAD_REFUSED)
        else java.io.IOException("The YouTube download did not finish.")

    private fun resolve(track: Track, cookies: String?, forDownload: Boolean): StreamInfo? {
        val dl = downloader
        val file = cookies?.let { File.createTempFile("yt-session-", ".txt", app.cacheDir) }
        try {
            if (file != null) file.writeText(cookies)
            val query = listOf(track.artist, track.title, track.album.takeIf { track.artist.equals(track.title, true) }.orEmpty())
                .filter(String::isNotBlank).distinct().joinToString(" ")
            val candidates = sequence {
                for (suffix in listOf(" official audio", "")) {
                    val search = request("ytsearch12:$query$suffix", file)
                    search.addOption("--flat-playlist")
                    search.addOption("--dump-single-json")
                    val entries = execute(dl, search)?.optJSONArray("entries") ?: continue
                    if (BuildConfig.DEBUG) android.util.Log.d("OpenTuneDownload", "YouTube search returned ${entries.length()} entries")
                    for (index in 0 until entries.length()) entries.optJSONObject(index)?.let { yield(it) }
                }
            }.distinctBy { it.optString("id") }
            for (entry in candidates) {
                val id = entry.optString("id")
                if (!VIDEO_ID.matches(id) || !matches(track, entry)) continue
                if (BuildConfig.DEBUG) android.util.Log.d("OpenTuneDownload", "YouTube metadata candidate $id")
                if (forDownload) {
                    // The native downloader resolves the selected video again and can use formats without a progressive URL.
                    return StreamInfo(mimeType = "audio/*", codec = "unknown", quality = "YouTube Music",
                        provider = AudioProvider.YOUTUBE_MUSIC, youtubeVideoId = id)
                }
                val lookup = request("https://music.youtube.com/watch?v=$id", file)
                lookup.addOption("--no-playlist")
                lookup.addOption("--dump-single-json")
                lookup.addOption("-f", PLAYBACK_FORMAT)
                val result = execute(dl, lookup) ?: continue
                if (!matches(track, result)) {
                    if (BuildConfig.DEBUG) android.util.Log.d("OpenTuneDownload", "YouTube final metadata did not match $id")
                    continue
                }
                val url = result.optString("url").toHttpUrlOrNull()?.takeIf {
                    it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.host.endsWith(".googlevideo.com")
                }
                if (url == null) continue
                val mime = if (result.optString("ext") == "m4a") "audio/mp4" else "audio/webm"
                return StreamInfo(uri = url.toString(), mimeType = mime, codec = result.optString("acodec"),
                    quality = "YouTube Music", provider = AudioProvider.YOUTUBE_MUSIC, youtubeVideoId = id)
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
        addOption("--retries", "1")
        addOption("--extractor-retries", "1")
        cookies?.let { addOption("--cookies", it.absolutePath) }
    }

    private fun execute(dl: YoutubeDL, request: YoutubeDLRequest) = try {
        JSONObject(dl.execute(request).out)
    } catch (error: InterruptedException) {
        throw error
    } catch (error: Exception) {
        if (BuildConfig.DEBUG) {
            val reason = when {
                error.message.orEmpty().contains("No address associated") -> "DNS"
                error.message.orEmpty().contains("403") -> "HTTP 403"
                else -> error.javaClass.simpleName
            }
            android.util.Log.d("OpenTuneDownload", "YouTube lookup failed: $reason")
        }
        null
    }

    private fun matches(track: Track, item: JSONObject): Boolean {
        val artist = normalize(track.artist)
        val channel = normalize(item.optString("channel").ifBlank { item.optString("uploader") })
        val rawTitle = item.optString("title")
        val title = normalize(rawTitle.replace(nonLatinAlias, "")).replace(officialVideoSuffix, "").removeSuffix(" audio")
        val expected = normalize(track.title)
        val duration = item.optDouble("duration", -1.0) * 1000
        return artist.isNotEmpty() && track.durationMs > 0 && duration > 0 && abs(track.durationMs - duration) <= 5000 &&
            (channel in setOf(artist, "$artist topic", "${artist}vevo", "official$artist", "$artist official") ||
                normalize(item.optString("artist")) == artist) &&
            (title == expected || title == "$artist $expected")
    }

    private fun normalize(value: String) = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun unavailable() = ServiceException(0, "No playable YouTube Music match was found.", Problem.YOUTUBE_UNAVAILABLE)

    private companion object {
        const val DOWNLOAD_FORMAT = "bestaudio[ext=webm][acodec=opus]"
        const val PLAYBACK_FORMAT = "bestaudio[protocol=https][ext=m4a]/bestaudio[protocol=https][ext=webm]"
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        val nonLatinAlias = Regex("""\([\p{IsHangul}\p{IsHan}\p{IsHiragana}\p{IsKatakana}\s]+\)""")
        val officialVideoSuffix = Regex("""(?: official (?:music video|video|audio)| music video| m v)(?: (?:4k|hd|hq|remaster(?:ed)?))*$""")
    }
}
