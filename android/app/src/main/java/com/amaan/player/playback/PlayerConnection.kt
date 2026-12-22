package com.amaan.player.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.amaan.player.data.TrackEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Application-scoped bridge between the Compose UI and [PlaybackService].
 * Connects a Media3 [MediaController] asynchronously and exposes playback state as StateFlows.
 */
class PlayerConnection(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Only touched on the main thread.
    private var controller: MediaController? = null
    private var connecting = false
    private var pendingAction: ((MediaController) -> Unit)? = null
    private var tickerJob: Job? = null

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /** Exposed for PlayerView (video surface) binding. */
    private val _controllerFlow = MutableStateFlow<MediaController?>(null)
    val controllerFlow: StateFlow<MediaController?> = _controllerFlow.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _currentTrackId = MutableStateFlow<String?>(null)
    val currentTrackId: StateFlow<String?> = _currentTrackId.asStateFlow()

    private val _currentTitle = MutableStateFlow("")
    val currentTitle: StateFlow<String> = _currentTitle.asStateFlow()

    private val _currentArtist = MutableStateFlow("")
    val currentArtist: StateFlow<String> = _currentArtist.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _bufferedMs = MutableStateFlow(0L)
    val bufferedMs: StateFlow<Long> = _bufferedMs.asStateFlow()

    private val _shuffleEnabled = MutableStateFlow(false)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _hasNext = MutableStateFlow(false)
    val hasNext: StateFlow<Boolean> = _hasNext.asStateFlow()

    private val _hasPrevious = MutableStateFlow(false)
    val hasPrevious: StateFlow<Boolean> = _hasPrevious.asStateFlow()

    private val _volume = MutableStateFlow(1f)
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _playbackState = MutableStateFlow(Player.STATE_IDLE)
    val playbackState: StateFlow<Int> = _playbackState.asStateFlow()

    private val _hasMedia = MutableStateFlow(false)
    val hasMedia: StateFlow<Boolean> = _hasMedia.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            syncAll(player)
        }
    }

    // ---- connection ----------------------------------------------------------------------------

    fun connect() {
        if (controller != null || connecting) return
        connecting = true
        val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
        val future = MediaController.Builder(appContext, token).buildAsync()
        future.addListener(
            {
                try {
                    val resolved = future.get()
                    controller = resolved
                    connecting = false
                    resolved.addListener(listener)
                    syncAll(resolved)
                    _controllerFlow.value = resolved
                    _connected.value = true
                    startTicker()
                    val action = pendingAction
                    pendingAction = null
                    action?.invoke(resolved)
                } catch (e: Exception) {
                    connecting = false
                    Log.w(TAG, "Unable to connect to PlaybackService", e)
                }
            },
            ContextCompat.getMainExecutor(appContext),
        )
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                controller?.let { syncProgress(it) }
                delay(250L)
            }
        }
    }

    private fun syncAll(player: Player) {
        _isPlaying.value = player.isPlaying
        _currentTrackId.value = player.currentMediaItem?.mediaId
        _currentTitle.value = player.mediaMetadata.title?.toString().orEmpty()
        _currentArtist.value = player.mediaMetadata.artist?.toString().orEmpty()
        _shuffleEnabled.value = player.shuffleModeEnabled
        _repeatMode.value = player.repeatMode
        _hasNext.value = player.hasNextMediaItem()
        _hasPrevious.value = player.hasPreviousMediaItem()
        _volume.value = player.volume
        _playbackState.value = player.playbackState
        _hasMedia.value = player.mediaItemCount > 0 && player.currentMediaItem != null
        syncProgress(player)
    }

    private fun syncProgress(player: Player) {
        _positionMs.value = player.currentPosition.coerceAtLeast(0L)
        val duration = player.duration
        _durationMs.value = if (duration == C.TIME_UNSET || duration < 0L) 0L else duration
        val buffered = player.bufferedPosition
        _bufferedMs.value = if (buffered < 0L) 0L else buffered
        _hasNext.value = player.hasNextMediaItem()
        _hasPrevious.value = player.hasPreviousMediaItem()
        _playbackState.value = player.playbackState
    }

    private fun runOrQueue(block: (MediaController) -> Unit) {
        val current = controller
        if (current != null) {
            block(current)
        } else {
            pendingAction = block
            connect()
        }
    }

    // ---- queue control -------------------------------------------------------------------------

    /**
     * Replaces the playback queue with [tracks] (local content:// URIs) and starts playing at
     * [startIndex]. Artwork bytes are read from the persisted cover files off the main thread.
     */
    fun playQueue(tracks: List<TrackEntity>, startIndex: Int, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        val index = startIndex.coerceIn(0, tracks.lastIndex)
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                tracks.map { track ->
                    val metadataBuilder = MediaMetadata.Builder()
                        .setTitle(track.title)
                        .setArtist(track.artist)
                        .setAlbumTitle(track.album)
                        .setGenre(track.genre)
                    val artwork = track.coverPath?.let { path ->
                        runCatching { File(path).readBytes() }.getOrNull()
                    }
                    if (artwork != null && artwork.isNotEmpty()) {
                        metadataBuilder.setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    }
                    MediaItem.Builder()
                        .setMediaId(track.id)
                        .setUri(Uri.parse(track.uri))
                        .setMediaMetadata(metadataBuilder.build())
                        .build()
                }
            }
            runOrQueue { c ->
                c.setMediaItems(items, index, 0L)
                c.setShuffleModeEnabled(shuffle)
                c.setRepeatMode(Player.REPEAT_MODE_OFF)
                c.prepare()
                c.play()
            }
        }
    }

    fun togglePlayPause() = runOrQueue { c ->
        when {
            c.mediaItemCount == 0 -> {
                // Nothing loaded — nothing to toggle.
            }
            c.playbackState == Player.STATE_IDLE || c.playbackState == Player.STATE_ENDED -> {
                c.prepare()
                c.play()
            }
            c.isPlaying -> c.pause()
            else -> c.play()
        }
    }

    fun next() = runOrQueue { c ->
        val count = c.mediaItemCount
        if (count == 0) return@runOrQueue
        if (c.hasNextMediaItem()) {
            c.seekToNextMediaItem()
        } else if (c.repeatMode == Player.REPEAT_MODE_ALL) {
            c.seekTo(0, 0L)
        }
    }

    fun previous() = runOrQueue { c ->
        val count = c.mediaItemCount
        if (count == 0) return@runOrQueue
        when {
            c.currentPosition > RESTART_THRESHOLD_MS -> c.seekTo(0L)
            c.hasPreviousMediaItem() -> c.seekToPreviousMediaItem()
            c.repeatMode == Player.REPEAT_MODE_ALL -> c.seekTo(count - 1, 0L)
            else -> c.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) = runOrQueue { c ->
        if (c.mediaItemCount > 0) c.seekTo(positionMs.coerceAtLeast(0L))
    }

    fun seekToFraction(fraction: Float) = runOrQueue { c ->
        val duration = c.duration
        if (c.mediaItemCount > 0 && duration != C.TIME_UNSET && duration > 0L) {
            c.seekTo((duration * fraction.coerceIn(0f, 1f)).toLong())
        }
    }

    fun toggleShuffle() = runOrQueue { c -> c.setShuffleModeEnabled(!c.shuffleModeEnabled) }

    fun cycleRepeat() = runOrQueue { c ->
        val next = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        c.setRepeatMode(next)
    }

    fun setVolume(volume: Float) = runOrQueue { c -> c.setVolume(volume.coerceIn(0f, 1f)) }

    companion object {
        private const val TAG = "PlayerConnection"
        private const val RESTART_THRESHOLD_MS = 3_000L
    }
}
