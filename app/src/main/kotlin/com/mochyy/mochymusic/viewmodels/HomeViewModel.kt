// HomeViewModel.kt

package com.mochyy.mochymusic.viewmodels

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mochyy.mochymusic.module.catalog.AlbumItem
import com.mochyy.mochymusic.module.catalog.CatalogArtistRef as Artist
import com.mochyy.mochymusic.module.catalog.ArtistItem
import com.mochyy.mochymusic.module.catalog.PlaylistItem
import com.mochyy.mochymusic.module.catalog.SongItem
import kotlinx.coroutines.flow.combine
import com.mochyy.mochymusic.module.catalog.WatchEndpoint
import com.mochyy.mochymusic.module.catalog.BrowseEndpoint
import com.mochyy.mochymusic.module.catalog.CatalogItem
import com.mochyy.mochymusic.module.catalog.filterExplicit
import com.mochyy.mochymusic.module.catalog.filterVideoSongs
import com.mochyy.mochymusic.module.catalog.filterYoutubeShorts
import com.mochyy.mochymusic.module.catalog.ChartsPage
import com.mochyy.mochymusic.module.catalog.ExplorePage
import com.mochyy.mochymusic.module.catalog.HomePage
import com.mochyy.mochymusic.module.catalog.ArtistPage
import com.mochyy.mochymusic.constants.HideExplicitKey
import com.mochyy.mochymusic.constants.HideVideoSongsKey
import com.mochyy.mochymusic.constants.HideYoutubeShortsKey
import com.mochyy.mochymusic.constants.OfflineModeKey
import com.mochyy.mochymusic.constants.InnerTubeCookieKey
import com.mochyy.mochymusic.constants.QuickPicks
import com.mochyy.mochymusic.constants.QuickPicksKey
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.Album
import com.mochyy.mochymusic.db.entities.LocalItem
import com.mochyy.mochymusic.db.entities.Playlist
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.db.entities.SpeedDialItem
import com.mochyy.mochymusic.extensions.filterVideoSongs
import com.mochyy.mochymusic.extensions.toEnum
import com.mochyy.mochymusic.models.ArtistGroup
import com.mochyy.mochymusic.models.SimilarRecommendation
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.playback.PlayerConnection
import com.mochyy.mochymusic.utils.ArtistVideos
import com.mochyy.mochymusic.utils.FeedVideoKind
import com.mochyy.mochymusic.utils.HomeVideo
import com.mochyy.mochymusic.utils.AiMusicFilter
import com.mochyy.mochymusic.utils.NotRecommended
import com.mochyy.mochymusic.utils.isAiMusic
import com.mochyy.mochymusic.utils.withoutAi
import com.mochyy.mochymusic.utils.SongVersions
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import com.mochyy.mochymusic.utils.reportException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import com.mochyy.mochymusic.constants.LastPlayedLikedSongsTimeKey
import com.mochyy.mochymusic.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DailyDiscoverItem(
    val seed: Song,
    val recommendation: CatalogItem,
    val relatedEndpoint: BrowseEndpoint?
)

@kotlinx.serialization.Serializable
data class CommunityPlaylistItem(
    val playlist: PlaylistItem,
    val songs: List<SongItem>
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext val context: Context,
    val database: MusicDatabase,
) : ViewModel() {
    private val homeFeedCache = HomeFeedCache(context)

    val isRefreshing = MutableStateFlow(false)
    val isLoading = MutableStateFlow(false)

    private val quickPicksEnum = context.dataStore.data.map {
        it[QuickPicksKey].toEnum(QuickPicks.QUICK_PICKS)
    }.distinctUntilChanged()

    val quickPicks = MutableStateFlow<List<LocalItem>?>(null)
    val dailyDiscover = MutableStateFlow<List<DailyDiscoverItem>?>(null)
    val forgottenFavorites = MutableStateFlow<List<Song>?>(null)
    val keepListening = MutableStateFlow<List<LocalItem>?>(null)
    val similarRecommendations = MutableStateFlow<List<SimilarRecommendation>?>(null)
    val accountPlaylists = MutableStateFlow<List<PlaylistItem>?>(null)
    val localPlaylists = MutableStateFlow<List<com.mochyy.mochymusic.db.entities.Playlist>?>(null)

    // a new install's hero, one song from each artist picked in onboarding until there's history, null while it's being asked for, empty when there's nothing to ask or the asking failed
    val starterSongs = MutableStateFlow<List<StarterSong>?>(null)

    /** Library artists (onboarding's picks on a new install), for the hero before there's any history. */
    val libraryArtists = database.artists(com.mochyy.mochymusic.constants.ArtistSortType.CREATE_DATE, true)
        .map { artists -> artists.filter { it.artist.isYouTubeArtist }.take(5) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    val homePage = MutableStateFlow<HomePage?>(null)
    val userRecommendedSongs = MutableStateFlow<List<SongItem>>(emptyList())
    val promotedHomeSectionIndex = MutableStateFlow<Int?>(null)
    val explorePage = MutableStateFlow<ExplorePage?>(null)
    val communityPlaylists = MutableStateFlow<List<CommunityPlaylistItem>?>(null)
    val selectedChip = MutableStateFlow<HomePage.Chip?>(null)
    private val previousHomePage = MutableStateFlow<HomePage?>(null)

    val recentlyPlayed = MutableStateFlow<List<LocalItem>?>(null)

    val mostPlayedSongsForHome = MutableStateFlow<List<Song>?>(null)

    val recentHistorySongs = MutableStateFlow<List<Song>?>(null)

    val artistListItems = MutableStateFlow<List<ArtistGroup>?>(null)

    val allTimeHits = MutableStateFlow<List<CatalogItem>?>(null)

    val liveShows = MutableStateFlow<List<HomeVideo>?>(null)
    val musicVideos = MutableStateFlow<List<HomeVideo>?>(null)

    /** "Because you like", "More like", genre and new-release rows, in the order Home shows them */
    val homeCategories = MutableStateFlow<List<HomeCategory>?>(null)
    private val categoryParts = ConcurrentHashMap<HomeCategory.Kind, List<HomeCategory>>()

    /** name of the installed service module currently replacing Home & algorithm (e.g. "Spotify", "Apple Music"), or null for default catalog */
    val activeHomeServiceName = MutableStateFlow<String?>(null)

    // keep video shelf flows lazy so offscreen home tabs stop holding active background combines
    val feedVideoKinds: StateFlow<Map<Int, FeedVideoKind>> = homePage
        .map { page ->
            page?.sections.orEmpty()
                .mapIndexedNotNull { index, section ->
                    ArtistVideos.feedShelfKind(section.title, section.items)?.let { index to it }
                }
                .toMap()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyMap())

    val feedVideoRows: StateFlow<Map<Int, List<HomeVideo>>> = combine(homePage, feedVideoKinds) { page, kinds ->
        page?.sections.orEmpty()
            .mapIndexedNotNull { index, section ->
                if (kinds[index] != FeedVideoKind.Other) return@mapIndexedNotNull null
                index to section.items.filterIsInstance<SongItem>().map(ArtistVideos::feedVideo)
            }
            .toMap()
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyMap())

    val liveRow: StateFlow<List<HomeVideo>?> = combine(liveShows, homePage, feedVideoKinds) { own, page, kinds ->
        ArtistVideos.merge(own, feedVideos(page, kinds, FeedVideoKind.Live))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    val musicVideoRow: StateFlow<List<HomeVideo>?> = combine(musicVideos, homePage, feedVideoKinds) { own, page, kinds ->
        ArtistVideos.merge(own, feedVideos(page, kinds, FeedVideoKind.MusicVideos))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    private fun feedVideos(page: HomePage?, kinds: Map<Int, FeedVideoKind>, kind: FeedVideoKind): List<HomeVideo> =
        page?.sections.orEmpty().flatMapIndexed { index, section ->
            if (kinds[index] == kind) section.items.filterIsInstance<SongItem>().map(ArtistVideos::feedVideo) else emptyList()
        }

    // one fetch per artist page per load, shared by every row that reads one
    private val artistPages = ConcurrentHashMap<String, Deferred<ArtistPage?>>()

    // no artist pages to fetch: mochy is local-only
    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    private suspend fun artistPage(id: String): ArtistPage? = null

    private val recommender = HomeRecommender(database, ::artistPage)
    private val signals = ListeningSignals(context)

    val allLocalItems = MutableStateFlow<List<LocalItem>>(emptyList())
    val allYtItems = MutableStateFlow<List<CatalogItem>>(emptyList())

    val lastPlayedSong = database.recentEvents(1)
        .map { it.firstOrNull()?.song?.toMediaMetadata() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), null)

    // what you pinned, the same pins Library shows; Home lists them in their own row
    val pinnedItems: StateFlow<List<CatalogItem>> = database.pinnedItems()
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    // youtube's own speed dial shelf, pulled out of the feed so it can live behind the hero
    private val youTubeSpeedDial = homePage
        .map { page -> page?.sections?.firstOrNull { it.isSpeedDial }?.items.orEmpty() }
        .distinctUntilChanged()

    // your pins first, then youtube's speed dial; only a short one gets topped up from what you play
    val speedDialItems: StateFlow<List<CatalogItem>> =
        combine(
            pinnedItems,
            youTubeSpeedDial,
            keepListening,
            quickPicks
        ) { pinned, fromYouTube, keepListening, quick ->
            val filled = (pinned + fromYouTube).distinctBy { it.id }.toMutableList()
            val targetSize = 27

            if (filled.size < targetSize) {

                keepListening?.let { k ->
                    val needed = targetSize - filled.size
                    val available = k.filter { item ->
                        filled.none { p -> p.id == item.id }
                    }.mapNotNull { item ->
                        when (item) {
                            is Song -> SongItem(
                                id = item.id,
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                thumbnail = item.thumbnailUrl ?: "",
                                explicit = false
                            )
                            is Album -> AlbumItem(
                                browseId = item.id,
                                playlistId = item.album.playlistId ?: "",
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                year = item.album.year,
                                thumbnail = item.thumbnailUrl ?: ""
                            )
                            is com.mochyy.mochymusic.db.entities.Playlist -> com.mochyy.mochymusic.module.catalog.PlaylistItem(
                                id = item.id,
                                title = item.title,
                                author = Artist(name = "Local Playlist", id = null),
                                songCountText = item.songCount.toString() + " songs",
                                thumbnail = item.thumbnails.firstOrNull() ?: "",
                                playEndpoint = null,
                                shuffleEndpoint = null,
                                radioEndpoint = null
                            )
                            else -> null
                        }
                    }
                    filled.addAll(available.take(needed))
                }
            }

            if (filled.size < targetSize) {

                quick?.let { q ->
                    val needed = targetSize - filled.size
                    val available = q.filter { item ->
                        filled.none { p -> p.id == item.id }
                    }.mapNotNull { item ->
                        when (item) {
                            is Song -> SongItem(
                                id = item.id,
                                title = item.title,
                                artists = item.artists.map { Artist(name = it.name, id = it.id) },
                                thumbnail = item.thumbnailUrl ?: "",
                                explicit = false
                            )
                            is com.mochyy.mochymusic.db.entities.Playlist -> com.mochyy.mochymusic.module.catalog.PlaylistItem(
                                id = item.id,
                                title = item.title,
                                author = Artist(name = "Local Playlist", id = null),
                                songCountText = item.songCount.toString() + " songs",
                                thumbnail = item.thumbnails.firstOrNull() ?: "",
                                playEndpoint = null,
                                shuffleEndpoint = null,
                                radioEndpoint = null
                            )
                            else -> null
                        }
                    }
                    filled.addAll(available.take(needed))
                }
            }

            filled
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    val accountName = MutableStateFlow("Guest")
    val accountImageUrl = MutableStateFlow<String?>(null)

    fun togglePin(item: CatalogItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val speedDialItem = SpeedDialItem.fromYTItem(item)
            val isPinned = database.speedDialDao.isPinned(speedDialItem.id).first()
            if (isPinned) {
                database.speedDialDao.delete(speedDialItem.id)
            } else {
                database.pinToSpeedDial(speedDialItem)
            }
        }
    }

    // load local playlist tracks inside the viewmodel so composables never issue room queries directly
    fun loadPlaylistSongs(playlistId: String, onLoaded: (List<com.mochyy.mochymusic.db.entities.PlaylistSong>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val songs = database.playlistSongs(playlistId).first()
            kotlinx.coroutines.withContext(Dispatchers.Main) {
                onLoaded(songs)
            }
        }
    }

    // daily discover was built from online "related" pages; mochy is local-only so the row stays empty
    private suspend fun getDailyDiscover() {
        dailyDiscover.value = emptyList()
    }

    private suspend fun getQuickPicks() {
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        when (quickPicksEnum.first()) {
            QuickPicks.QUICK_PICKS -> {
                val thirtyDaysAgo = System.currentTimeMillis() - 86400000L * 30L
                val topSongs = database.mostPlayedSongs(fromTimeStamp = thirtyDaysAgo, limit = 20)
                    .first()
                    .filterVideoSongs(hideVideoSongs)
                    .filterNot { it.id in NotRecommended }

                quickPicks.value = topSongs.distinctBy { it.id }.take(20)
            }
            QuickPicks.LAST_LISTEN -> {
                val song = database.recentEvents(1).first().firstOrNull()?.song
                if (song != null && database.hasRelatedSongs(song.id)) {
                    val hideAi = hidesAi()
                    quickPicks.value = database.getRelatedSongs(song.id).first().filterVideoSongs(hideVideoSongs)
                        .filterNot { it.id in NotRecommended || (hideAi && it.isAiMusic()) }.shuffled().take(20)
                }
            }
        }
    }

    private suspend fun getCommunityPlaylists() {
        communityPlaylists.value = emptyList()
    }

    private suspend fun loadRecentlyPlayed() {
        val songs = database.recentlyPlayedSongs(limit = 8).first()
        val albums = database.recentlyPlayedAlbums(limit = 6).first()
        val playlists = database.recentlyPlayedPlaylists(limit = 6).first()

        val merged = mutableListOf<LocalItem>()
        val maxLen = maxOf(songs.size, albums.size, playlists.size)
        for (i in 0 until maxLen) {
            songs.getOrNull(i)?.let { merged.add(it) }
            albums.getOrNull(i)?.let { merged.add(it) }
            playlists.getOrNull(i)?.let { merged.add(it) }
        }

        val lastPlayedLikedSongs = context.dataStore.get(LastPlayedLikedSongsTimeKey, 0L)
        if (System.currentTimeMillis() - lastPlayedLikedSongs < 86400000L * 7) {
            val likedCount = database.likedSongsCount().first()
            val likedPlaylistEntity = com.mochyy.mochymusic.db.entities.Playlist(
                playlist = com.mochyy.mochymusic.db.entities.PlaylistEntity(id = "liked", name = context.getString(R.string.liked), thumbnailUrl = likedCoverImage()),
                songCount = likedCount,
                songThumbnails = listOf()
            )
            merged.removeAll { it.id == "liked" }
            merged.add(0, likedPlaylistEntity)
        }

        recentlyPlayed.value = merged.distinctBy { it.id }.take(15)
    }

    private suspend fun loadMostPlayedForHome() {
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val thirtyDaysAgo = System.currentTimeMillis() - 86400000L * 30L
        mostPlayedSongsForHome.value = database.mostPlayedSongs(fromTimeStamp = thirtyDaysAgo, limit = 20)
            .first()
            .filterVideoSongs(hideVideoSongs)
            .distinctBy { it.id }
            .take(20)
    }

    private suspend fun loadRecentHistory() {
        recentHistorySongs.value = database.recentEvents(15).first().map { it.song }.distinctBy { it.id }
    }

    private suspend fun loadAllTimeHits() {
        allTimeHits.value = null
    }

    // live shows and music videos for you, the videos and live performances shelves off the pages of the artists you've played most this month, dealt out one artist at a time
    private suspend fun loadArtistVideos() {
        // the same switch that keeps video versions out of every other list
        if (context.dataStore.get(HideVideoSongsKey, false)) {
            liveShows.value = null
            musicVideos.value = null
            return
        }
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)

        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 30
        val artists = database.mostPlayedArtists(fromTimeStamp, limit = 10).first()
            .filter { it.artist.isYouTubeArtist }
            .sortedByDescending { it.timeListened ?: 0 }
            .take(6)
        if (artists.isEmpty()) return

        val perArtist = coroutineScope {
            artists.map { artist ->
                async(Dispatchers.IO) {
                    val shelves = ArtistVideos.shelves(artistPage(artist.id)?.sections.orEmpty())
                    // a few of each artist's six most popular, so a refresh doesn't show the same three
                    fun pick(videos: List<SongItem>) = videos.filterExplicit(hideExplicit)
                        .take(6).shuffled().take(3)
                        .map { ArtistVideos.homeVideo(it, artist.artist.name) }
                    pick(shelves.liveShows) to pick(shelves.musicVideos)
                }
            }.awaitAll()
        }

        val live = ArtistVideos.interleave(perArtist.map { it.first }, limit = 12).distinctBy { it.item.id }
        val liveIds = live.mapTo(HashSet()) { it.item.id }
        val official = ArtistVideos.interleave(
            perArtist.map { (_, videos) -> videos.filterNot { it.item.id in liveIds } },
            limit = 12,
        ).distinctBy { it.item.id }

        // nothing back (offline mid-load, a hiccup) keeps what's already on screen
        if (live.isNotEmpty()) {
            liveShows.value = live
            homeFeedCache.saveLiveShows(live)
        }
        if (official.isNotEmpty()) {
            musicVideos.value = official
            homeFeedCache.saveMusicVideos(official)
        }
    }

    /** Home's recommendation rows. each kind shows as soon as it's ready rather than waiting on the slowest */
    private suspend fun loadCategories() {
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val profile = recommender.profile(signals)
        val artistSeeds = profile.topArtists.take(8).shuffled().take(3)

        supervisorScope {
            launchSafely {
                publishCategories(
                    HomeCategory.Kind.BecauseYouLike,
                    recommender.becauseYouLike(profile, profile.songSeeds.take(4), hideExplicit),
                )
            }
            launchSafely {
                publishCategories(
                    HomeCategory.Kind.MoreLikeArtist,
                    recommender.moreLike(profile, artistSeeds, hideExplicit),
                )
            }
            launchSafely {
                val genres = recommender.genres(profile, hideExplicit)
                publishCategories(HomeCategory.Kind.YourGenre, genres.filter { it.kind == HomeCategory.Kind.YourGenre })
                publishCategories(HomeCategory.Kind.NewGenre, genres.filter { it.kind == HomeCategory.Kind.NewGenre })
            }
            launchSafely {
                recommender.newFromArtists(profile, hideExplicit)?.let {
                    publishCategories(HomeCategory.Kind.NewFromArtists, listOf(it))
                }
            }
        }
        homeCategories.value?.let { homeFeedCache.saveCategories(it) }
    }

    // an empty result is a failed request, so the rows already on screen stay
    @Synchronized
    private fun publishCategories(kind: HomeCategory.Kind, found: List<HomeCategory>) {
        val hideAi = hidesAi()
        val rows = found.mapNotNull { row -> row.copy(items = row.items.withoutAi(hideAi)).takeIf { it.items.isNotEmpty() } }
        if (rows.isEmpty()) return
        categoryParts[kind] = rows
        homeCategories.value = HomeRecommender.arrange(categoryParts.toMap())
    }

    private suspend fun loadLocalDataPhase() {
        val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)
        val picksOn = com.mochyy.mochymusic.modules.graph.AppRoutes.isLive(com.mochyy.mochymusic.modules.graph.Slot.Picks)
        val fromTimeStamp = System.currentTimeMillis() - 86400000L * 7 * 2

        // run independent local room queries in parallel to cut home startup latency
        coroutineScope {
            val quickJob = launch(Dispatchers.IO) { if (picksOn) getQuickPicks() else quickPicks.value = emptyList() }
            val recentJob = launch(Dispatchers.IO) { loadRecentlyPlayed() }
            val mostJob = launch(Dispatchers.IO) { if (picksOn) loadMostPlayedForHome() else mostPlayedSongsForHome.value = emptyList() }
            val historyJob = launch(Dispatchers.IO) { loadRecentHistory() }
            val forgottenDef = async(Dispatchers.IO) {
                if (!picksOn) emptyList() else database.forgottenFavorites().first().distinctBy { it.id }
                    .filterVideoSongs(hideVideoSongs).shuffled().take(20)
            }
            val keepSongsDef = async(Dispatchers.IO) {
                if (!picksOn) emptyList() else database.mostPlayedSongs(fromTimeStamp, limit = 15, offset = 5).first()
                    .filterVideoSongs(hideVideoSongs).shuffled().take(10)
            }
            val keepAlbumsDef = async(Dispatchers.IO) {
                if (!picksOn) emptyList() else database.mostPlayedAlbums(fromTimeStamp, limit = 8, offset = 2).first()
                    .filter { it.album.thumbnailUrl != null }.shuffled().take(5)
            }
            val keepArtistsDef = async(Dispatchers.IO) {
                if (!picksOn) emptyList() else database.mostPlayedArtists(fromTimeStamp).first()
                    .filter { it.artist.isYouTubeArtist && it.artist.thumbnailUrl != null }.shuffled().take(5)
            }
            val playlistsDef = async(Dispatchers.IO) { database.playlistsByUpdatedDateAsc().first() }

            forgottenFavorites.value = forgottenDef.await()
            val keepListeningSongs = keepSongsDef.await()
            val keepListeningAlbums = keepAlbumsDef.await()
            val keepListeningArtists = keepArtistsDef.await()
            val playlists = playlistsDef.await()

            val mostPlayedSongsIds = keepListeningSongs.map { it.id }
            val matchingPlaylistIds = if (picksOn && mostPlayedSongsIds.isNotEmpty()) {
                database.playlistIdsContainingSongs(mostPlayedSongsIds).toSet()
            } else emptySet()
            val keepListeningPlaylists = if (picksOn) {
                playlists.filter { it.id in matchingPlaylistIds }.shuffled().take(3)
            } else emptyList()

            val combinedKeep = if (!picksOn) {
                mutableListOf()
            } else {
                (keepListeningSongs + keepListeningAlbums + keepListeningArtists + keepListeningPlaylists)
                    .shuffled()
                    .toMutableList()
            }

            val lastPlayedLikedSongs = context.dataStore.get(LastPlayedLikedSongsTimeKey, 0L)
            if (System.currentTimeMillis() - lastPlayedLikedSongs < 86400000L * 7) {
                val likedCount = database.likedSongsCount().first()
                val likedPlaylistEntity = com.mochyy.mochymusic.db.entities.Playlist(
                    playlist = com.mochyy.mochymusic.db.entities.PlaylistEntity(id = "liked", name = context.getString(R.string.liked), thumbnailUrl = likedCoverImage()),
                    songCount = likedCount,
                    songThumbnails = listOf(),
                )
                combinedKeep.removeAll { it.id == "liked" }
                combinedKeep.add(0, likedPlaylistEntity)
            }
            keepListening.value = combinedKeep
            localPlaylists.value = playlists.distinctBy { it.id }

            quickJob.join()
            recentJob.join()
            mostJob.join()
            historyJob.join()
        }
    }

    // similar picks came from online "related" pages; mochy is local-only so the row stays empty
    private suspend fun loadSimilarRecommendations() {
        similarRecommendations.value = emptyList()
    }

    private suspend fun loadStarterSongs() {
        if (database.eventCount().first() > 0) {
            starterSongs.value = emptyList()
            return
        }
        val hideExplicit = context.dataStore.get(HideExplicitKey, false)
        val picked = database.artists(com.mochyy.mochymusic.constants.ArtistSortType.CREATE_DATE, true).first()
            .filter { it.artist.isYouTubeArtist }
            .take(5)
        try {
            starterSongs.value = coroutineScope {
                picked.map { artist ->
                    async {
                        // an artist page leads with its top songs, one of the first few so a reinstall doesn't greet you with the very same card
                        val top = artistPage(artist.id)?.sections.orEmpty().firstNotNullOfOrNull { section ->
                            section.items.filterIsInstance<SongItem>().filterExplicit(hideExplicit).takeIf { it.isNotEmpty() }
                        } ?: return@async null
                        StarterSong(
                            song = top.take(3).random(),
                            artistName = artist.artist.name,
                            artistThumbnail = artist.artist.thumbnailUrl,
                        )
                    }
                }.awaitAll().filterNotNull()
            }
        } finally {
            // a failed or cancelled ask must not leave the hero waiting on it
            if (starterSongs.value == null) starterSongs.value = emptyList()
        }
    }

    private fun hidesAi() = AiMusicFilter.isOn

    private fun isCommunityOrTrendingSection(title: String): Boolean {
        val titleLower = title.lowercase()
        return "trending" in titleLower || "community" in titleLower
    }

    private suspend fun loadNetworkDataPhase() = Unit

    private fun refreshUserRecommendations() = Unit

    private fun CoroutineScope.launchSafely(block: suspend () -> Unit) = launch(Dispatchers.IO) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportException(e)
        }
    }

    private val loadMutex = Mutex()

    @Volatile
    private var reloadRequested = false

    // init, pull to refresh and the network back reload can all ask at once, overlapping runs used to race each other's writes so a request mid load now just queues one more pass
    private suspend fun load() {
        if (!loadMutex.tryLock()) {
            reloadRequested = true
            return
        }
        try {
            do {
                reloadRequested = false
                loadOnce()
            } while (reloadRequested)
        } finally {
            loadMutex.unlock()
        }
    }

    private suspend fun loadOnce() {
        isLoading.value = true
        signals.markRefreshed()
        artistPages.clear()

        selectedChip.value = null
        previousHomePage.value = null

        loadLocalDataPhase()
        isLoading.value = false

        // home is built only from the library and what you play; there is no online feed
        activeHomeServiceName.value = null
        try {
            clearOnlineHomeForProviderSwitch()
            if (starterSongs.value == null) starterSongs.value = emptyList()
        } finally {
            // drop raw artist pages once the rows built from them are published
            artistPages.clear()
        }
        lastLoadAt = SystemClock.elapsedRealtime()
    }



    private fun clearOnlineHomeForProviderSwitch() {
        homePage.value = null
        explorePage.value = null
        dailyDiscover.value = null
        communityPlaylists.value = null
        liveShows.value = null
        musicVideos.value = null
        allTimeHits.value = null
        artistListItems.value = null
        similarRecommendations.value = null
        accountPlaylists.value = null
        categoryParts.clear()
        homeCategories.value = null
    }

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore

    // there's no online feed to page through
    @Suppress("UNUSED_PARAMETER")
    fun loadMoreYouTubeItems(continuation: String?) = Unit

    // the feed's chips came from the online home; nothing to filter
    @Suppress("UNUSED_PARAMETER")
    fun toggleChip(chip: HomePage.Chip?) = Unit

    /** the feed's song rows get song versions (see [SongVersions]); its video rows stay videos */
    private suspend fun songVersionsOf(sections: List<HomePage.Section>): List<HomePage.Section> = coroutineScope {
        sections.map { section ->
            async {
                if (ArtistVideos.feedShelfKind(section.title, section.items) != null) {
                    section
                } else {
                    section.copy(items = SongVersions.preferSongs(section.items))
                }
            }
        }.awaitAll()
    }

    @Volatile
    private var lastLoadAt = 0L
    private val listeningRefresh = Mutex()

    // home has no pull to refresh, it refreshes itself when your listening says it's worth it, two skips or four songs rebuild the listening rows, half an hour away reloads the page, never more than once a minute or on top of a running load
    fun onListeningBreak() {
        val sinceLoad = SystemClock.elapsedRealtime() - lastLoadAt
        if (lastLoadAt == 0L || sinceLoad < 60_000L || loadMutex.isLocked || listeningRefresh.isLocked) return
        val stale = sinceLoad > 30 * 60_000L
        val tasteMoved = signals.skipsSinceRefresh >= 2 || signals.playsSinceRefresh >= 4
        if (!stale && !tasteMoved) return
        viewModelScope.launch(Dispatchers.IO) {
            if (stale) load() else refreshFromListening()
        }
    }

    // only what grows from your listening, your own rows, the hero's picks and the recommendation and video rows, youtube's feed and the charts don't change with a skip
    private suspend fun refreshFromListening() {
        if (!listeningRefresh.tryLock()) return
        try {
            signals.markRefreshed()
            lastLoadAt = SystemClock.elapsedRealtime()
            artistPages.clear()
            // home is built from the library and what you play, nothing more to fetch
            loadLocalDataPhase()
        } finally {
            artistPages.clear()
            listeningRefresh.unlock()
        }
    }

    private var listening: Job? = null
    private var listeningTo: PlayerConnection? = null
    private val unregisterMemoryTrim = com.mochyy.mochymusic.utils.AppMemory.register { level ->
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            artistPages.clear()
            if (selectedChip.value == null) previousHomePage.value = null
        }
    }

    override fun onCleared() {
        unregisterMemoryTrim()
        artistPages.clear()
        listening?.cancel()
        listening = null
        listeningTo = null
        super.onCleared()
    }

    /** follows the player to tell skips from songs played through; see [ListeningSignals] */
    fun attachPlayer(connection: PlayerConnection) {
        if (listeningTo === connection) return
        listeningTo = connection
        listening?.cancel()
        listening = viewModelScope.launch {
            var current: MediaMetadata? = null
            var playedMs = 0L
            var playingSince = -1L
            combine(connection.mediaMetadata, connection.isEffectivelyPlaying) { metadata, playing -> metadata to playing }
                .collect { (metadata, playing) ->
                    val now = SystemClock.elapsedRealtime()
                    if (playingSince >= 0) {
                        playedMs += now - playingSince
                        playingSince = -1L
                    }
                    if (metadata?.id != current?.id) {
                        current?.let { signals.onTrackLeft(it, playedMs) }
                        current = metadata
                        playedMs = 0L
                    }
                    if (playing && metadata != null) playingSince = now
                }
        }
    }

    private suspend fun loadAccountPlaylists() {
        accountPlaylists.value = null
    }

    fun refresh() {
        if (isRefreshing.value) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                isRefreshing.value = true
                load()
            } finally {
                isRefreshing.value = false
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
        }
    }

    init {



        viewModelScope.launch(Dispatchers.IO) {
            context.dataStore.data
                .map { it[InnerTubeCookieKey] }
                .distinctUntilChanged()
                .first()

            load()
        }

        viewModelScope.launch(Dispatchers.IO) {
            // its database writes ripple through every Home row; not while the launch intro plays
            com.mochyy.mochymusic.ui.launch.LaunchGate.awaitIntro()
        }




    }

    // liked songs' cover as a picture, so home's cards, their colours and the see-all list show it like any playlist's
    private suspend fun likedCoverImage(): String? = try {
        com.mochyy.mochymusic.ui.component.LikedCoverImage.url(context, database.likedCovers().first())
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }
}

/** a song by one of the artists picked in onboarding, put forward on a new install's hero */
data class StarterSong(
    val song: SongItem,
    val artistName: String,
    val artistThumbnail: String?,
)

/** Shared in-memory cache of the active user's personalized song picks from Home so Search can surface them instantly. */
object UserRecommendationsCache {
    val songs = MutableStateFlow<List<SongItem>>(emptyList())
}
