package com.amaan.player.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.room.withTransaction
import com.amaan.player.core.AutoPlaylistRule
import com.amaan.player.core.MAX_AUTO_PLAYLISTS
import com.amaan.player.core.RuleEngine
import com.amaan.player.core.normalizeLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ImportSummary(val added: Int, val duplicates: Int, val failed: Int)

data class TrackEdit(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val year: Int?,
    val languageRaw: String?,
)

/**
 * Single source of truth for library mutations and the auto-playlist recompute pipeline.
 *
 * Rules are the source of truth for auto playlists; `auto_playlist_members` is a derived,
 * materialized index that is rebuilt whenever tracks, rules, overrides or the combined-playlist
 * setting change.
 */
class MusicRepository(context: Context) {
    private val appContext = context.applicationContext
    private val db = AppDatabase.get(appContext)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val trackDao = db.trackDao()
    private val playlistDao = db.playlistDao()
    private val ruleDao = db.ruleDao()
    private val memberDao = db.memberDao()
    private val overrideDao = db.overrideDao()
    private val historyDao = db.historyDao()

    private val mutex = Mutex()

    // ---- observable state ----------------------------------------------------------------------

    val tracks: Flow<List<TrackEntity>> = trackDao.observeAll()
    val playlists: Flow<List<PlaylistEntity>> = playlistDao.observePlaylists()
    val playlistEntries: Flow<List<PlaylistTrackEntity>> = playlistDao.observeEntries()
    val rules: Flow<List<AutoPlaylistRuleEntity>> = ruleDao.observeAll()
    val autoMembers: Flow<List<AutoPlaylistMemberEntity>> = memberDao.observeAll()
    val overrides: Flow<List<OverrideEntity>> = overrideDao.observeAll()
    val history: Flow<List<HistoryEntity>> = historyDao.observeAll()

    private val _warnings = MutableStateFlow<List<String>>(emptyList())
    val warnings: StateFlow<List<String>> = _warnings.asStateFlow()

    private val _combinedEnabled = MutableStateFlow(prefs.getBoolean(KEY_COMBINED_ENABLED, false))
    val combinedEnabled: StateFlow<Boolean> = _combinedEnabled.asStateFlow()

    // ---- initialization ------------------------------------------------------------------------

    @Volatile
    private var seeded = false

    /** Seeds the builtin default rules on first launch and materializes memberships. */
    suspend fun ensureInitialized() {
        if (!seeded) {
            mutex.withLock {
                if (!seeded) {
                    if (ruleDao.count() == 0) {
                        val defaults = RuleEngine.createDefaultRules(0L)
                        ruleDao.insertAll(defaults.mapIndexed { index, rule -> rule.toEntity(index) })
                    }
                    seeded = true
                }
            }
        }
        recompute()
    }

    /**
     * Recompute pipeline (§4 + §5):
     * load tracks/rules/overrides -> syncGeneratedRules -> persist rule changes ->
     * computeMemberships -> replace auto_playlist_members -> update lastComputed.
     */
    suspend fun recompute() {
        mutex.withLock {
            val now = System.currentTimeMillis()
            val combined = _combinedEnabled.value
            var allWarnings: List<String> = emptyList()
            db.withTransaction {
                val trackEntities = trackDao.getAllOnce()
                val ruleEntities = ruleDao.getAllOnce()
                val coreTracks = trackEntities.map { it.toCoreTrack() }
                val existingRules = ruleEntities.map { it.toModel() }

                val sync = RuleEngine.syncGeneratedRules(
                    tracks = coreTracks,
                    existingRules = existingRules,
                    combinedPlaylistsEnabled = combined,
                    now = now,
                    maxAutoPlaylists = MAX_AUTO_PLAYLISTS,
                )
                if (sync.addedRuleIds.isNotEmpty() || sync.removedRuleIds.isNotEmpty() || ruleEntities.size != sync.rules.size) {
                    ruleDao.deleteAll()
                    ruleDao.insertAll(sync.rules.mapIndexed { index, rule -> rule.toEntity(index) })
                }
                // Pins that belonged to removed rules are no longer addressable; drop them.
                if (sync.removedRuleIds.isNotEmpty()) {
                    overrideDao.deleteForPlaylists(sync.removedRuleIds)
                }
                val overrideEntities = overrideDao.getAllOnce()

                val compute = RuleEngine.computeMemberships(
                    tracks = coreTracks,
                    rules = sync.rules,
                    overrides = overrideEntities.map { it.toModel() },
                    now = now,
                    maxAutoPlaylists = MAX_AUTO_PLAYLISTS,
                )

                memberDao.deleteAll()
                val memberRows = ArrayList<AutoPlaylistMemberEntity>()
                compute.memberships.forEach { (ruleId, membership) ->
                    membership.trackIds.forEachIndexed { position, trackId ->
                        memberRows.add(AutoPlaylistMemberEntity(playlistId = ruleId, trackId = trackId, position = position))
                    }
                }
                if (memberRows.isNotEmpty()) memberDao.insertAll(memberRows)

                val computedRuleIds = compute.memberships.keys.toList()
                if (computedRuleIds.isNotEmpty()) ruleDao.updateLastComputed(computedRuleIds, now)

                allWarnings = sync.warnings + compute.warnings
            }
            _warnings.value = allWarnings
        }
    }

    // ---- library import / edit / delete --------------------------------------------------------

    suspend fun importUris(
        uris: List<Uri>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): ImportSummary = withContext(Dispatchers.IO) {
        var added = 0
        var duplicates = 0
        var failed = 0
        val resolver = appContext.contentResolver
        val baseTime = System.currentTimeMillis()
        uris.forEachIndexed { index, uri ->
            onProgress(index, uris.size)
            try {
                runCatching {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val meta = MetadataExtractor.extract(appContext, uri)
                if (meta == null) {
                    failed++
                } else if (trackDao.existsByDedupeKey(meta.dedupeKey)) {
                    duplicates++
                } else {
                    val id = UUID.randomUUID().toString()
                    val coverPath = MetadataExtractor.saveCover(appContext, id, meta.coverBytes)
                    val track = TrackEntity(
                        id = id,
                        title = meta.title.ifBlank { "Untitled" },
                        artist = meta.artist,
                        album = meta.album,
                        genre = meta.genre,
                        year = meta.year,
                        durationMs = meta.durationMs,
                        isLive = false,
                        language = normalizeLanguage(meta.languageRaw),
                        uri = uri.toString(),
                        mimeType = meta.mimeType,
                        sizeBytes = meta.sizeBytes,
                        dedupeKey = meta.dedupeKey,
                        coverPath = coverPath,
                        favorite = false,
                        addedAt = baseTime + index,
                    )
                    try {
                        trackDao.insert(track)
                        added++
                    } catch (e: Exception) {
                        duplicates++
                        coverPath?.let { runCatching { File(it).delete() } }
                        Log.w(TAG, "Insert skipped for $uri", e)
                    }
                }
            } catch (e: Exception) {
                failed++
                Log.w(TAG, "Import failed for $uri", e)
            }
            onProgress(index + 1, uris.size)
        }
        if (added > 0) recompute()
        ImportSummary(added = added, duplicates = duplicates, failed = failed)
    }

    suspend fun toggleFavorite(trackId: String) {
        val track = trackDao.getById(trackId) ?: return
        trackDao.setFavorite(trackId, !track.favorite)
    }

    suspend fun updateTrack(trackId: String, edit: TrackEdit) {
        val track = trackDao.getById(trackId) ?: return
        trackDao.update(
            track.copy(
                title = edit.title.trim().ifEmpty { track.title },
                artist = edit.artist.trim(),
                album = edit.album.trim(),
                genre = edit.genre.trim(),
                year = edit.year,
                language = normalizeLanguage(edit.languageRaw),
            )
        )
        recompute()
    }

    suspend fun deleteTrack(trackId: String) {
        val track = trackDao.getById(trackId) ?: return
        db.withTransaction {
            playlistDao.deleteEntriesForTrack(trackId)
            memberDao.deleteForTrack(trackId)
            overrideDao.deleteForTrack(trackId)
            historyDao.deleteForTrack(trackId)
            trackDao.deleteById(trackId)
        }
        track.coverPath?.let { path -> runCatching { File(path).delete() } }
        recompute()
    }

    // ---- manual playlists ----------------------------------------------------------------------

    suspend fun createPlaylist(name: String): String {
        val trimmed = name.trim().ifEmpty { "New Playlist" }
        val id = "pl-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        playlistDao.upsertPlaylist(PlaylistEntity(id = id, name = trimmed, createdAt = now, updatedAt = now))
        return id
    }

    suspend fun renamePlaylist(playlistId: String, name: String) {
        val trimmed = name.trim().ifEmpty { return }
        val playlist = playlistDao.getPlaylist(playlistId) ?: return
        playlistDao.upsertPlaylist(playlist.copy(name = trimmed, updatedAt = System.currentTimeMillis()))
    }

    suspend fun deletePlaylist(playlistId: String) {
        db.withTransaction {
            playlistDao.deleteEntriesForPlaylist(playlistId)
            playlistDao.deletePlaylist(playlistId)
        }
    }

    /** Adds tracks to a manual playlist in the given order, skipping ones already present. */
    suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>): Int {
        var added = 0
        db.withTransaction {
            if (playlistDao.getPlaylist(playlistId) == null) return@withTransaction
            var position = playlistDao.maxPosition(playlistId) + 1
            for (trackId in trackIds) {
                val rowId = playlistDao.insertEntry(PlaylistTrackEntity(playlistId, trackId, position))
                if (rowId != -1L) {
                    position++
                    added++
                }
            }
            if (added > 0) playlistDao.touchPlaylist(playlistId, System.currentTimeMillis())
        }
        return added
    }

    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        db.withTransaction {
            playlistDao.deleteEntry(playlistId, trackId)
            compactPlaylistPositions(playlistId)
            playlistDao.touchPlaylist(playlistId, System.currentTimeMillis())
        }
    }

    /** Moves a track up (direction = -1) or down (direction = +1) within a manual playlist. */
    suspend fun moveTrackInPlaylist(playlistId: String, trackId: String, direction: Int) {
        db.withTransaction {
            val entries = playlistDao.getEntries(playlistId).toMutableList()
            val index = entries.indexOfFirst { it.trackId == trackId }
            val target = index + direction
            if (index < 0 || target !in entries.indices) return@withTransaction
            val temp = entries[index]
            entries[index] = entries[target]
            entries[target] = temp
            entries.forEachIndexed { position, entry ->
                playlistDao.updateEntry(entry.copy(position = position))
            }
            playlistDao.touchPlaylist(playlistId, System.currentTimeMillis())
        }
    }

    private suspend fun compactPlaylistPositions(playlistId: String) {
        playlistDao.getEntries(playlistId).forEachIndexed { index, entry ->
            if (entry.position != index) playlistDao.updateEntry(entry.copy(position = index))
        }
    }

    // ---- rules / overrides / combined setting --------------------------------------------------

    suspend fun setRuleEnabled(ruleId: String, enabled: Boolean) {
        ruleDao.setEnabled(ruleId, enabled)
        recompute()
    }

    suspend fun setCombinedPlaylistsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_COMBINED_ENABLED, enabled).apply()
        _combinedEnabled.value = enabled
        recompute()
    }

    suspend fun pinTrack(playlistId: String, trackId: String, mode: String) =
        pinTracks(playlistId, listOf(trackId), mode)

    /** Pins several tracks in one transaction, then materializes memberships once. */
    suspend fun pinTracks(playlistId: String, trackIds: List<String>, mode: String) {
        if (trackIds.isEmpty()) return
        val base = System.currentTimeMillis()
        db.withTransaction {
            trackIds.forEachIndexed { index, trackId ->
                overrideDao.upsert(
                    OverrideEntity(
                        playlistId = playlistId,
                        trackId = trackId,
                        mode = mode,
                        // Strictly increasing timestamps keep multi-select order deterministic.
                        createdAt = base + index,
                    )
                )
            }
        }
        recompute()
    }

    suspend fun removeOverride(playlistId: String, trackId: String) {
        overrideDao.delete(playlistId, trackId)
        recompute()
    }

    // ---- history -------------------------------------------------------------------------------

    /** Records a play event, collapsing consecutive repeats of the same track, capped to latest 200. */
    suspend fun recordPlayed(trackId: String) {
        try {
            val track = trackDao.getById(trackId) ?: return
            if (track.id.isEmpty()) return
            val latest = historyDao.latest()
            if (latest?.trackId == trackId) return
            historyDao.insert(HistoryEntity(trackId = trackId, playedAt = System.currentTimeMillis()))
            historyDao.trimTo(HISTORY_LIMIT)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to record history for $trackId", e)
        }
    }

    suspend fun clearHistory() {
        historyDao.clear()
    }

    // ---- shared flows helpers ------------------------------------------------------------------

    fun ruleToModel(rule: AutoPlaylistRuleEntity): AutoPlaylistRule = rule.toModel()

    companion object {
        private const val TAG = "MusicRepository"
        private const val PREFS_NAME = "player_prefs"
        private const val KEY_COMBINED_ENABLED = "combined_playlists_enabled"
        private const val HISTORY_LIMIT = 200
    }
}
