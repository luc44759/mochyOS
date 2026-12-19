// artist image cache; mochy is local-only, so an artist only has the picture its own files gave it

package com.mochyy.mochymusic.utils

import com.mochyy.mochymusic.db.entities.ArtistEntity
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object ArtistImageResolver {
    private val memoryCache = ConcurrentHashMap<String, String>()

    suspend fun resolveThumbnail(artist: ArtistEntity): String? {
        val normalizedName = artist.name.trim()
        if (normalizedName.isBlank()) return null

        val key = "${artist.id}:${normalizedName.lowercase(Locale.ROOT)}"
        memoryCache[key]?.let { return it }

        val resolved = artist.thumbnailUrl
        if (!resolved.isNullOrBlank()) {
            memoryCache[key] = resolved
        }
        return resolved
    }

    fun clearCache() {
        memoryCache.clear()
    }
}
