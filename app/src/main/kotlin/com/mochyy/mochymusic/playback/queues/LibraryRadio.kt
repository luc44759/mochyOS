// LibraryRadio.kt

package com.mochyy.mochymusic.playback.queues

import androidx.media3.common.MediaItem
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.models.MediaMetadata

// a song's radio made from the library: the song plays, and up next keeps filling with songs like it from your own music
class LibraryRadio(
    private val seed: MediaMetadata,
) : Queue {
    override val preloadItem: MediaMetadata = seed
    override val isSongRadio: Boolean = true

    override suspend fun getInitialStatus(): Queue.Status =
        Queue.Status(title = seed.title, items = listOf(seed.toMediaItem()), mediaItemIndex = 0)

    // the player's up next picks the rest from the library (QueueRecommendations)
    override fun hasNextPage(): Boolean = false

    override suspend fun nextPage(): List<MediaItem> = emptyList()
}
