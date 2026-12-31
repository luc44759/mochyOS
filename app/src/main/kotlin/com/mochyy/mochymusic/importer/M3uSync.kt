package com.mochyy.mochymusic.importer

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.db.entities.PlaylistEntity
import com.mochyy.mochymusic.db.entities.PlaylistSongMap
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.net.URLDecoder
import java.time.LocalDateTime

/**
 * brings the phone's .m3u and .m3u8 playlist files in as playlists, with the music scan. a song in a file counts when
 * its path (absolute, or relative to the playlist file) or else its file name matches a song already in the library.
 * a playlist is rewritten when its file changes or when more of its songs have arrived, never when you only edit it.
 */
object M3uSync {
    private val Volume = Regex("^/(storage/(emulated/\\d+|[^/]+)|sdcard|mnt/sdcard)/")

    suspend fun sync(context: Context, database: MusicDatabase) {
        val files = playlistFiles(context)
        if (files.isEmpty()) return
        val songIdByMedia = database.localSongsByRowIdAsc().first()
            .mapNotNull { s -> s.song.localUri?.let { Uri.parse(it).lastPathSegment }?.let { it to s.song.id } }.toMap()
        if (songIdByMedia.isEmpty()) return
        val byPath = HashMap<String, String>()
        val byName = HashMap<String, MutableList<String>>()
        audioFiles(context).forEach { (mediaId, path) ->
            val songId = songIdByMedia[mediaId] ?: return@forEach
            byPath[path] = songId
            byName.getOrPut(path.substringAfterLast('/')) { mutableListOf() }.add(songId)
        }
        val prefs = context.getSharedPreferences("m3u_sync", Context.MODE_PRIVATE)
        val existing = database.playlistsByCreateDateAsc().first().map { it.id }.toSet()
        for (file in files) {
            runCatching {
                val state = prefs.getString(file.id, null)?.split('|')
                val oldId = state?.getOrNull(0)
                // a playlist you deleted stays deleted until its file changes
                if (oldId != null && oldId !in existing && state?.getOrNull(1) == file.modified.toString()) return@runCatching
                val songIds = parse(context, file).mapNotNull { entry -> match(entry, byPath, byName) }
                if (songIds.isEmpty()) return@runCatching
                val unchanged = oldId != null && oldId in existing && state?.getOrNull(1) == file.modified.toString() &&
                    state?.getOrNull(2) == songIds.size.toString()
                if (unchanged) return@runCatching
                val id = if (oldId != null && oldId in existing) oldId else PlaylistEntity.generatePlaylistId()
                database.transaction {
                    if (id == oldId) clearPlaylist(id) else insert(PlaylistEntity(id = id, name = file.name, isLocal = true))
                    songIds.forEachIndexed { index, songId -> insert(PlaylistSongMap(playlistId = id, songId = songId, position = index)) }
                }
                prefs.edit().putString(file.id, "$id|${file.modified}|${songIds.size}").apply()
            }.onFailure { Timber.w(it, "Couldn't import ${file.name}") }
        }
    }

    private class PlaylistFile(val id: String, val name: String, val folder: String, val modified: Long, val uri: Uri)

    // the playlists found through the media index plus those found by reading the folders added in mochy
    private fun playlistFiles(context: Context): List<PlaylistFile> {
        val out = ArrayList<PlaylistFile>(indexedPlaylistFiles(context))
        val seen = out.map { it.folder + it.name.lowercase() }.toHashSet()
        savedFolderPlaylistFiles(context).forEach { if (seen.add(it.folder + it.name.lowercase())) out.add(it) }
        return out
    }

    // android's media index can leave out .m3u8 files, so the added folders are read directly too
    private fun savedFolderPlaylistFiles(context: Context): List<PlaylistFile> {
        val out = ArrayList<PlaylistFile>()
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        for (tree in LocalFolders.read(context)) {
            val pending = ArrayDeque<String>()
            pending += runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: continue
            var visited = 0
            while (pending.isNotEmpty() && visited++ < 2000) {
                val parent = pending.removeAt(pending.lastIndex)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
                runCatching {
                    context.contentResolver.query(children, columns, null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val docId = c.getString(0) ?: continue
                            val name = c.getString(2) ?: continue
                            if (c.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR) {
                                pending += docId
                            } else if (name.lowercase().let { it.endsWith(".m3u") || it.endsWith(".m3u8") }) {
                                val folder = docId.substringAfter(':').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
                                out.add(
                                    PlaylistFile(
                                        id = "doc:$docId",
                                        name = name.substringBeforeLast('.'),
                                        folder = folder.lowercase(),
                                        modified = c.getLong(3) / 1000,
                                        uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    private fun indexedPlaylistFiles(context: Context): List<PlaylistFile> {
        val out = ArrayList<PlaylistFile>()
        val collection = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
        )
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} = ${MediaStore.Files.FileColumns.MEDIA_TYPE_PLAYLIST} OR " +
            "LOWER(${MediaStore.Files.FileColumns.DISPLAY_NAME}) LIKE '%.m3u' OR LOWER(${MediaStore.Files.FileColumns.DISPLAY_NAME}) LIKE '%.m3u8'"
        context.contentResolver.query(collection, projection, selection, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (!name.lowercase().let { it.endsWith(".m3u") || it.endsWith(".m3u8") }) continue
                out.add(
                    PlaylistFile(
                        id = c.getLong(0).toString(),
                        name = name.substringBeforeLast('.'),
                        folder = (c.getString(3) ?: "").lowercase(),
                        modified = c.getLong(2),
                        uri = MediaStore.Files.getContentUri("external", c.getLong(0)),
                    ),
                )
            }
        }
        return out
    }

    // every audio file as its media id and its path from the top of its volume, lower case
    private fun audioFiles(context: Context): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return out
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.RELATIVE_PATH,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )
        context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(2) ?: continue
                out.add(c.getLong(0).toString() to ((c.getString(1) ?: "") + name).lowercase())
            }
        }
        return out
    }

    private fun parse(context: Context, file: PlaylistFile): List<String> {
        val lines = context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { it.readLines() } ?: return emptyList()
        return lines.map { it.trim().removePrefix("\uFEFF") }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { raw ->
                var line = raw
                if (line.startsWith("file://")) line = runCatching { URLDecoder.decode(line.removePrefix("file://"), "UTF-8") }.getOrDefault(line)
                if (line.contains("://")) return@mapNotNull null // a web address, not a file
                line = line.replace('\\', '/')
                val full = if (line.startsWith("/")) line else file.folder + line
                val trimmed = Volume.replace(full.lowercase(), "")
                // tidy ./ and ../
                val parts = ArrayList<String>()
                for (part in trimmed.split('/')) {
                    if (part.isEmpty() || part == ".") continue
                    if (part == "..") {
                        if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                    } else {
                        parts.add(part)
                    }
                }
                parts.joinToString("/")
            }
    }

    private fun match(entry: String, byPath: Map<String, String>, byName: Map<String, List<String>>): String? =
        byPath[entry] ?: byName[entry.substringAfterLast('/')]?.singleOrNull()
}
