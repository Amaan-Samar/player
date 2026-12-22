package com.amaan.player.ui

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.amaan.player.PlayerApp
import com.amaan.player.ui.components.MiniPlayer
import com.amaan.player.ui.screens.AutoPlaylistDetailScreen
import com.amaan.player.ui.screens.FavoritesScreen
import com.amaan.player.ui.screens.HistoryScreen
import com.amaan.player.ui.screens.LibraryScreen
import com.amaan.player.ui.screens.ManualPlaylistDetailScreen
import com.amaan.player.ui.screens.NowPlayingScreen
import com.amaan.player.ui.screens.PlaylistsScreen
import com.amaan.player.ui.screens.RulesScreen

enum class AppRoute {
    Library,
    Playlists,
    PlaylistDetail,
    Favorites,
    History,
    Rules,
    NowPlaying,
}

@Composable
fun PlayerAppUi(app: PlayerApp) {
    val viewModel: AppViewModel = viewModel(factory = AppViewModel.factory(app))
    val connection = app.playerConnection
    val context = LocalContext.current

    LaunchedEffect(Unit) { connection.connect() }
    LaunchedEffect(Unit) {
        viewModel.messages.collect { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val currentTrackId by connection.currentTrackId.collectAsStateWithLifecycle()
    val currentTrack = remember(tracks, currentTrackId) { tracks.firstOrNull { it.id == currentTrackId } }

    var routeName by rememberSaveable { mutableStateOf(AppRoute.Library.name) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var playlistAuto by rememberSaveable { mutableStateOf(false) }
    var returnRouteName by rememberSaveable { mutableStateOf(AppRoute.Library.name) }
    var returnPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var returnPlaylistAuto by rememberSaveable { mutableStateOf(false) }

    val route = remember(routeName) {
        runCatching { AppRoute.valueOf(routeName) }.getOrDefault(AppRoute.Library)
    }

    fun openRoot(target: AppRoute) {
        routeName = target.name
    }

    fun openPlaylist(id: String, auto: Boolean) {
        playlistId = id
        playlistAuto = auto
        routeName = AppRoute.PlaylistDetail.name
    }

    fun openNowPlaying() {
        if (route == AppRoute.NowPlaying) return
        returnRouteName = routeName
        returnPlaylistId = playlistId
        returnPlaylistAuto = playlistAuto
        routeName = AppRoute.NowPlaying.name
    }

    fun leaveNowPlaying() {
        routeName = returnRouteName
        playlistId = returnPlaylistId
        playlistAuto = returnPlaylistAuto
    }

    fun backToPlaylists() {
        playlistId = null
        routeName = AppRoute.Playlists.name
    }

    BackHandler(enabled = route != AppRoute.Library) {
        when (route) {
            AppRoute.NowPlaying -> leaveNowPlaying()
            AppRoute.PlaylistDetail -> backToPlaylists()
            else -> openRoot(AppRoute.Library)
        }
    }

    val rootBottomBar: @Composable () -> Unit = {
        Column {
            MiniPlayer(
                connection = connection,
                currentTrack = currentTrack,
                onOpen = { openNowPlaying() },
            )
            AppBottomBar(
                current = route,
                onSelect = { target -> openRoot(target) },
            )
        }
    }

    val detailBottomBar: @Composable () -> Unit = {
        Column(modifier = Modifier.navigationBarsPadding()) {
            MiniPlayer(
                connection = connection,
                currentTrack = currentTrack,
                onOpen = { openNowPlaying() },
            )
        }
    }

    when (route) {
        AppRoute.Library -> LibraryScreen(viewModel = viewModel, bottomBar = rootBottomBar)
        AppRoute.Playlists -> PlaylistsScreen(
            viewModel = viewModel,
            onOpenPlaylist = { id, auto -> openPlaylist(id, auto) },
            bottomBar = rootBottomBar,
        )
        AppRoute.PlaylistDetail -> {
            val id = playlistId
            if (id == null) {
                LaunchedEffect(Unit) { routeName = AppRoute.Playlists.name }
            } else if (playlistAuto) {
                AutoPlaylistDetailScreen(
                    viewModel = viewModel,
                    playlistId = id,
                    onBack = { backToPlaylists() },
                    onOpenRules = { openRoot(AppRoute.Rules) },
                    bottomBar = detailBottomBar,
                )
            } else {
                ManualPlaylistDetailScreen(
                    viewModel = viewModel,
                    playlistId = id,
                    onBack = { backToPlaylists() },
                    bottomBar = detailBottomBar,
                )
            }
        }
        AppRoute.Favorites -> FavoritesScreen(viewModel = viewModel, bottomBar = rootBottomBar)
        AppRoute.History -> HistoryScreen(viewModel = viewModel, bottomBar = rootBottomBar)
        AppRoute.Rules -> RulesScreen(
            viewModel = viewModel,
            bottomBar = rootBottomBar,
            onOpenAutoPlaylist = { id -> openPlaylist(id, true) },
        )
        AppRoute.NowPlaying -> NowPlayingScreen(
            viewModel = viewModel,
            connection = connection,
            onBack = { leaveNowPlaying() },
        )
    }
}

@Composable
private fun AppBottomBar(
    current: AppRoute,
    onSelect: (AppRoute) -> Unit,
) {
    val tabs: List<Triple<AppRoute, String, ImageVector>> = listOf(
        Triple(AppRoute.Library, "Library", Icons.Rounded.LibraryMusic),
        Triple(AppRoute.Playlists, "Playlists", Icons.AutoMirrored.Rounded.QueueMusic),
        Triple(AppRoute.Favorites, "Favorites", Icons.Rounded.Favorite),
        Triple(AppRoute.History, "History", Icons.Rounded.History),
        Triple(AppRoute.Rules, "Rules", Icons.Rounded.Tune),
    )
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 0.dp,
    ) {
        tabs.forEach { (tabRoute, label, icon) ->
            NavigationBarItem(
                selected = current == tabRoute,
                onClick = { onSelect(tabRoute) },
                icon = { Icon(imageVector = icon, contentDescription = label) },
                label = { Text(text = label, style = MaterialTheme.typography.labelSmall, maxLines = 1) },
                alwaysShowLabel = true,
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
    }
}
