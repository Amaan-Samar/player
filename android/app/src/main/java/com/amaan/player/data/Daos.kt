package com.amaan.player.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY addedAt ASC, title COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<TrackEntity>>

    @Query("SELECT * FROM tracks ORDER BY addedAt ASC, title COLLATE NOCASE ASC")
    suspend fun getAllOnce(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TrackEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE dedupeKey = :dedupeKey)")
    suspend fun existsByDedupeKey(dedupeKey: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(track: TrackEntity)

    @Update
    suspend fun update(track: TrackEntity)

    @Query("UPDATE tracks SET favorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM tracks")
    suspend fun count(): Int
}

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlists ORDER BY updatedAt DESC, name COLLATE NOCASE ASC")
    fun observePlaylists(): Flow<List<PlaylistEntity>>

    @Query("SELECT * FROM playlist_tracks ORDER BY playlistId ASC, position ASC")
    fun observeEntries(): Flow<List<PlaylistTrackEntity>>

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun getPlaylist(id: String): PlaylistEntity?

    @Query("SELECT * FROM playlist_tracks WHERE playlistId = :playlistId ORDER BY position ASC")
    suspend fun getEntries(playlistId: String): List<PlaylistTrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylist(playlist: PlaylistEntity)

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: String)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deleteEntriesForPlaylist(playlistId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: PlaylistTrackEntity): Long

    @Update
    suspend fun updateEntry(entry: PlaylistTrackEntity)

    @Query("DELETE FROM playlist_tracks WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun deleteEntry(playlistId: String, trackId: String)

    @Query("DELETE FROM playlist_tracks WHERE trackId = :trackId")
    suspend fun deleteEntriesForTrack(trackId: String)

    @Query("SELECT COALESCE(MAX(position), -1) FROM playlist_tracks WHERE playlistId = :playlistId")
    suspend fun maxPosition(playlistId: String): Int

    @Query("UPDATE playlists SET updatedAt = :updatedAt WHERE id = :id")
    suspend fun touchPlaylist(id: String, updatedAt: Long)
}

@Dao
interface RuleDao {
    @Query("SELECT * FROM auto_playlist_rules ORDER BY orderIndex ASC")
    fun observeAll(): Flow<List<AutoPlaylistRuleEntity>>

    @Query("SELECT * FROM auto_playlist_rules ORDER BY orderIndex ASC")
    suspend fun getAllOnce(): List<AutoPlaylistRuleEntity>

    @Query("SELECT COUNT(*) FROM auto_playlist_rules")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rules: List<AutoPlaylistRuleEntity>)

    @Query("DELETE FROM auto_playlist_rules")
    suspend fun deleteAll()

    @Query("UPDATE auto_playlist_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE auto_playlist_rules SET lastComputed = :timestamp WHERE id IN (:ids)")
    suspend fun updateLastComputed(ids: List<String>, timestamp: Long)
}

@Dao
interface MemberDao {
    @Query("SELECT * FROM auto_playlist_members ORDER BY playlistId ASC, position ASC")
    fun observeAll(): Flow<List<AutoPlaylistMemberEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(members: List<AutoPlaylistMemberEntity>)

    @Query("DELETE FROM auto_playlist_members")
    suspend fun deleteAll()

    @Query("DELETE FROM auto_playlist_members WHERE trackId = :trackId")
    suspend fun deleteForTrack(trackId: String)
}

@Dao
interface OverrideDao {
    @Query("SELECT * FROM overrides ORDER BY createdAt ASC, playlistId ASC, trackId ASC")
    fun observeAll(): Flow<List<OverrideEntity>>

    @Query("SELECT * FROM overrides ORDER BY createdAt ASC, playlistId ASC, trackId ASC")
    suspend fun getAllOnce(): List<OverrideEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(override: OverrideEntity)

    @Query("DELETE FROM overrides WHERE playlistId = :playlistId AND trackId = :trackId")
    suspend fun delete(playlistId: String, trackId: String)

    @Query("DELETE FROM overrides WHERE trackId = :trackId")
    suspend fun deleteForTrack(trackId: String)

    @Query("DELETE FROM overrides WHERE playlistId IN (:playlistIds)")
    suspend fun deleteForPlaylists(playlistIds: List<String>)
}

@Dao
interface HistoryDao {
    @Query("SELECT * FROM history ORDER BY playedAt DESC, id DESC")
    fun observeAll(): Flow<List<HistoryEntity>>

    @Query("SELECT * FROM history ORDER BY playedAt DESC, id DESC LIMIT 1")
    suspend fun latest(): HistoryEntity?

    @Insert
    suspend fun insert(entry: HistoryEntity): Long

    @Query("DELETE FROM history")
    suspend fun clear()

    @Query("DELETE FROM history WHERE trackId = :trackId")
    suspend fun deleteForTrack(trackId: String)

    @Query("DELETE FROM history WHERE id NOT IN (SELECT id FROM history ORDER BY playedAt DESC, id DESC LIMIT :keep)")
    suspend fun trimTo(keep: Int)
}
