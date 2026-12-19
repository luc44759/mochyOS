// PlayerConnection.kt

package com.mochyy.mochymusic.playback

import android.content.Context
import com.mochyy.mochymusic.ui.component.TopToaster
import com.mochyy.mochymusic.R
import androidx.compose.runtime.Stable
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
import androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.media3.common.Player.STATE_ENDED
import androidx.media3.common.Timeline
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.mochyy.mochymusic.db.MusicDatabase
import com.mochyy.mochymusic.extensions.currentMetadata
import com.mochyy.mochymusic.lyrics.LyricsUtils
import com.mochyy.mochymusic.lyrics.VideoLyricsSync
import com.mochyy.mochymusic.extensions.getCurrentQueueIndex
import com.mochyy.mochymusic.extensions.getQueueWindows
import com.mochyy.mochymusic.extensions.isAutoplay
import com.mochyy.mochymusic.extensions.isManualQueued
import com.mochyy.mochymusic.extensions.withAutoplay
import com.mochyy.mochymusic.extensions.metadata
import com.mochyy.mochymusic.models.MediaMetadata
import com.mochyy.mochymusic.songedit.SongEdits
import com.mochyy.mochymusic.playback.MusicService.MusicBinder
import com.mochyy.mochymusic.extensions.toggleRepeatMode
import com.mochyy.mochymusic.playback.queues.Queue
import com.mochyy.mochymusic.utils.AiMusicFilter
import com.mochyy.mochymusic.utils.NotRecommended
import com.mochyy.mochymusic.utils.reportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import timber.log.Timber

@Stable
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerConnection(
    val context: Context,
    binder: MusicBinder,
    val database: MusicDatabase,
    parentScope: CoroutineScope,
) : Player.Listener {
    private companion object {
        private const val TAG = "PlayerConnection"
        private const val PLAYER_INIT_TIMEOUT_MS = 5000L
        private const val VideoLyricsSyncDelayMs = 1_500L
    }

    // its own job under the parent's, so dispose() can stop the pollers and flows this connection started
    val scope: CoroutineScope =
        CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    val service = binder.service
    // mainactivity turns this off while the app is hidden, the poll and lyric warmers below rest then instead of working for nobody
    val isUiVisible = MutableStateFlow(true)
    private val playerReadinessFlow = service.isPlayerReady

    private fun getPlayerSafe(): ExoPlayer {
        return try {
            if (!playerReadinessFlow.value) {
                Timber.tag(TAG).w("Player accessed before service initialization complete; returning best-effort reference")
            }
            service.player
        } catch (e: UninitializedPropertyAccessException) {
            Timber.tag(TAG).e(e, "Fatal: player property accessed but not initialized")
            throw IllegalStateException("MusicService.player not initialized; possible race condition in service startup", e)
        }
    }

    val player: ExoPlayer
        get() = getPlayerSafe()

    private val isPlayerInitialized = MutableStateFlow(service.isPlayerReady.value)

    val playbackState: MutableStateFlow<Int>
    private val playWhenReady: MutableStateFlow<Boolean>
    val isPlaying: kotlinx.coroutines.flow.StateFlow<Boolean>

    init {
        Timber.tag(TAG).d("PlayerConnection init: playerReady=${playerReadinessFlow.value}")

        val initialState = try {
            val initialPlayer = getPlayerSafe()
            Triple(initialPlayer.playbackState, initialPlayer.playWhenReady,
                   initialPlayer.playWhenReady && initialPlayer.playbackState != STATE_ENDED)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during PlayerConnection initialization, using defaults")
            Triple(Player.STATE_IDLE, false, false)
        }

        playbackState = MutableStateFlow(initialState.first)
        playWhenReady = MutableStateFlow(initialState.second)
        // a pause or play fade shows what you pressed straight away, not when the player catches up
        // eager, so a stand-in with no screen watching it still answers a paired device with what's true now
        isPlaying = combine(playbackState, playWhenReady, service.transport.playIntent) { state, ready, intent ->
            (intent ?: ready) && state != STATE_ENDED
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            initialState.third
        )

        scope.launch {
            playerReadinessFlow.collect { ready ->
                isPlayerInitialized.value = ready
                if (ready) {
                    Timber.tag(TAG).d("Service player initialization detected by PlayerConnection")
                }
            }
        }

        Timber.tag(TAG).d("PlayerConnection state flows initialized successfully")
    }

    val isEffectivelyPlaying = isPlaying.stateIn(
        scope,
        SharingStarted.Lazily,
        player.playbackState != STATE_ENDED && player.playWhenReady
    )

    val effectivePlaybackState: StateFlow<Int> = playbackState

    /** Current playback position in ms. */
    val effectivePositionMs: Long
        get() {
            // a pause fade keeps the song playing under it and rewinds after: show where it will land
            service.transport.pauseAnchor?.let { return it }
            return attachedPlayer?.currentPosition?.coerceAtLeast(0L) ?: 0L
        }

    /** Current track duration in ms. */
    val effectiveDurationMs: Long
        get() {
            val localDur = attachedPlayer?.duration ?: C.TIME_UNSET
            if (localDur != C.TIME_UNSET && localDur > 0L) return localDur
            return (mediaMetadata.value?.duration?.toLong()?.times(1000L) ?: 0L).coerceAtLeast(0L)
        }

    /** Whether playback is actively advancing right now (not paused, not buffering). */
    val isEffectivelyPlayingNow: Boolean
        get() {
            // a pause fade is the pause already happening: the bar holds at the point it will rewind to
            return attachedPlayer?.isPlaying == true && service.transport.pauseAnchor == null
        }

    val effectivePlaybackSpeed: Float
        get() {
            return attachedPlayer?.playbackParameters?.speed ?: 1f
        }

    // the queue's own copy of the playing song, before the hand edits from its edit sheet go over it
    @Volatile private var queueMetadata: MediaMetadata? = player.currentMetadata
    val mediaMetadata = MutableStateFlow(queueMetadata?.let(SongEdits::applyTo))

    init {
        // a song edited while it's already in the queue shows the edit straight away
        scope.launch { SongEdits.all.collect { publishMetadata() } }
    }

    // this phone's own song with its hand edits
    val localMetadata: MediaMetadata? get() = queueMetadata?.let(SongEdits::applyTo)

    private fun showMetadata(metadata: MediaMetadata?) {
        queueMetadata = metadata
        publishMetadata()
    }

    // what the player shows: the queue's song with any hand edits applied
    private fun publishMetadata() {
        mediaMetadata.value = queueMetadata?.let(SongEdits::applyTo)
    }

    // share one room observer per song id across all player ui collectors instead of duplicating 5-table joins
    private val currentMediaId = mediaMetadata
        .map { it?.id }
        .distinctUntilChanged()

    val currentSong: StateFlow<com.mochyy.mochymusic.db.entities.Song?> = currentMediaId
        .flatMapLatest { id -> database.song(id) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), null)

    val lyricsOffsetMs: StateFlow<Int> = currentSong
        .map { it?.song?.lyricsOffset ?: 0 }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), 0)

    val currentLyrics: StateFlow<com.mochyy.mochymusic.db.entities.LyricsEntity?> = currentMediaId
        .flatMapLatest { id -> database.lyrics(id) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), null)

    init {
        // parse off the main thread only while the ui is visible, so background song changes stay quiet
        scope.launch(kotlinx.coroutines.Dispatchers.Default) {
            isUiVisible
                .flatMapLatest { visible ->
                    if (visible) currentLyrics.map { it?.lyrics }.distinctUntilChanged() else kotlinx.coroutines.flow.emptyFlow()
                }
                .collect(LyricsUtils::warmParsedLyrics)
        }
        // a music video shows its lyrics straight away, then they move onto the video's own timing once it's been listened to
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            isUiVisible
                .flatMapLatest { visible ->
                    if (visible) combine(mediaMetadata, currentLyrics) { metadata, lyrics -> metadata to lyrics }.distinctUntilChanged()
                    else kotlinx.coroutines.flow.emptyFlow()
                }
                .collectLatest { (metadata, lyrics) ->
                    if (metadata == null || lyrics == null) return@collectLatest
                    // a song skipped straight past never asks youtube anything
                    delay(VideoLyricsSyncDelayMs)
                    runCatching {
                        VideoLyricsSync.syncIfNeeded(context, database, metadata, lyrics) { albumSongId ->
                            service.matchSongToVideo(albumSongId, metadata.id)
                        }
                    }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else reportException(it) }
                }
        }
    }
    val currentFormat: StateFlow<com.mochyy.mochymusic.db.entities.FormatEntity?> = currentMediaId
        .flatMapLatest { id -> database.format(id) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), null)

    // what the song is playing as for the format badge, the service's facts with youtube's record of its format filling in until the decoder has it, unless a module plays it whose stream that record doesn't describe
    fun streamFacts(mediaId: String): kotlinx.coroutines.flow.Flow<StreamFacts?> =
        combine(
            service.streamFacts.map { it[mediaId] }.distinctUntilChanged(),
            database.format(mediaId),
        ) { live, format ->
            val recorded = format?.takeIf { live?.fromModule != true }?.let(StreamFacts::of)
            when {
                live == null -> recorded
                recorded == null -> live
                else -> live.copy(codec = live.codec ?: recorded.codec, sampleRate = live.sampleRate ?: recorded.sampleRate)
            }
        }.distinctUntilChanged()

    val queueTitle = MutableStateFlow<String?>(null)
    val queueMoodChips get() = service.queueMoodChips
    val queueMoodLoading get() = service.queueMoodLoading
    val queueWindows = MutableStateFlow<List<Timeline.Window>>(emptyList())
    val currentMediaItemIndex = MutableStateFlow(-1)
    val currentWindowIndex = MutableStateFlow(-1)

    // the queue's items and the current song's position in them published as one value from the same player callback, they used to arrive separately and a reader pairing them saw the new index against the old list for a frame
    val queueSnapshot = MutableStateFlow(com.mochyy.mochymusic.ui.player.models.QueueState())
    // reuse snapshot items instead of mapping a second copy of the whole queue
    val queueItems: kotlinx.coroutines.flow.StateFlow<List<com.mochyy.mochymusic.ui.player.models.QueueItemData>> = queueSnapshot
        .map { it.items }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000L), emptyList())
    private var snapshotWindows: List<Timeline.Window>? = null
    private var snapshotItems: List<com.mochyy.mochymusic.ui.player.models.QueueItemData> = emptyList()

    private fun toQueueItem(window: Timeline.Window): com.mochyy.mochymusic.ui.player.models.QueueItemData {
        val mediaItem = window.mediaItem
        return com.mochyy.mochymusic.ui.player.models.QueueItemData(
            uid = window.uid.hashCode(),
            mediaId = mediaItem.mediaId,
            title = mediaItem.mediaMetadata.title?.toString() ?: "",
            artist = mediaItem.mediaMetadata.artist?.toString() ?: "",
            artworkUri = mediaItem.mediaMetadata.artworkUri,
            duration = window.durationMs,
            isAutoplay = mediaItem.isAutoplay,
            isManual = mediaItem.isManualQueued,
        )
    }

    private fun publishQueueSnapshot() {
        val windows = queueWindows.value
        // A song change moves the index but not the list: only remap when the windows changed.
        if (windows !== snapshotWindows) {
            snapshotItems = windows.map(::toQueueItem)
            snapshotWindows = windows
        }
        queueSnapshot.value = com.mochyy.mochymusic.ui.player.models.QueueState(
            items = snapshotItems,
            currentIndex = currentWindowIndex.value,
            title = queueTitle.value.orEmpty(),
        )
    }

    // nudged by player callbacks so the position poller sleeps with zero wakeups while paused
    private val progressNudge = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    val progressState: kotlinx.coroutines.flow.StateFlow<com.mochyy.mochymusic.ui.player.models.ProgressState> =
        kotlinx.coroutines.flow.callbackFlow {
            while (true) {
                isUiVisible.first { it }
                var moving = false
                try {
                    run {
                        val p = attachedPlayer
                        if (p != null) {
                            // held at the pause fade's anchor, so the bar doesn't run ahead of the pause
                            val anchor = service.transport.pauseAnchor
                            val position = anchor ?: p.currentPosition.coerceAtLeast(0L)
                            val duration = p.duration.coerceAtLeast(0L)
                            moving = anchor == null && (p.isPlaying || p.playbackState == Player.STATE_BUFFERING)
                            trySend(
                                com.mochyy.mochymusic.ui.player.models.ProgressState(
                                    position = position,
                                    duration = duration,
                                    percentage = if (duration > 0L) position.toFloat() / duration else 0f,
                                )
                            )
                        }
                    }
                } catch (_: Exception) {}
                if (moving) {
                    kotlinx.coroutines.delay(66L)
                } else {
                    progressNudge.first()
                }
            }
        }.distinctUntilChanged().stateIn(
            scope,
            SharingStarted.WhileSubscribed(5_000L),
            com.mochyy.mochymusic.ui.player.models.ProgressState(),
        )

    val shuffleModeEnabled = MutableStateFlow(false)
    val repeatMode = MutableStateFlow(REPEAT_MODE_OFF)

    val canSkipPrevious = MutableStateFlow(true)
    val canSkipNext = MutableStateFlow(true)

    val error = MutableStateFlow<PlaybackException?>(null)
    val isMuted = service.isMuted

    val waitingForNetworkConnection = service.waitingForNetworkConnection

    /** A failed stream counting down to its skip, for the seek bars */
    val streamFailure = service.streamFailure

    /** Crossmix has the next song playing over the end of this one */
    val isCrossmixing = service.crossmixMixing

    /** the song is moving over to its better copy: from which codec to which, and whose */
    val qualityUpgrade: StateFlow<QualityUpgradeNotice?> get() = service.qualityUpgrade

    /** asks the player to open, then open its studio (the selector); from "Customize player" in settings */
    val studioRequests = kotlinx.coroutines.flow.MutableStateFlow(0L)

    fun requestPlayerStudio() {
        studioRequests.value = System.nanoTime()
    }

    /** Crossmix's decisions as they happen, for its test tools */
    val crossmixStatus: kotlinx.coroutines.flow.SharedFlow<String> = service.crossmixStatus

    fun testCrossmix() = service.testCrossmix()

    /** Live dual-player preview state for the Mix It Transition Editor */
    val mixItPreviewState: StateFlow<MixItPreviewState> = service.mixItPreviewState

    /** Active local playlist id bound to the current queue (for Mix It transitions), or null */
    val activePlaylistId: StateFlow<String?> = service.activePlaylistIdState

    fun startMixItPreview(
        outItem: MediaItem,
        inItem: MediaItem,
        transition: com.mochyy.mochymusic.db.entities.PlaylistTransition,
        outDurationMs: Long,
        inDurationMs: Long,
        outAnalysis: com.mochyy.mochymusic.crossmix.TrackAnalysis?,
        inAnalysis: com.mochyy.mochymusic.crossmix.TrackAnalysis?,
    ) = service.startMixItPreview(outItem, inItem, transition, outDurationMs, inDurationMs, outAnalysis, inAnalysis)

    fun stopMixItPreview() = service.stopMixItPreview()

    suspend fun analyzeTrackForMixIt(
        item: MediaItem,
        onPartial: ((com.mochyy.mochymusic.crossmix.TrackAnalysis) -> Unit)? = null,
    ): com.mochyy.mochymusic.crossmix.TrackAnalysis? =
        service.analyzeTrackForMixIt(item, onPartial)

    fun cachedTrackAnalysis(mediaId: String): com.mochyy.mochymusic.crossmix.TrackAnalysis? =
        service.cachedTrackAnalysis(mediaId)

    fun cachedTrackBpm(mediaId: String): Int? =
        service.cachedTrackBpm(mediaId)

    suspend fun fetchLyricsForMixIt(item: MediaItem): String? = service.fetchLyricsForMixIt(item)

    fun notifyMixItChanged(playlistId: String) = service.notifyMixItChanged(playlistId)

    var onSkipPrevious: (() -> Unit)? = null
    var onSkipNext: (() -> Unit)? = null

    private var attachedPlayer: Player? = null

    init {
        try {

            scope.launch {
                service.playerFlow.collect { newPlayer ->
                    if (newPlayer != null && newPlayer != attachedPlayer) {
                        updateAttachedPlayer(newPlayer)
                    }
                }
            }

            if (attachedPlayer == null && service.isPlayerReady.value) {
                 updateAttachedPlayer(player)
            }

            Timber.tag(TAG).d("PlayerConnection flow observer registered")
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to initialize PlayerConnection listener or state")

            throw e
        }
    }

    private fun updateAttachedPlayer(newPlayer: Player) {
        attachedPlayer?.removeListener(this)
        attachedPlayer = newPlayer
        newPlayer.addListener(this)

        playbackState.value = newPlayer.playbackState
        playWhenReady.value = newPlayer.playWhenReady
        showMetadata(newPlayer.currentMetadata)
        queueTitle.value = service.queueTitle
        queueWindows.value = newPlayer.getQueueWindows()
        currentWindowIndex.value = newPlayer.getCurrentQueueIndex()
        currentMediaItemIndex.value = newPlayer.currentMediaItemIndex
        shuffleModeEnabled.value = newPlayer.shuffleModeEnabled
        repeatMode.value = newPlayer.repeatMode
        publishQueueSnapshot()
        progressNudge.tryEmit(Unit)

        Timber.tag(TAG).d("Attached to new player instance: $newPlayer")
    }

    fun playQueue(queue: Queue) {
        if (!playerReadinessFlow.value) {
            Timber.tag(TAG).w("playQueue called before player ready; delegating to service")
        }
        try {
            service.playQueue(queue)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playQueue")
            throw e
        }
    }

    fun startRadioSeamlessly() {
        if (!playerReadinessFlow.value) {
            Timber.tag(TAG).w("startRadioSeamlessly called before player ready; delegating to service")
        }
        try {
            service.startRadioSeamlessly()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in startRadioSeamlessly")
            throw e
        }
    }

    fun setInfiniteQueueEnabled(enabled: Boolean) = service.setInfiniteQueueEnabled(enabled)

    fun refreshQueueMoods() = service.refreshQueueMoods()

    fun selectQueueMood(chip: com.mochyy.mochymusic.module.catalog.QueueChip) = service.selectQueueMood(chip)

    fun playNext(item: MediaItem) = playNext(listOf(item))

    fun playNext(items: List<MediaItem>) {
        try {
            service.playNext(items)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playNext")
            throw e
        }
    }

    fun addToQueue(item: MediaItem) = addToQueue(listOf(item))

    fun addToQueue(items: List<MediaItem>) {
        try {
            service.addToQueue(items)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in addToQueue")
            throw e
        }
        val first = items.firstOrNull() ?: return
        TopToaster.show(
            text = if (items.size == 1) "Added ${first.mediaMetadata.title ?: "song"} to Queue" else "Added ${items.size} songs to Queue",
            thumbnail = first.mediaMetadata.artworkUri?.toString(),
            iconRes = R.drawable.queue_music,
        )
    }

    // queue page operations, items are addressed by the uid the list was built from and looked up again at call time so a timeline change between the tap and the call cant land the action on the wrong song

    private fun mediaIndexOf(uid: Int): Int {
        val timeline = player.currentTimeline
        val window = Timeline.Window()
        for (i in 0 until timeline.windowCount) {
            if (timeline.getWindow(i, window).uid.hashCode() == uid) return i
        }
        return C.INDEX_UNSET
    }

    /** Media item indices in the order they will play, shuffle included. */
    private fun playOrder(): MutableList<Int> {
        val timeline = player.currentTimeline
        val order = ArrayList<Int>(timeline.windowCount)
        if (timeline.isEmpty) return order
        val shuffle = player.shuffleModeEnabled
        var index = timeline.getFirstWindowIndex(shuffle)
        while (index != C.INDEX_UNSET && order.size < timeline.windowCount) {
            order += index
            index = timeline.getNextWindowIndex(index, REPEAT_MODE_OFF, shuffle)
        }
        return order
    }

    // a tap in the queue is picked like a song from a list, or blended in; the uid is looked up again when the song really changes
    fun playQueueItem(uid: Int) {
        if (mediaIndexOf(uid) == C.INDEX_UNSET) return
        try {
            service.transport.pickFromQueue { mediaIndexOf(uid) }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playQueueItem")
        }
    }

    /** Moves a song to play straight after [afterUid]. */
    fun moveQueueItem(uid: Int, afterUid: Int) {
        val from = mediaIndexOf(uid)
        val after = mediaIndexOf(afterUid)
        if (from == C.INDEX_UNSET || after == C.INDEX_UNSET || from == after) return
        try {
            if (!player.shuffleModeEnabled) {
                // moveMediaItem takes the final index, counted once the song is out of the way.
                val to = if (from < after) after else after + 1
                if (to != from) player.moveMediaItem(from, to)
            } else {
                // Shuffled, the play order is the shuffle order, not the item order: reorder that.
                val order = playOrder()
                order.remove(from)
                order.add(order.indexOf(after) + 1, from)
                player.setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.currentTimeMillis()))
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in moveQueueItem")
        }
    }

    /** Takes a song out of wherever it is in the queue and puts it next, as one the user queued. */
    fun playQueueItemNext(uid: Int) {
        val index = mediaIndexOf(uid)
        if (index == C.INDEX_UNSET || index == player.currentMediaItemIndex) return
        try {
            val item = player.getMediaItemAt(index).withAutoplay(false)
            player.removeMediaItem(index)
            service.playNext(listOf(item))
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in playQueueItemNext")
        }
    }

    /** Removes songs from the queue. The one playing is never removed. */
    fun removeQueueItems(uids: Collection<Int>) {
        if (uids.isEmpty()) return
        val wanted = uids.toHashSet()
        val timeline = player.currentTimeline
        val window = Timeline.Window()
        val current = player.currentMediaItemIndex
        val indices = (0 until timeline.windowCount).filter {
            it != current && timeline.getWindow(it, window).uid.hashCode() in wanted
        }
        if (indices.isEmpty()) return
        // kept for the Undo, which puts each one back where it was
        val removed = indices.map { it to player.getMediaItemAt(it) }
        try {
            // back to front in contiguous runs, one timeline change per run instead of per song, and earlier indices stay valid while later ones go
            var end = indices.size - 1
            while (end >= 0) {
                var start = end
                while (start > 0 && indices[start - 1] == indices[start] - 1) start--
                player.removeMediaItems(indices[start], indices[end] + 1)
                end = start - 1
            }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in removeQueueItems")
            return
        }
        val first = removed.first().second
        TopToaster.show(
            text = if (removed.size == 1) "Removed ${first.mediaMetadata.title ?: "song"} from queue" else "Removed ${removed.size} songs from queue",
            thumbnail = first.mediaMetadata.artworkUri?.toString(),
            iconRes = R.drawable.queue_music,
            actionLabel = "Undo",
            onAction = {
                // ascending, so each lands at its old index once the ones before it are back
                removed.forEach { (index, item) -> player.addMediaItem(index.coerceAtMost(player.mediaItemCount), item) }
            },
        )
    }

    // the song playing now stops coming back in autoplay, radios and home, and we skip past it right away
    fun stopRecommendingCurrent() {
        val metadata = player.currentMetadata ?: return
        NotRecommended.add(metadata.id)
        seekToNext()
        TopToaster.show(
            text = context.getString(R.string.not_recommended_done),
            thumbnail = metadata.thumbnailUrl,
            iconRes = R.drawable.thumb_down,
            actionLabel = context.getString(R.string.undo),
            onAction = { NotRecommended.remove(metadata.id) },
        )
    }

    // the playing song's artists count as ai from now on, so home, radio and autoplay leave them out, and we skip past the song right away
    fun markCurrentAsAi() {
        val metadata = player.currentMetadata ?: return
        val added = AiMusicFilter.mark(metadata.artists)
        seekToNext()
        TopToaster.show(
            text = context.getString(R.string.ai_music_done, metadata.artists.joinToString { it.name }.ifBlank { metadata.title }),
            thumbnail = metadata.thumbnailUrl,
            iconRes = R.drawable.sparks,
            actionLabel = context.getString(R.string.undo),
            onAction = { AiMusicFilter.unmark(added) },
        )
    }

    fun toggleLike() {
        toggleLikeHere()
    }

    fun toggleLikeHere() {
        try {
            service.toggleLike()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in toggleLike")
        }
    }

    fun toggleShuffle() {
        player.shuffleModeEnabled = !player.shuffleModeEnabled
    }

    fun toggleRepeat() {
        player.toggleRepeatMode()
    }

    fun toggleMute() {
        service.toggleMute()
    }

    fun setMuted(muted: Boolean) {
        service.setMuted(muted)
    }

    fun toggleLibrary() {
        try {
            service.toggleLibrary()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in toggleLibrary")
        }
    }

    fun togglePlayPause() {
        togglePlayPauseHere()
    }

    fun togglePlayPauseHere() {
        try {
            service.transport.togglePlayPause()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in togglePlayPause")
        }
    }

    fun play() {
        playHere()
    }

    fun playHere() {
        try {
            service.transport.play()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in play")
        }
    }

    fun pause() {
        pauseHere()
    }

    // the player goes quiet
    fun pauseHere() {
        try {
            service.transport.pause()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in pause")
        }
    }

    fun seekTo(position: Long) {
        seekToHere(position)
    }

    fun seekToHere(position: Long) {
        try {
            service.transport.cancel()
            player.seekTo(position)
            progressNudge.tryEmit(Unit)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekTo")
        }
    }

    fun seekToNext() {
        seekToNextHere()
    }

    fun seekToNextHere() {
        try {
            service.transport.skipNext()
            onSkipNext?.invoke()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekToNext")
        }
    }

    var onRestartSong: (() -> Unit)? = null

    // how long a swipe's skip takes to change the song
    fun skipDelayMs(): Long = service.transport.skipDelayMs()

    // a swipe back: always the song before, never a restart, faded or blended like a skip
    fun skipToPreviousSong() {
        try {
            service.transport.jumpTo { player.previousMediaItemIndex }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in skipToPreviousSong")
        }
    }

    fun seekToPrevious() {
        seekToPreviousHere()
    }

    fun seekToPreviousHere() {
        try {

            val restarts = player.currentPosition > 3000 || !player.hasPreviousMediaItem()
            service.transport.skipPrevious()
            if (restarts) onRestartSong?.invoke() else onSkipPrevious?.invoke()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in seekToPrevious")
        }
    }

    override fun onPlaybackStateChanged(state: Int) {
        playbackState.value = state
        error.value = player.playerError
        progressNudge.tryEmit(Unit)
    }

    override fun onPlayWhenReadyChanged(
        newPlayWhenReady: Boolean,
        reason: Int,
    ) {
        playWhenReady.value = newPlayWhenReady
        progressNudge.tryEmit(Unit)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        progressNudge.tryEmit(Unit)
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        progressNudge.tryEmit(Unit)
    }

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) {
        showMetadata(mediaItem?.metadata)
        currentMediaItemIndex.value = player.currentMediaItemIndex
        currentWindowIndex.value = player.getCurrentQueueIndex()
        publishQueueSnapshot()
        updateCanSkipPreviousAndNext()
        progressNudge.tryEmit(Unit)
    }

    override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
        super.onTracksChanged(tracks)
        val format = player.audioFormat ?: return
        val mediaItem = player.currentMediaItem ?: return
        // online streams never need local format upsert; skip the room query right away
        if (mediaItem.metadata?.localUri == null) return
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val isLocal = database.song(mediaItem.mediaId).first()?.song?.isLocal == true
                if (isLocal) {
                    database.query {
                        upsert(
                            com.mochyy.mochymusic.db.entities.FormatEntity(
                                id = mediaItem.mediaId,
                                itag = -1,
                                mimeType = format.sampleMimeType?.split(";")?.get(0) ?: "audio/flac",
                                codecs = format.codecs ?: "",
                                bitrate = format.bitrate,
                                sampleRate = format.sampleRate,
                                contentLength = 0L,
                                loudnessDb = null,
                                perceptualLoudnessDb = null,
                                playbackUrl = null
                            )
                        )
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error updating local format entity")
            }
        }
    }

    override fun onMediaMetadataChanged(mediaMetadata: androidx.media3.common.MediaMetadata) {
        super.onMediaMetadataChanged(mediaMetadata)
        val artworkData = mediaMetadata.artworkData ?: return
        val mediaItem = player.currentMediaItem ?: return
        // online tracks already carry remote cover urls; only local files extract embedded artwork
        if (mediaItem.metadata?.localUri == null) return

        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val songEntity = database.song(mediaItem.mediaId).first() ?: return@launch
                val thumbnailUrl = songEntity.song.thumbnailUrl
                // a cover file that was cleared away counts as none, so playing the song brings it back
                if (songEntity.song.isLocal &&
                    (thumbnailUrl == null || com.mochyy.mochymusic.importer.LocalArtwork.needsRepair(context, thumbnailUrl))
                ) {
                    val newThumbnailUrl = com.mochyy.mochymusic.importer.LocalArtwork.save(context, artworkData)
                        ?: return@launch
                    database.query {
                        upsert(songEntity.song.copy(thumbnailUrl = newThumbnailUrl))
                    }
                    Timber.tag(TAG).d("Extracted local artwork to $newThumbnailUrl")

                    val currentMetadata = queueMetadata
                    if (currentMetadata?.id == mediaItem.mediaId) {
                        showMetadata(currentMetadata.copy(thumbnailUrl = newThumbnailUrl))
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error extracting local artwork")
            }
        }
    }

    override fun onTimelineChanged(
        timeline: Timeline,
        reason: Int,
    ) {
        // skip full queue window rebuild on routine source metadata updates when track order and durations match
        val prevWindows = queueWindows.value
        val curIndex = player.currentMediaItemIndex
        val curQueueIndex = player.getCurrentQueueIndex()
        val sameOrder = reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE &&
            timeline.windowCount == prevWindows.size &&
            prevWindows.isNotEmpty() &&
            !player.shuffleModeEnabled &&
            run {
                val scratch = Timeline.Window()
                var match = true
                for (i in 0 until prevWindows.size) {
                    val w = timeline.getWindow(i, scratch)
                    val old = prevWindows[i]
                    if (w.uid != old.uid || w.mediaItem.mediaId != old.mediaItem.mediaId || w.durationMs != old.durationMs) {
                        match = false
                        break
                    }
                }
                match
            }
        queueTitle.value = service.queueTitle
        currentMediaItemIndex.value = curIndex
        currentWindowIndex.value = curQueueIndex
        if (!sameOrder) {
            queueWindows.value = player.getQueueWindows()
            publishQueueSnapshot()
        } else if (queueSnapshot.value.currentIndex != curQueueIndex || queueSnapshot.value.title != queueTitle.value.orEmpty()) {
            publishQueueSnapshot()
        }
        updateCanSkipPreviousAndNext()
        progressNudge.tryEmit(Unit)
    }

    override fun onShuffleModeEnabledChanged(enabled: Boolean) {
        shuffleModeEnabled.value = enabled
        queueWindows.value = player.getQueueWindows()
        currentWindowIndex.value = player.getCurrentQueueIndex()
        publishQueueSnapshot()
        updateCanSkipPreviousAndNext()
        progressNudge.tryEmit(Unit)
    }

    override fun onRepeatModeChanged(mode: Int) {
        repeatMode.value = mode
        updateCanSkipPreviousAndNext()
    }

    override fun onPlayerErrorChanged(playbackError: PlaybackException?) {
        if (playbackError != null) {
            reportException(playbackError)
        }
        error.value = playbackError
    }

    private fun updateCanSkipPreviousAndNext() {
        if (!player.currentTimeline.isEmpty) {
            val window =
                player.currentTimeline.getWindow(player.currentMediaItemIndex, Timeline.Window())
            canSkipPrevious.value = player.isCommandAvailable(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) ||
                    !window.isLive ||
                    player.isCommandAvailable(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            canSkipNext.value = window.isLive &&
                    window.isDynamic ||
                    player.isCommandAvailable(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
        } else {
            canSkipPrevious.value = false
            canSkipNext.value = false
        }
    }

    val uiState: com.mochyy.mochymusic.ui.player.PlayerUiState by lazy { com.mochyy.mochymusic.ui.player.PlayerUiState(this) }

    fun dispose() {
        try {
            attachedPlayer?.removeListener(this)
            attachedPlayer = null
            scope.cancel()
            Timber.tag(TAG).d("PlayerConnection disposed successfully")
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error during PlayerConnection disposal")
        }
    }
}
