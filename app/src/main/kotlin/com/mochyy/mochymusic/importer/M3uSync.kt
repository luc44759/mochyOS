package com.mochyy.mochymusic.importer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.time.LocalDateTime

/** Imports playlists indexed by Android's MediaStore alongside the local music library. */
object M3uSync {
    private val storageRoot = Regex(
        "^/(?:storage/(?:emulated/\\d+|self/primary|[^/]+)|sdcard|mnt/sdcard)/",
        RegexOption.IGNORE_CASE,
    )

    suspend fun sync(context: Context, database: MusicDatabase) {
        val files = playlistFiles(context)
        if (files.isEmpty()) {
            Timber.d("M3U sync: MediaStore returned no .m3u/.m3u8 files")
            return
        }

        val localSongs = database.localSongsByRowIdAsc().first()
        if (localSongs.isEmpty()) {
            Timber.d("M3U sync: found ${files.size} playlists, but the local library is empty")
        }

        // Prefer the complete content URI (it includes the storage volume). Fall back to a row ID only
        // when that ID is unique, since removable volumes can reuse MediaStore IDs.
        val songByUri = HashMap<String, String>()
        val songsByMediaId = localSongs.mapNotNull { song ->
            val uri = song.song.localUri ?: return@mapNotNull null
            val parsed = Uri.parse(uri)
            songByUri[parsed.toString()] = song.id
            parsed.lastPathSegment?.let { it to song.id }
        }.groupBy({ it.first }, { it.second })

        val byPath = HashMap<String, String>()
        val byName = HashMap<String, MutableList<String>>()
        audioFiles(context).forEach { audio ->
            val songId = songByUri[audio.uri] ?: songsByMediaId[audio.mediaId]?.singleOrNull() ?: return@forEach
            byPath[audio.path] = songId
            byName.getOrPut(audio.path.substringAfterLast('/')) { mutableListOf() }.add(songId)
        }

        val prefs = context.getSharedPreferences("m3u_sync", Context.MODE_PRIVATE)
        files.forEach { file ->
            runCatching {
                val entries = parse(context, file)
                // Keep playlist order, while preventing duplicate entries from repeated paths in an M3U.
                val songIds = entries.mapNotNull { entry -> match(entry, byPath, byName) }.distinct()
                // MediaStore row IDs can change when a playlist is replaced during a device sync.
                // A path-based key survives that replacement, so the existing app playlist is updated.
                val storedState = prefs.getString(file.id, null)
                    ?: prefs.all.values.asSequence()
                        .filterIsInstance<String>()
                        .mapNotNull { value ->
                            val candidateId = value.substringBefore('|')
                            val playlist = database.playlistEntityBlocking(candidateId)
                            value.takeIf {
                                playlist?.isLocal == true && playlist.bookmarkedAt != null && playlist.name == file.name
                            }
                        }
                        .distinct()
                        .singleOrNull()
                        ?.also { legacyState -> prefs.edit().putString(file.id, legacyState).apply() }
                val state = storedState?.split('|')
                val oldId = state?.getOrNull(0)
                val previousPlaylist = oldId?.let { database.playlistEntityBlocking(it) }

                // A playlist deleted by the user stays deleted until the file itself changes.
                if (oldId != null && previousPlaylist == null && state?.getOrNull(1) == file.modified.toString()) {
                    return@runCatching
                }

                val contentSignature = (file.name + "\u0000" + songIds.joinToString("\u0000")).hashCode().toString()
                val unchanged = previousPlaylist != null && previousPlaylist.bookmarkedAt != null &&
                    state?.getOrNull(1) == file.modified.toString() &&
                    state?.getOrNull(2) == contentSignature
                if (unchanged) return@runCatching

                val id = if (previousPlaylist != null) oldId!! else PlaylistEntity.generatePlaylistId()
                database.transaction {
                    clearPlaylist(id)
                    val current = playlistEntity(id)
                    if (current == null) {
                        insert(
                            PlaylistEntity(
                                id = id,
                                name = file.name,
                                isLocal = true,
                                bookmarkedAt = LocalDateTime.now(),
                            ),
                        )
                    } else {
                        update(
                            current.copy(
                                name = file.name,
                                isLocal = true,
                                bookmarkedAt = current.bookmarkedAt ?: LocalDateTime.now(),
                            ),
                        )
                    }
                    songIds.forEachIndexed { index, songId ->
                        insert(PlaylistSongMap(playlistId = id, songId = songId, position = index))
                    }
                }
                prefs.edit().putString(file.id, "$id|${file.modified}|$contentSignature").apply()
                Timber.d("M3U sync: imported '${file.name}' with ${songIds.size}/${entries.size} matched tracks")
            }.onFailure { Timber.w(it, "Couldn't import ${file.name}") }
        }
    }

    private data class PlaylistFile(
        val id: String,
        val name: String,
        val folder: String,
        val modified: Long,
        val uri: Uri,
    )

    private data class AudioFile(val uri: String, val mediaId: String, val path: String)

    /** Query every mounted external volume; the generic "external" volume can omit primary/SD-card rows. */
    private fun playlistFiles(context: Context): List<PlaylistFile> {
        val volumes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getExternalVolumeNames(context).toList() }.getOrDefault(emptyList())
                .ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL) }
        } else {
            listOf(MediaStore.VOLUME_EXTERNAL)
        }
        val result = LinkedHashMap<String, PlaylistFile>()
        val selection = "(${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_PLAYLIST}) OR " +
            "(${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.m3u' OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.M3U' OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.m3u8' OR " +
            "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE '%.M3U8')"

        for (volume in volumes) {
            runCatching {
                val collection = MediaStore.Files.getContentUri(volume)
                val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    arrayOf(
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.DATE_MODIFIED,
                        MediaStore.Files.FileColumns.RELATIVE_PATH,
                    )
                } else {
                    arrayOf(
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.DATE_MODIFIED,
                        MediaStore.Files.FileColumns.DATA,
                    )
                }
                context.contentResolver.query(collection, projection, selection, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val name = cursor.getString(1) ?: continue
                        val lowerName = name.lowercase()
                        if (!lowerName.endsWith(".m3u") && !lowerName.endsWith(".m3u8")) continue
                        val rawFolder = cursor.getString(3).orEmpty()
                        val folder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            rawFolder.replace('\\', '/').lowercase()
                        } else {
                            rawFolder.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                                .replace('\\', '/').lowercase()
                        }
                        val rowId = cursor.getLong(0)
                        val uri = MediaStore.Files.getContentUri(volume, rowId)
                        val modified = cursor.getLong(2)
                        // Use the source path, not MediaStore row ID: sync tools may recreate the row.
                        val stableId = "$volume:${folder}${name.lowercase()}"
                        result[stableId] = PlaylistFile(
                            id = stableId,
                            name = name.substringBeforeLast('.'),
                            folder = folder,
                            modified = modified,
                            uri = uri,
                        )
                    }
                }
            }.onFailure { Timber.w(it, "Couldn't query MediaStore playlists on volume $volume") }
        }
        return result.values.toList()
    }

    private fun audioFiles(context: Context): List<AudioFile> {
        val volumes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { MediaStore.getExternalVolumeNames(context).toList() }.getOrDefault(emptyList())
                .ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL) }
        } else {
            listOf(MediaStore.VOLUME_EXTERNAL)
        }
        val result = ArrayList<AudioFile>()
        for (volume in volumes) {
            runCatching {
                val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Audio.Media.getContentUri(volume)
                } else {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
                val projection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                    )
                } else {
                    arrayOf(
                        MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DATA,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                    )
                }
                context.contentResolver.query(collection, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val displayName = cursor.getString(2) ?: continue
                        val rawPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            cursor.getString(1).orEmpty() + displayName
                        } else {
                            cursor.getString(1).orEmpty()
                        }.replace('\\', '/')
                        val path = normalizeEntry(rawPath, "") ?: continue
                        val rowId = cursor.getLong(0)
                        result += AudioFile(
                            uri = Uri.withAppendedPath(collection, rowId.toString()).toString(),
                            mediaId = rowId.toString(),
                            path = path,
                        )
                    }
                }
            }.onFailure { Timber.w(it, "Couldn't query MediaStore audio on volume $volume") }
        }
        return result
    }

    private fun parse(context: Context, file: PlaylistFile): List<String> {
        val lines = context.contentResolver.openInputStream(file.uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readLines() }
            ?: return emptyList()
        return lines.asSequence()
            .map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { raw -> normalizeEntry(raw, file.folder) }
            .toList()
    }

    private fun normalizeEntry(raw: String, folder: String): String? {
        var line = raw.trim()
        if (line.startsWith("file://", ignoreCase = true)) {
            line = Uri.decode(line.substring(7))
        } else {
            line = Uri.decode(line)
        }
        if (line.contains("://")) return null // network streams are not local library songs
        line = line.replace('\\', '/')
        val combined = if (line.startsWith('/')) line else folder + line
        val relative = storageRoot.replace(combined, "")
        val parts = ArrayList<String>()
        for (part in relative.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += part
            }
        }
        return parts.joinToString("/").lowercase().takeIf { it.isNotBlank() }
    }

    private fun match(entry: String, byPath: Map<String, String>, byName: Map<String, List<String>>): String? =
        byPath[entry] ?: byName[entry.substringAfterLast('/')]?.distinct()?.singleOrNull()
}
