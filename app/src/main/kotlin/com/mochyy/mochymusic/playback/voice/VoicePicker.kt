// VoicePicker.kt

package com.mochyy.mochymusic.playback.voice

import android.content.Context
import androidx.media3.common.MediaItem
import com.mochyy.mochymusic.R
import com.mochyy.mochymusic.constants.HideExplicitKey
import com.mochyy.mochymusic.constants.HideVideoSongsKey
import com.mochyy.mochymusic.constants.SongSortType
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.extensions.toMediaItem
import com.mochyy.mochymusic.playback.queues.ListQueue
import com.mochyy.mochymusic.playback.queues.Queue
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

// turns a voice request into a queue mochy already plays, with the songs found before anything that's playing stops
class VoicePicker(
    private val context: Context,
    private val database: MusicDatabase,
) {
    private val hideExplicit: Boolean get() = context.dataStore.get(HideExplicitKey, false)
    private val hideVideos: Boolean get() = context.dataStore.get(HideVideoSongsKey, false)

    // null when nothing in the library matched
    suspend fun queueFor(request: VoiceRequest): Queue? = withContext(Dispatchers.IO) {
        when (request) {
            VoiceRequest.Resume -> startingPoint()
            is VoiceRequest.Liked -> listQueue(
                context.getString(R.string.liked_songs),
                database.likedSongs(SongSortType.CREATE_DATE, descending = true).first(),
                request.shuffle,
            )
            is VoiceRequest.Downloads -> listQueue(
                context.getString(R.string.downloaded_songs),
                database.downloadedSongs(SongSortType.CREATE_DATE, descending = true).first(),
                request.shuffle,
            )
            else -> ownPlaylist(request) ?: library(request)
        }
    }

    // "play music" with nothing queued yet: the same quick picks the home screen opens with
    private suspend fun startingPoint(): Queue? {
        val monthAgo = System.currentTimeMillis() - MonthMs
        val picks = database.mostPlayedSongs(fromTimeStamp = monthAgo, limit = QuickPicks).first()
            .ifEmpty { database.recentlyPlayedSongs(limit = QuickPicks).first() }
            .ifEmpty { database.likedSongs(SongSortType.CREATE_DATE, descending = true).first() }
        return listQueue(context.getString(R.string.quick_picks), picks, shuffle = false)
    }

    // a playlist of your own goes first, but a top result only takes it when the name matches word for word
    private suspend fun ownPlaylist(request: VoiceRequest): Queue? {
        val (name, least) = when (request) {
            is VoiceRequest.Playlist -> request.name to 1
            is VoiceRequest.Top -> request.text to 3
            else -> return null
        }
        val best = database.playlistsByCreateDateAsc().first()
            .map { it to VoiceSearch.nameMatch(it.playlist.name, name) }
            .filter { it.second >= least }
            .maxByOrNull { it.second }
            ?.first ?: return null
        val songs = database.playlistSongs(best.id).first().map { it.song }
        return listQueue(best.playlist.name, songs, request.shuffle)
    }

    // the songs in your library that match what was asked
    private suspend fun library(request: VoiceRequest): Queue? = when (request) {
        is VoiceRequest.Artist -> database.searchArtists(request.name).first()
            .maxByOrNull { VoiceSearch.nameMatch(it.artist.name, request.name) }
            ?.let { listQueue(it.artist.name, database.artistSongsByCreateDateAsc(it.id).first(), request.shuffle) }
        is VoiceRequest.Album -> database.searchAlbums(request.title).first()
            .maxByOrNull { VoiceSearch.nameMatch(it.album.title, request.title) }
            ?.let { listQueue(it.album.title, database.albumSongs(it.id).first(), request.shuffle) }
        is VoiceRequest.Playlist -> null
        is VoiceRequest.Song -> librarySongs(request.text)
        is VoiceRequest.Top -> librarySongs(request.text)
        else -> null
    }

    private suspend fun librarySongs(text: String): Queue? {
        val songs = database.searchSongs(text).first()
        return listQueue(songs.firstOrNull()?.song?.title ?: text, songs, shuffle = false)
    }

    private fun listQueue(title: String, songs: List<Song>, shuffle: Boolean): Queue? =
        itemsQueue(title, songs.map { it.toMediaItem() }, shuffle)

    private fun itemsQueue(title: String, items: List<MediaItem>, shuffle: Boolean): Queue? {
        if (items.isEmpty()) return null
        return ListQueue(title = title, items = if (shuffle) items.shuffled() else items)
    }

    private companion object {
        const val MonthMs = 30L * 24 * 60 * 60 * 1000
        const val QuickPicks = 20
    }
}
