// fills up next from mochy's own picks from your library: songs by the artists playing, then what you've been playing lately

package com.mochyy.mochymusic.playback.queues

import android.content.Context
import androidx.media3.common.MediaItem
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber

object QueueRecommendations {

    /** [keep] drops songs already queued or unwanted; [catalog] is kept for the caller's signature and never asked, nothing comes from outside the library */
    @Suppress("UNUSED_PARAMETER")
    suspend fun next(
        context: Context,
        database: MusicDatabase,
        seed: MediaMetadata?,
        keep: (List<MediaItem>) -> List<MediaItem>,
        catalog: suspend () -> List<MediaItem>,
    ): List<MediaItem> =
        runCatching { keep(fromLibrary(database, seed)) }
            .onFailure { Timber.tag(Tag).w(it, "the library had nothing for up next") }
            .getOrDefault(emptyList())

    // songs by the same artists you keep in your library, then what you've been playing lately, in a light shuffle so it doesn't loop the same order
    private suspend fun fromLibrary(database: MusicDatabase, seed: MediaMetadata?): List<MediaItem> = withContext(Dispatchers.IO) {
        val byArtist = seed?.artists.orEmpty().mapNotNull { it.id }.take(2).flatMap { id ->
            runCatching { database.artistSongsByPlayTimeAsc(id).first() }.getOrDefault(emptyList())
        }
        val recent = runCatching { database.quickPicks().first() }.getOrDefault(emptyList())
        (byArtist.shuffled() + recent.shuffled())
            .filter { it.id != seed?.id }
            .distinctBy { it.id }
            .take(LocalBatch)
            .map { it.toMediaItem() }
    }

    private const val Tag = "QueueRecommendations"
    private const val LocalBatch = 25
}
