package io.github.yyan115.opentune.data

import androidx.media3.common.util.UnstableApi
import io.github.yyan115.opentune.OpenTuneApp
import io.github.yyan115.opentune.core.LyricsCodec
import io.github.yyan115.opentune.core.ServiceException
import io.github.yyan115.opentune.core.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

@UnstableApi
class DownloadedLyrics(private val app: OpenTuneApp) {
    private val filling = Mutex()

    fun read(id: String): String? = app.library.cache(ACCOUNT, KEPT + id)

    suspend fun save(track: Track): Boolean = withContext(Dispatchers.IO) {
        if (track.isFile || !track.id.all(Char::isDigit) || read(track.id) != null) {
            return@withContext true
        }
        try {
            val shown = app.library.cache(ACCOUNT, SHOWN + track.id)?.takeIf(String::isNotEmpty)
            val text = shown ?: app.tidal.lyrics(track.id)?.let(LyricsCodec::encode).orEmpty()
            app.library.cache(ACCOUNT, KEPT + track.id, text)
            if (text.isEmpty()) app.library.cache(ACCOUNT, SHOWN + track.id, text)
            true
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            app.debugLog.fault(
                Fault.LYRICS_FAILED,
                "not saved with the download",
                error,
                DebugLog.song(track)
            )
            error is ServiceException && error.refused
        }
    }

    suspend fun fill() = withContext(Dispatchers.IO) {
        if (!filling.tryLock()) return@withContext
        try {
            for (track in app.library.localTracks().filter(Track::isDownload)) {
                if (!app.tidal.signedIn || app.settings.state.value.offline) break
                if (read(track.id) != null) continue
                if (!save(track)) break
                delay(PAUSE_MS)
            }
        } finally {
            filling.unlock()
        }
    }

    private companion object {
        const val ACCOUNT = "shared"
        const val KEPT = "downloaded-lyrics:"
        const val SHOWN = "lyrics:"
        const val PAUSE_MS = 500L
    }
}
