// animated cover cache and lookup delegated solely to installed .mochypck canvas providers; zero built-in online sources

package com.mochyy.mochymusic.ui.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.mochyy.mochymusic.constants.CanvasOrder
import com.mochyy.mochymusic.constants.CanvasOrderKey
import com.mochyy.mochymusic.constants.CanvasSourcesKey
import com.mochyy.mochymusic.modules.graph.AppRoutes
import com.mochyy.mochymusic.modules.graph.GraphMigration
import com.mochyy.mochymusic.modules.graph.Slot
import com.mochyy.mochymusic.modules.graph.SlotItems
import com.mochyy.mochymusic.constants.KeepCanvasesKey
import com.mochyy.mochymusic.constants.SpotifyCanvasKey
import com.mochyy.mochymusic.extensions.toEnum
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.catalog.CanvasArtwork
import com.mochyy.mochymusic.utils.dataStore
import com.mochyy.mochymusic.utils.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object PlayerCanvasPlayback {
    var playingSide by mutableIntStateOf(0)
        private set
    private var owner: Any? = null

    fun report(owner: Any, side: Int) {
        if (side > 0) {
            this.owner = owner
            playingSide = side
        } else if (this.owner === owner) {
            this.owner = null
            playingSide = 0
        }
    }
}

object CanvasArtworkPlaybackCache {
    private const val defaultMaxSize = 256
    private val map = LinkedHashMap<String, CanvasArtwork>(defaultMaxSize, 0.75f, true)
    @Volatile private var maxSize = defaultMaxSize

    @Synchronized
    fun get(mediaId: String): CanvasArtwork? = if (maxSize <= 0) null else map[mediaId]

    @Synchronized
    fun put(mediaId: String, artwork: CanvasArtwork) {
        val limit = maxSize
        if (limit <= 0 || mediaId.isBlank()) return
        map[mediaId] = artwork
        while (map.size > limit) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else break
        }
    }

    @Synchronized
    fun clear() {
        map.clear()
    }

    @Synchronized
    fun setMaxSize(value: Int) {
        maxSize = value.coerceAtLeast(0)
        if (maxSize == 0) {
            map.clear()
            return
        }
        while (map.size > maxSize) {
            val it = map.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            } else break
        }
    }
}

/** the canvas sources in the app graph's order, paused ones left out; empty when canvas is unplugged */
internal fun canvasSources(context: Context): List<String> {
    if (!AppRoutes.isLive(Slot.Canvas)) return emptyList()
    val saved = context.dataStore[CanvasSourcesKey]?.split(',')?.map { it.trim() }?.filter { it in SlotItems.CanvasSources }
    // before the graph's first start the old six-way order and the spotify switch still decide
    val order = saved ?: context.dataStore[CanvasOrderKey].toEnum(CanvasOrder.APPLE_TIDAL_SPOTIFY).sources.map(GraphMigration::canvasKeyOf)
        .filter { it != SlotItems.CanvasSpotify || context.dataStore.get(SpotifyCanvasKey, false) }
    return (order + SlotItems.CanvasSources.filter { saved != null && it !in order }).distinct().filterNot { AppRoutes.isPaused(Slot.Canvas, it) }
}

// animated covers came from online sources; mochy is local-only now, so there is nothing to look up
@Suppress("UNUSED_PARAMETER")
internal suspend fun findCanvas(
    context: Context,
    title: String,
    artist: String,
    album: String? = null,
    storefront: String = "us",
    durationSec: Int? = null,
): CanvasArtwork? = null

internal suspend fun findCanvasCached(context: Context, mediaId: String, title: String, artist: String, durationSec: Int?): CanvasArtwork? {
    CanvasArtworkPlaybackCache.get(mediaId)?.let { return it }
    val (cleanTitle, cleanArtist) = withContext(Dispatchers.Default) { normalizeCanvasSongTitle(title) to normalizeCanvasArtistName(artist) }
    if (cleanTitle.length < 2 || cleanArtist.length < 2) return null
    return findCanvas(context, cleanTitle, cleanArtist, durationSec = durationSec)?.also { CanvasArtworkPlaybackCache.put(mediaId, it) }
}

internal fun normalizeCanvasSongTitle(raw: String): String {
    val stripped = raw
        .replace(Regex("\\s*\\[[^]]*]"), "")
        .replace(Regex("\\s*\\((?:feat\\.?|ft\\.?|featuring|with)\\b[^)]*\\)", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*\\((?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)[^)]*\\)", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*-\\s*(?:official\\s*)?(?:music\\s*)?(?:video|mv|lyrics?|audio|visualizer|live|remaster(?:ed)?|version|edit|mix|remix)\\b.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    return stripped.trim('-').replace(Regex("\\s+"), " ").trim()
}

internal fun normalizeCanvasArtistName(raw: String): String {
    val first = raw
        .split(Regex("(?:\\s*,\\s*|\\s*&\\s*|\\s+×\\s+|\\s+x\\s+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)", RegexOption.IGNORE_CASE), limit = 2)
        .firstOrNull().orEmpty()
    return first.replace(Regex("\\s+"), " ").trim()
}

// apple now bakes .jpg into some templates (artist name logos), and a jpg logo comes back on a white box instead of see-through
private val BakedArtworkFormat = Regex("""(\d+x\d+(?:bb|sr|cc)(?:-\d+)?)\.(jpg|png|webp)$""")

/** rewrites an apple music artwork template url to a requested pixel size; pure string helper */
fun appleArtworkUrl(template: String, width: Int, height: Int, format: String = "jpg"): String =
    template
        .replace("{w}", width.toString())
        .replace("{h}", height.toString())
        .replace("{f}", format)
        .replace("{c}", "bb")
        .replace(BakedArtworkFormat, "$1.$format")
