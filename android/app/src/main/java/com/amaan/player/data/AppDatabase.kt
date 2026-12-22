package com.amaan.player.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TrackEntity::class,
        PlaylistEntity::class,
        PlaylistTrackEntity::class,
        AutoPlaylistRuleEntity::class,
        AutoPlaylistMemberEntity::class,
        OverrideEntity::class,
        HistoryEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun trackDao(): TrackDao
    abstract fun playlistDao(): PlaylistDao
    abstract fun ruleDao(): RuleDao
    abstract fun memberDao(): MemberDao
    abstract fun overrideDao(): OverrideDao
    abstract fun historyDao(): HistoryDao

    companion object {
        private const val DB_NAME = "player.db"

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, DB_NAME)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
