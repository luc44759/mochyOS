// LocalLibraryScanner.kt

package com.mochyy.mochymusic.importer

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.SongEntity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** where the library stands: whether mochy may read the phone's music, and whether a look through it is under way */
data class LocalScanState(
    val hasPermission: Boolean = false,
    val scanning: Boolean = false,
    /** at least one scan finished since mochy started, so an empty library really means no music was found */
    val scannedOnce: Boolean = false,
)

/**
 * keeps the library in step with the music on the phone, with no import or re-scan buttons: once the user allows
 * reading audio, every song the phone's media library knows about comes in, songs whose file was removed go, and
 * songs whose file moved to another folder follow it. it runs when mochy starts, when the permission is granted,
 * when the library opens and whenever the phone's media library changes.
 */
@Singleton
class LocalLibraryScanner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MusicDatabase,
    private val importService: LocalImportService,
    private val cleaner: LocalSongCleaner,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Timber.e(e, "Local scan failed") },
    )

    private val _state = MutableStateFlow(LocalScanState(hasPermission = DeviceMusicScanner.hasAccess(context)))
    val state: StateFlow<LocalScanState> = _state.asStateFlow()

    /** the files a scan is bringing in, for the library's progress card */
    val importBatch: StateFlow<com.mochyy.mochymusic.models.TransferBatch> get() = importService.batch

    // asks pile up into one: a burst of media store changes while files copy over is a single scan once things settle
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var started = false
    private var observer: ContentObserver? = null

    fun hasPermission(): Boolean = DeviceMusicScanner.hasAccess(context)

    /** called once when mochy starts: begins watching the media library and runs the first scan */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch {
            for (request in requests) {
                // a short settle, so many changes in a row (a folder being copied) make one scan
                delay(SettleMs)
                runScan()
            }
        }
        watchMediaStore()
        requestScan()
    }

    /** asks for a look through the phone's music; does nothing but note the missing permission when mochy may not read it */
    fun requestScan() {
        // asked before mochy finished starting (the library opened first): start now, which scans
        if (!started) {
            start()
            return
        }
        val allowed = hasPermission()
        _state.update { it.copy(hasPermission = allowed) }
        if (allowed) requests.trySend(Unit)
    }

    /** the permission may have just been granted or revoked (setup, the library's prompt, or the system settings) */
    fun onPermissionChanged() {
        val allowed = hasPermission()
        val was = _state.value.hasPermission
        _state.update { it.copy(hasPermission = allowed) }
        if (!started) {
            start()
            return
        }
        if (allowed && !was) watchMediaStore()
        if (allowed) requests.trySend(Unit)
    }

    // the media store tells observers about every audio file added, changed, moved or removed, on any volume
    @Synchronized
    private fun watchMediaStore() {
        if (observer != null) return
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                onChange(selfChange, null)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                requestScan()
            }
        }
        runCatching {
            context.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, watcher)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // removable cards have their own volume uris
                context.contentResolver.registerContentObserver(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL), true, watcher)
            }
            // playlist files live in the files collection, not the audio one
            context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, watcher)
            observer = watcher
        }.onFailure { Timber.w(it, "Couldn't watch the media library") }
    }

    private suspend fun runScan() {
        if (!hasPermission()) {
            _state.update { it.copy(hasPermission = false, scanning = false) }
            return
        }
        _state.update { it.copy(hasPermission = true, scanning = true) }
        try {
            // an import that is still bringing songs in finishes first, so nothing is offered twice
            waitForImport()
            val known = knownLocalUris()
            val found = DeviceMusicScanner.scan(context, alreadyImported = emptySet())
            val foundKeys = found.flatMapTo(HashSet()) { mediaKeys(it.uri) }

            // new files: everything the phone knows that the library doesn't have yet
            val fresh = found.filter { song -> mediaKeys(song.uri).none { it in known } }
            if (fresh.isNotEmpty() && importService.importDeviceSongs(fresh)) waitForImport()

            val localSongs = database.localSongsByRowIdAsc().first().map { it.song }

            // removed files: media store songs that the scan no longer finds, on a volume that's mounted right now
            val gone = goneSongs(localSongs, foundKeys)
            if (gone.isNotEmpty()) cleaner.removeLocalSongs(gone.map { it.id })

            // moved files keep their media store row but sit in another folder now, so each song's folder is read again
            refreshFolders(localSongs.filterNot { song -> gone.any { it.id == song.id } })
            fillLocalFolders(context, database)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w(e, "Scanning the phone's music failed")
        } finally {
            _state.update { it.copy(scanning = false, scannedOnce = true) }
            // the phone's .m3u playlists come in with the music
            runCatching { M3uSync.sync(context, database) }.onFailure { Timber.w(it, "Playlist scan failed") }
        }
    }

    private suspend fun waitForImport() {
        while (importService.isRunning) delay(250)
        importService.clearFinished()
    }

    // every file already in the library; songs that came in through a picked folder also count by their media store uri, so they aren't brought in twice
    private fun knownLocalUris(): Set<String> {
        val uris = database.localUris()
        return HashSet<String>(uris.size * 2).apply {
            uris.forEach { uri ->
                addAll(mediaKeys(Uri.parse(uri)))
                if (uri.startsWith("content://") && !uri.startsWith("content://media/")) {
                    LocalFolders.mediaStoreUri(context, Uri.parse(uri))?.let { addAll(mediaKeys(it)) }
                }
            }
        }
    }

    // a media store song can be written under its own volume or the generic external one; both spell the same file
    private fun mediaKeys(uri: Uri): List<String> {
        val text = uri.toString()
        if (!text.startsWith("content://media/")) return listOf(text)
        val id = uri.lastPathSegment?.toLongOrNull() ?: return listOf(text)
        return listOf(text, "media-audio:$id")
    }

    private fun goneSongs(songs: List<SongEntity>, foundKeys: Set<String>): List<SongEntity> {
        val mounted = mountedVolumes()
        return songs.filter { song ->
            val link = song.localUri ?: return@filter false
            // only songs that came from the phone's media library: a file picked by hand or a shared copy isn't the scan's to judge
            if (!link.startsWith("content://media/")) return@filter false
            val uri = Uri.parse(link)
            // a memory card taken out isn't the same as its songs being deleted, so its songs wait for it to come back
            val volume = uri.pathSegments.firstOrNull()
            if (volume != null && mounted != null && volume != MediaStore.VOLUME_EXTERNAL && volume !in mounted) return@filter false
            mediaKeys(uri).none { it in foundKeys }
        }
    }

    private fun mountedVolumes(): Set<String>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getExternalVolumeNames(context) }.getOrNull()
        } else {
            null
        }

    private suspend fun refreshFolders(songs: List<SongEntity>) {
        val links = songs.mapNotNull { song -> song.localUri?.takeIf { it.startsWith("content://media/") } }
        if (links.isEmpty()) return
        val folders = LocalFolderPaths.resolve(context, links)
        val changed = songs.mapNotNull { song ->
            val folder = song.localUri?.let { folders[it] } ?: return@mapNotNull null
            if (folder != song.localFolder) song.id to folder else null
        }
        if (changed.isEmpty()) return
        withContext(Dispatchers.IO) {
            database.transaction { changed.forEach { (id, folder) -> setLocalFolder(id, folder) } }
        }
    }

    private companion object {
        const val SettleMs = 800L
    }
}
