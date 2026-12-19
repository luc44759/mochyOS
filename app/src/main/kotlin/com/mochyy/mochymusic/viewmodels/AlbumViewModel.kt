// AlbumViewModel.kt

package com.mochyy.mochymusic.viewmodels

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.module.catalog.AlbumItem
import com.mochyy.mochymusic.module.catalog.TextRun
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.utils.reportException
import com.mochyy.mochymusic.utils.ArtistImageResolver
import com.mochyy.mochymusic.utils.ArtistPageCache
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import javax.inject.Inject

@HiltViewModel
class AlbumViewModel
@Inject
constructor(
    private val database: MusicDatabase,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val albumId = savedStateHandle.get<String>("albumId")!!
    val playlistId = MutableStateFlow("")
    val albumWithSongs =
        database
            .albumWithSongs(albumId)
            .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    var otherVersions = MutableStateFlow<List<AlbumItem>>(emptyList())
    var releasesForYou = MutableStateFlow<List<AlbumItem>>(emptyList())
    var description = MutableStateFlow<String?>(null)
    var descriptionRuns = MutableStateFlow<List<TextRun>?>(null)

    /** the main artist's other albums and singles, newest first, without this one */
    val moreByArtist = MutableStateFlow<List<AlbumItem>>(emptyList())

    /** YouTube couldn't be reached and nothing was saved to show instead: the page offers a retry */
    val loadFailed = MutableStateFlow(false)

    init {
        load()
    }

    fun retry() {
        loadFailed.value = false
        load()
    }

    private fun load() {
        viewModelScope.launch {
            val album = database.album(albumId).first()
            // a local album only lives on this phone, youtube would answer not found and the album would get deleted below
            if (album?.album?.isLocal == true) return@launch
            if (album?.description != null) {
                description.value = album.description
            }
            // a saved album can start its automix before YouTube has answered
            album?.album?.playlistId?.let { if (playlistId.value.isEmpty()) playlistId.value = it }
            album?.artists?.firstOrNull()?.id?.let(::loadMoreByArtist)
            // everything about an album comes from the phone's files; an album with no songs left has nothing to show
            if (album == null || database.albumWithSongs(albumId).first()?.songs.isNullOrEmpty()) loadFailed.value = true
        }
    }

    private var moreByArtistFor: String? = null

    private fun loadMoreByArtist(artistId: String) {
        if (moreByArtistFor == artistId) return
        moreByArtistFor = artistId
        viewModelScope.launch(Dispatchers.IO) {
            // only an artist page already kept on the phone, nothing is fetched
            val page = ArtistPageCache.page(artistId) ?: return@launch
            moreByArtist.value = page.sections
                .filter { it.items.firstOrNull() is AlbumItem }
                .flatMap { section -> section.items.filterIsInstance<AlbumItem>() }
                .filter { it.browseId != albumId }
                .distinctBy { it.browseId }
                .sortedByDescending { it.year ?: 0 }
                .take(16)
        }
    }
}
