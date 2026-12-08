package io.github.yyan115.opentune

import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.yyan115.opentune.core.AudioProvider
import io.github.yyan115.opentune.data.DownloadRequests
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** Opt-in because it uses the signed-in catalog and saves real files to the download folder. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class YoutubeDownloadLiveTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as OpenTuneApp

    @Test fun beltaine() = checkDownload("Beltaine", "Beltaine", "Rockhill")
    @Test fun neverGonnaGiveYouUp() = checkDownload("Never Gonna Give You Up", "Rick Astley")
    @Test fun gangnamStyle() = checkDownload("Gangnam Style", "PSY")
    @Test fun vivaLaVida() = checkDownload("Viva La Vida", "Coldplay")

    private fun checkDownload(title: String, artist: String, album: String? = null) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("youtubeDownloadLive") == "true")
        assumeTrue(app.tidal.signedIn)
        ActivityScenario.launch(MainActivity::class.java).use { checkInForeground(title, artist, album) }
    }

    private suspend fun checkInForeground(title: String, artist: String, album: String?) {
        val track = requireNotNull(app.tidal.search("$title $artist").tracks.firstOrNull {
            it.title.equals(title, true) && it.artist.equals(artist, true) && (album == null || it.album == album)
        }) { "Could not find $title by $artist in the catalog" }
        val previous = app.library.get(track.id)
        assumeTrue("Track already has a local copy", previous?.onDevice != true)
        app.library.save(track)
        val manager = WorkManager.getInstance(app)
        val prior = manager.getWorkInfosForUniqueWork("download:${track.id}").get().map { it.id }.toSet()
        DownloadRequests.enqueue(app, track, wifiOnly = false, provider = AudioProvider.YOUTUBE_MUSIC)
        val work = withTimeout(180_000) {
            manager.getWorkInfosForUniqueWorkFlow("download:${track.id}").first { infos ->
                infos.any { it.id !in prior && it.state.isFinished }
            }.first { it.id !in prior && it.state.isFinished }
        }
        assertTrue("$title (${track.album}, ${track.durationMs} ms): ${work.outputData.getString("error")}", work.state == WorkInfo.State.SUCCEEDED)
        val uri = Uri.parse(requireNotNull(app.library.get(track.id)?.localUri))
        val player = MediaExtractor()
        try {
            player.setDataSource(app, uri, emptyMap())
            val audio = (0 until player.trackCount).first { player.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            player.selectTrack(audio)
            val nearEnd = (track.durationMs - 20_000L).coerceAtLeast(0L) * 1000
            player.seekTo(nearEnd, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            assertTrue("$title has readable audio near the end", player.sampleTime >= nearEnd - 5_000_000L &&
                player.readSampleData(ByteBuffer.allocate(65_536), 0) > 0)
        } finally {
            player.release()
        }
    }
}
