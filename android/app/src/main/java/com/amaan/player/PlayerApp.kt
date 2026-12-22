package com.amaan.player

import android.app.Application
import com.amaan.player.data.MusicRepository
import com.amaan.player.playback.PlayerConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PlayerApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val repository: MusicRepository by lazy { MusicRepository(this) }
    val playerConnection: PlayerConnection by lazy { PlayerConnection(this) }

    override fun onCreate() {
        super.onCreate()
        // Seed default rules and materialize memberships before the UI needs them.
        appScope.launch { repository.ensureInitialized() }
    }
}
