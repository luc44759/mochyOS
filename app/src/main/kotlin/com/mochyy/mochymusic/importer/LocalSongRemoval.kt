// LocalSongRemoval.kt

package com.mochyy.mochymusic.importer

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.SongEntity
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

// the local list shows every file found on the phone whether or not it's in the library, so clearing a file's library date only sent it to the end of date added; remove from library on a file takes it out the way the remove from list sheet does, and the file itself stays on the phone
object LocalSongRemoval {
    // outlives the menu or swipe that asked, which closes as soon as it's tapped
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** true for a song that is a file on the phone */
    fun isPhoneFile(songId: String): Boolean = songId.startsWith("LOCAL_")

    /** takes the phone files among [songIds] out of the library and the local list, the rest are left alone */
    fun remove(context: Context, songIds: Collection<String>) {
        val files = songIds.filter(::isPhoneFile)
        if (files.isEmpty()) return
        val cleaner = EntryPointAccessors.fromApplication(context.applicationContext, LocalSongCleanerEntryPoint::class.java).localSongCleaner()
        scope.launch {
            runCatching { cleaner.removeLocalSongs(files) }.onFailure { Timber.e(it, "removing local songs failed") }
        }
    }
}

/** takes local songs out of the library along with everything hanging off them; used by the remove sheet and by the scan when a file is gone */
@Singleton
class LocalSongCleaner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
) {
    suspend fun removeLocalSongs(songIds: Collection<String>) = withContext(Dispatchers.IO) {
        val songs = songIds.mapNotNull { database.getSongById(it)?.song }.filter { it.isLocal }
        if (songs.isEmpty()) return@withContext
        database.withTransaction {
            songs.forEach { deleteLocalSong(it) }
        }
        deleteOwnCopies(songs)
    }

    /** removes a local song's row and everything hanging off it that has no foreign key to it */
    private fun MusicDatabase.deleteLocalSong(song: SongEntity) {
        delete(song)
        deleteFormat(song.id)
        deleteLyrics(song.id)
        deleteImportSessionSong(song.id)
    }

    /** what the removed songs left in app folders (their covers, a shared file's own copy) and the read access a picked file kept, all useless once they're gone */
    private suspend fun deleteOwnCopies(songs: List<SongEntity>) {
        if (songs.isEmpty()) return
        val sharedRoot = File(context.filesDir, "shared_audio")
        // asked once for the whole batch, since removing hundreds of songs would otherwise ask hundreds of times
        val stillInLibrary = database.localUris().toHashSet()
        val held = runCatching { context.contentResolver.persistedUriPermissions.mapTo(HashSet()) { it.uri } }.getOrDefault(emptySet())
        for (song in songs) {
            runCatching { LocalArtwork.deleteIfUnused(context, database, song.thumbnailUrl) }
            val uri = song.localUri?.let(Uri::parse) ?: continue
            if (song.localUri in stillInLibrary) continue
            runCatching {
                uri.takeIf { it.scheme == "file" }?.path?.let { File(it) }
                    ?.takeIf { it.startsWith(sharedRoot) }
                    ?.parentFile?.deleteRecursively()
                // android only keeps around 500 single-file grants and drops the oldest past that, so a removed song gives its back
                if (uri in held) context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LocalSongCleanerEntryPoint {
    fun localSongCleaner(): LocalSongCleaner
}
