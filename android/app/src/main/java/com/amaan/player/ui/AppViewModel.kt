package com.amaan.player.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.amaan.player.PlayerApp
import com.amaan.player.core.Override
import com.amaan.player.data.MusicRepository
import com.amaan.player.data.TrackEdit
import com.amaan.player.data.TrackEntity
import com.amaan.player.playback.PlayerConnection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class ImportProgress(val done: Int, val total: Int)

class AppViewModel(
    private val repo: MusicRepository,
    val connection: PlayerConnection,
) : ViewModel() {

    // All library data is small, so keep the Room flows hot for the lifetime of the ViewModel.
    private fun <T> Flow<T>.state(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.Eagerly, initial)

    private val _ready = MutableStateFlow(false)

    /** True once defaults are seeded and the initial materialization has run. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    init {
        viewModelScope.launch {
            repo.ensureInitialized()
            _ready.value = true
        }
    }

    val tracks: StateFlow<List<TrackEntity>> = repo.tracks.state(emptyList())
    val playlists = repo.playlists.state(emptyList())
    val playlistEntries = repo.playlistEntries.state(emptyList())
    val rules = repo.rules.state(emptyList())
    val autoMembers = repo.autoMembers.state(emptyList())
    val overrides = repo.overrides.state(emptyList())
    val history = repo.history.state(emptyList())
    val combinedEnabled = repo.combinedEnabled.state(false)
    val warnings = repo.warnings.state(emptyList())

    /** Non-null while an import is running. */
    private val _importProgress = MutableStateFlow<ImportProgress?>(null)
    val importProgress: StateFlow<ImportProgress?> = _importProgress.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val messages = _messages.asSharedFlow()

    // ---- library -------------------------------------------------------------------------------

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _importProgress.value = ImportProgress(0, uris.size)
            val summary = repo.importUris(uris) { done, total ->
                _importProgress.value = ImportProgress(done, total)
            }
            _importProgress.value = null
            val parts = buildList {
                add("Added ${summary.added} track${if (summary.added == 1) "" else "s"}")
                if (summary.duplicates > 0) add("${summary.duplicates} duplicate${if (summary.duplicates == 1) "" else "s"} skipped")
                if (summary.failed > 0) add("${summary.failed} failed")
            }
            _messages.tryEmit(parts.joinToString(" · "))
        }
    }

    fun toggleFavorite(trackId: String) {
        viewModelScope.launch { repo.toggleFavorite(trackId) }
    }

    fun updateTrack(trackId: String, edit: TrackEdit) {
        viewModelScope.launch {
            repo.updateTrack(trackId, edit)
            _messages.tryEmit("Track updated · playlists recomputed")
        }
    }

    fun deleteTrack(trackId: String) {
        viewModelScope.launch {
            repo.deleteTrack(trackId)
            _messages.tryEmit("Track deleted")
        }
    }

    // ---- manual playlists ----------------------------------------------------------------------

    fun createPlaylist(name: String) {
        viewModelScope.launch { repo.createPlaylist(name) }
    }

    fun createPlaylistAndAdd(name: String, trackIds: List<String>) {
        viewModelScope.launch {
            val id = repo.createPlaylist(name)
            repo.addTracksToPlaylist(id, trackIds)
            _messages.tryEmit("Created playlist and added ${trackIds.size} track${if (trackIds.size == 1) "" else "s"}")
        }
    }

    fun renamePlaylist(playlistId: String, name: String) {
        viewModelScope.launch { repo.renamePlaylist(playlistId, name) }
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch {
            repo.deletePlaylist(playlistId)
            _messages.tryEmit("Playlist deleted")
        }
    }

    fun addTracksToPlaylist(playlistId: String, trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            val added = repo.addTracksToPlaylist(playlistId, trackIds)
            _messages.tryEmit("Added $added track${if (added == 1) "" else "s"} to playlist")
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch { repo.removeTrackFromPlaylist(playlistId, trackId) }
    }

    fun moveTrackInPlaylist(playlistId: String, trackId: String, direction: Int) {
        viewModelScope.launch { repo.moveTrackInPlaylist(playlistId, trackId, direction) }
    }

    // ---- rules / pins / settings ---------------------------------------------------------------

    fun setRuleEnabled(ruleId: String, enabled: Boolean) {
        viewModelScope.launch { repo.setRuleEnabled(ruleId, enabled) }
    }

    fun setCombinedEnabled(enabled: Boolean) {
        viewModelScope.launch { repo.setCombinedPlaylistsEnabled(enabled) }
    }

    fun pinTrack(playlistId: String, trackId: String, mode: String) {
        viewModelScope.launch {
            repo.pinTrack(playlistId, trackId, mode)
            _messages.tryEmit(if (mode == Override.MODE_INCLUDE) "Pinned in playlist" else "Pinned out of playlist")
        }
    }

    fun pinTracks(playlistId: String, trackIds: List<String>, mode: String) {
        if (trackIds.isEmpty()) return
        viewModelScope.launch {
            repo.pinTracks(playlistId, trackIds, mode)
            val count = trackIds.size
            val noun = "track${if (count == 1) "" else "s"}"
            _messages.tryEmit(
                if (mode == Override.MODE_INCLUDE) "Pinned $count $noun in playlist"
                else "Pinned $count $noun out of playlist"
            )
        }
    }

    fun removeOverride(playlistId: String, trackId: String) {
        viewModelScope.launch {
            repo.removeOverride(playlistId, trackId)
            _messages.tryEmit("Pin removed · back to rule-driven membership")
        }
    }

    // ---- history -------------------------------------------------------------------------------

    fun clearHistory() {
        viewModelScope.launch {
            repo.clearHistory()
            _messages.tryEmit("History cleared")
        }
    }

    // ---- playback ------------------------------------------------------------------------------

    fun playQueue(tracks: List<TrackEntity>, startIndex: Int, shuffle: Boolean = false) {
        connection.playQueue(tracks, startIndex, shuffle)
    }

    companion object {
        fun factory(app: PlayerApp): ViewModelProvider.Factory = viewModelFactory {
            initializer { AppViewModel(app.repository, app.playerConnection) }
        }
    }
}
