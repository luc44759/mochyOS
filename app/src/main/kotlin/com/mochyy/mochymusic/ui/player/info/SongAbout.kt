// song about facts loader: the library's own tags, plus installed .mochypck metadata modules when present

package com.mochyy.mochymusic.ui.player.info

import android.content.Context
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.module.TrackMetadata
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.catalog.SongSourceDetail
import com.mochyy.mochymusic.modules.ModuleMetadata
import com.mochyy.mochymusic.ui.utils.resize
import com.mochyy.mochymusic.utils.youtubeIdOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.ConcurrentHashMap

data class SongAbout(
    val artist: String? = null,
    val lengthSeconds: Int? = null,
    val libraryYear: Int? = null,
    val libraryAlbum: String? = null,
    val musixmatchDone: Boolean = false,
    val musixmatch: SongSourceDetail? = null,
    val musixmatchPageDone: Boolean = false,
    val geniusDone: Boolean = false,
    val genius: SongSourceDetail? = null,
    val wikiDone: Boolean = false,
    val wiki: SongSourceDetail? = null,
    val youtubeDone: Boolean = false,
    val youtubeDescription: String? = null,
    val moduleDone: Boolean = false,
    val module: TrackMetadata? = null,
    val moduleName: String? = null,
    val artists: List<AboutArtist> = emptyList(),
) {
    val factsDone: Boolean get() = musixmatchDone && geniusDone && wikiDone && moduleDone

    val genre: String?
        get() = listOf(module?.genres, musixmatch?.genres, wiki?.genres, genius?.genres)
            .firstOrNull { !it.isNullOrEmpty() }
            ?.take(2)?.joinToString(", ") { it.replaceFirstChar(Char::titlecase) }

    val released: String?
        get() = (module?.releaseDate ?: musixmatch?.releaseDate ?: wiki?.releaseDate ?: genius?.releaseDate)
            ?.let(::readableDate) ?: libraryYear?.toString()

    val album: String? get() = libraryAlbum ?: module?.album ?: musixmatch?.album ?: genius?.album

    val writtenBy: String?
        get() = module?.writers.orEmpty().ifEmpty { genius?.writers.orEmpty() }.ifEmpty { wiki?.writers.orEmpty() }
            .joinToString(", ").ifBlank { null }

    val producedBy: String?
        get() = module?.producers.orEmpty().ifEmpty { genius?.producers.orEmpty() }.ifEmpty { wiki?.producers.orEmpty() }
            .joinToString(", ").ifBlank { null }

    val label: String? get() = module?.label ?: wiki?.label
}

data class AboutArtist(val id: String?, val name: String, val imageUrl: String?)

object SongAboutLoader {
    private val cache = ConcurrentHashMap<String, SongAbout>()

    fun trimMemory() {
        cache.clear()
    }

    fun load(song: MediaMetadata, database: MusicDatabase, @Suppress("UNUSED_PARAMETER") context: Context): Flow<SongAbout> = channelFlow {
        val cached = cache[song.id]
        if (cached != null && cached.factsDone && cached.youtubeDone && cached.musixmatchPageDone) {
            send(cached)
            return@channelFlow
        }
        val state = MutableStateFlow(cached ?: fromLibrary(song, database))
        send(state.value)

        // the online sources (lyrics sites, wikipedia, the catalog's description) are gone; only modules on this phone answer
        val hasModuleMeta = ModuleMetadata.sources.isNotEmpty()

        fun publish(change: (SongAbout) -> SongAbout) {
            state.update(change)
            cache[song.id] = state.value.let {
                it.copy(
                    musixmatchDone = true,
                    musixmatchPageDone = true,
                    geniusDone = true,
                    wikiDone = true,
                    youtubeDone = true,
                    moduleDone = it.module != null || !hasModuleMeta,
                )
            }
            trySend(state.value)
        }

        val track = TrackQuery(
            title = song.title,
            artists = song.artists.map { it.name },
            album = song.album?.title,
            durationMs = song.duration.takeIf { it > 0 }?.times(1000L),
            videoId = youtubeIdOrNull(song.id),
        )

        publish { it.copy(musixmatchDone = true, musixmatchPageDone = true, geniusDone = true, wikiDone = true, youtubeDone = true) }

        launch {
            val facts = if (hasModuleMeta) ModuleMetadata.lookup(track) else null
            publish { it.copy(moduleDone = true, module = facts?.metadata, moduleName = facts?.aboutFrom) }
        }

        launch {
            val photos = artistPhotos(song, database)
            if (photos.isNotEmpty()) {
                publish { about -> about.copy(artists = about.artists.map { a -> a.copy(imageUrl = photos[a.name] ?: a.imageUrl) }) }
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun fromLibrary(song: MediaMetadata, database: MusicDatabase): SongAbout {
        val stored = database.song(song.id).first()
        return SongAbout(
            artist = song.artists.joinToString(", ") { it.name }.ifBlank { null },
            lengthSeconds = song.duration.takeIf { it > 0 },
            libraryYear = stored?.song?.year ?: stored?.album?.year,
            libraryAlbum = song.album?.title ?: stored?.song?.albumName,
            artists = song.artists.map { AboutArtist(it.id, it.name, null) },
        )
    }

    private suspend fun artistPhotos(song: MediaMetadata, database: MusicDatabase): Map<String, String> = coroutineScope {
        song.artists.filter { !it.id.isNullOrBlank() }.map { artist ->
            async {
                val id = artist.id!!
                val url = runCatching {
                    database.artist(id).first()?.artist?.thumbnailUrl
                }.getOrNull()?.resize(240, 240)
                url?.let { artist.name to it }
            }
        }.mapNotNull { it.await() }.toMap()
    }
}

private fun readableDate(iso: String): String? = runCatching {
    LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}.recoverCatching {
    YearMonth.parse(iso).format(DateTimeFormatter.ofPattern("MMM yyyy"))
}.getOrNull() ?: iso.take(4).takeIf { it.length == 4 && it.all(Char::isDigit) }
