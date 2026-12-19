// YouTubeCaptionTranslation.kt

package com.mochyy.mochymusic.lyrics

import android.os.SystemClock
import android.util.LruCache
import com.mochyy.mochymusic.utils.OfflineMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

// a video's own uploaded translation, used as the lyrics translation and timed to the lyrics through the video's other captions
object YouTubeCaptionTranslation {

    class Request(
        val songId: String,
        val title: String,
        val artist: String,
        // the track is the video itself, so no search is needed to find it
        val isVideo: Boolean,
        val lines: List<LyricsEntry>,
        val targetLanguage: String,
        // where the song sits inside a separate music video, by listening to both, for when its captions can't be lined up with the lyrics
        val matchAudio: (suspend (videoId: String) -> SongVideoMap?)? = null,
    )

    // what a stored youtube translation is filed under, kept apart from google's and the ai's
    fun storedLanguageTag(targetLanguage: String): String = "yt:$targetLanguage"

    private class Found(val lines: List<String?>?, val atMs: Long = SystemClock.elapsedRealtime())

    private val results = LruCache<String, Found>(24)
    private val inFlight = HashMap<String, Deferred<List<String?>?>>()
    // its own scope, so the translate sheet closing doesn't cancel a lookup the lyrics are also waiting on
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // the translation for each of the request's lines (null where a line has none), or null when youtube has nothing to offer
    suspend fun translate(request: Request): List<String?>? {
        if (OfflineMode.isOn || request.lines.isEmpty() || request.targetLanguage.isBlank()) return null
        val key = keyOf(request)
        results.get(key)?.let { found ->
            // nothing found is asked again after a while, it may only have been a dropped connection
            if (found.lines != null || SystemClock.elapsedRealtime() - found.atMs < MissRetryMs) return found.lines
        }
        val job = synchronized(inFlight) {
            inFlight[key] ?: scope.async {
                try {
                    // a failed lookup only means no youtube translation; the lyrics then translate the usual way
                    runCatching { lookUp(request) }.getOrNull().also { results.put(key, Found(it)) }
                } finally {
                    synchronized(inFlight) { inFlight.remove(key) }
                }
            }.also { inFlight[key] = it }
        }
        return job.await()
    }

    // youtube's captions were online; a local-only player has none to offer, so lyrics translate the usual way
    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    private suspend fun lookUp(request: Request): List<String?>? = null

    @Suppress("UNUSED_PARAMETER", "RedundantSuspendModifier")
    suspend fun availableTargets(songId: String, title: String, artist: String, isVideo: Boolean, lines: List<LyricsEntry>, targets: List<String>): Set<String> =
        emptySet()

    // the language the lyrics are written in, as google translate codes; empty when it can't be told
    private fun songLanguages(lines: List<LyricsEntry>): Set<String> {
        val text = lines.joinToString("\n") { it.text }
        return when (LyricsUtils.lyricsScript(text)) {
            LyricsUtils.Script.KANA -> setOf("ja")
            LyricsUtils.Script.HANGUL -> setOf("ko")
            LyricsUtils.Script.HAN -> setOf("zh-CN", "zh-TW")
            LyricsUtils.Script.LATIN -> LyricsUtils.latinLanguage(text)?.substringBefore('-')?.let(::setOf).orEmpty()
            else -> emptySet()
        }
    }

    private val WholeVideo = SongVideoMap(listOf(SongVideoMap.Run(0L, Long.MAX_VALUE, 0L)))

    private fun keyOf(request: Request): String {
        val linesHash = request.lines.fold(17) { hash, line -> 31 * hash + (line.time.hashCode() * 31 + line.text.hashCode()) }
        return "${request.songId}|${request.targetLanguage}|$linesHash"
    }

    private const val MissRetryMs = 5 * 60_000L
}
