package com.amaan.player.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.amaan.player.playback.PlayerConnection
import com.amaan.player.ui.AppViewModel
import com.amaan.player.ui.components.EmptyState
import com.amaan.player.ui.components.TagBadge
import com.amaan.player.ui.components.TrackArtwork
import com.amaan.player.ui.formatTime
import com.amaan.player.ui.languageLabel
import com.amaan.player.ui.theme.PinkAccent

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(
    viewModel: AppViewModel,
    connection: PlayerConnection,
    onBack: () -> Unit,
) {
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val currentTrackId by connection.currentTrackId.collectAsStateWithLifecycle()
    val isPlaying by connection.isPlaying.collectAsStateWithLifecycle()
    val position by connection.positionMs.collectAsStateWithLifecycle()
    val duration by connection.durationMs.collectAsStateWithLifecycle()
    val shuffleEnabled by connection.shuffleEnabled.collectAsStateWithLifecycle()
    val repeatMode by connection.repeatMode.collectAsStateWithLifecycle()
    val volume by connection.volume.collectAsStateWithLifecycle()
    val hasNext by connection.hasNext.collectAsStateWithLifecycle()
    val hasPrevious by connection.hasPrevious.collectAsStateWithLifecycle()
    val hasMedia by connection.hasMedia.collectAsStateWithLifecycle()
    val fallbackTitle by connection.currentTitle.collectAsStateWithLifecycle()
    val fallbackArtist by connection.currentArtist.collectAsStateWithLifecycle()
    val controller by connection.controllerFlow.collectAsStateWithLifecycle()

    val track = remember(tracks, currentTrackId) { tracks.firstOrNull { it.id == currentTrackId } }
    val isVideo = track?.isVideo == true
    val title = track?.title ?: fallbackTitle.ifBlank { "Nothing playing" }
    val artist = track?.artist?.takeIf { it.isNotBlank() }
        ?: fallbackArtist.ifBlank { if (track != null) "Unknown artist" else "Pick a track from your library" }

    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var isFullscreen by rememberSaveable { mutableStateOf(false) }
    // Survives nothing across Activity recreation on purpose: LaunchedEffect re-applies the
    // window state to whichever Activity instance currently hosts the composition.
    val appliedFullscreen = remember(activity) { mutableStateOf(false) }

    val exitFullscreen: () -> Unit = { isFullscreen = false }

    LaunchedEffect(isFullscreen, isVideo, activity) {
        val wantFullscreen = isFullscreen && isVideo
        if (wantFullscreen) {
            applyFullscreen(activity, true)
            appliedFullscreen.value = true
        } else if (appliedFullscreen.value) {
            applyFullscreen(activity, false)
            appliedFullscreen.value = false
        }
    }

    DisposableEffect(activity) {
        onDispose {
            if (appliedFullscreen.value) {
                applyFullscreen(activity, false)
                appliedFullscreen.value = false
            }
        }
    }

    LaunchedEffect(isVideo) {
        if (!isVideo && isFullscreen) isFullscreen = false
    }

    BackHandler(enabled = isFullscreen) { exitFullscreen() }

    if (isFullscreen && isVideo) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            VideoSurface(controller = controller, modifier = Modifier.fillMaxSize())
            IconButton(
                onClick = exitFullscreen,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Rounded.FullscreenExit,
                    contentDescription = "Exit fullscreen",
                    tint = Color.White,
                )
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (isVideo) "Now Playing · Video" else "Now Playing",
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (!hasMedia && currentTrackId == null) {
            Box(modifier = Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(
                    icon = Icons.Rounded.MusicNote,
                    title = "Nothing playing",
                    message = "Pick a track, playlist or auto playlist from your library to start listening.",
                    action = {
                        FilledTonalButton(onClick = onBack) { Text("Browse library") }
                    },
                )
            }
            return@Scaffold
        }

        val durationSafe = duration.coerceAtLeast(0L)
        var dragFraction by remember { mutableStateOf<Float?>(null) }
        val currentFraction = dragFraction
            ?: if (durationSafe > 0L) (position.toFloat() / durationSafe.toFloat()).coerceIn(0f, 1f) else 0f
        val shownPosition = if (dragFraction != null) ((dragFraction ?: 0f) * durationSafe).toLong() else position
        val repeatLabel = when (repeatMode) {
            Player.REPEAT_MODE_ONE -> "Repeat one"
            Player.REPEAT_MODE_ALL -> "Repeat all"
            else -> "Repeat off"
        }

        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(4.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (isVideo) 16f / 9f else 1f)
                    .clip(RoundedCornerShape(24.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (isVideo) {
                    VideoSurface(controller = controller, modifier = Modifier.fillMaxSize())
                } else {
                    TrackArtwork(
                        coverPath = track?.coverPath,
                        modifier = Modifier.fillMaxSize(),
                        cornerRadius = 24.dp,
                        icon = Icons.Rounded.MusicNote,
                    )
                }
            }

            Spacer(Modifier.height(22.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = artist,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (track != null) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TagBadge(
                        text = if (isVideo) "Video" else "Audio",
                        containerColor = if (isVideo) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (isVideo) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TagBadge(
                        text = languageLabel(track.language),
                        containerColor = if (track.language == null) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        contentColor = if (track.language == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    if (track.favorite) {
                        TagBadge(
                            text = "Favorite",
                            containerColor = Color(0x33F472B6),
                            contentColor = PinkAccent,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Slider(
                value = currentFraction,
                onValueChange = { value -> if (durationSafe > 0L) dragFraction = value },
                onValueChangeFinished = {
                    val target = dragFraction
                    dragFraction = null
                    if (target != null && durationSafe > 0L) connection.seekToFraction(target)
                },
                enabled = durationSafe > 0L,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = formatTime(shownPosition),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (durationSafe > 0L) formatTime(durationSafe) else "--:--",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = { connection.toggleShuffle() }) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = if (shuffleEnabled) "Shuffle on" else "Shuffle off",
                        tint = if (shuffleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { connection.previous() },
                    enabled = hasMedia || hasPrevious,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous track",
                        modifier = Modifier.size(36.dp),
                    )
                }
                FilledIconButton(
                    onClick = { connection.togglePlayPause() },
                    modifier = Modifier.size(74.dp),
                    shape = CircleShape,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(38.dp),
                    )
                }
                IconButton(
                    onClick = { connection.next() },
                    enabled = hasNext || repeatMode == Player.REPEAT_MODE_ALL,
                    modifier = Modifier.size(56.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = "Next track",
                        modifier = Modifier.size(36.dp),
                    )
                }
                IconButton(onClick = { connection.cycleRepeat() }) {
                    Icon(
                        imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                        contentDescription = repeatLabel,
                        tint = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = repeatLabel,
                style = MaterialTheme.typography.labelSmall,
                color = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { track?.let { viewModel.toggleFavorite(it.id) } },
                    enabled = track != null,
                ) {
                    Icon(
                        imageVector = if (track?.favorite == true) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (track?.favorite == true) "Remove from favorites" else "Add to favorites",
                        tint = if (track?.favorite == true) PinkAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = "Volume",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Slider(
                    value = volume,
                    onValueChange = { value -> connection.setVolume(value) },
                    modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                )
                if (isVideo) {
                    IconButton(onClick = { isFullscreen = true }) {
                        Icon(
                            imageVector = Icons.Rounded.Fullscreen,
                            contentDescription = "Fullscreen",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun VideoSurface(
    controller: MediaController?,
    modifier: Modifier = Modifier,
) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setKeepContentOnPlayerReset(true)
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                keepScreenOn = true
            }
        },
        update = { view -> view.player = controller },
        onRelease = { view -> view.player = null },
        modifier = modifier,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun applyFullscreen(activity: Activity?, enabled: Boolean) {
    if (activity == null || activity.isDestroyed) return
    try {
        val window = activity.window
        val insetsController = WindowInsetsControllerCompat(window, window.decorView)
        if (enabled) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    } catch (_: Exception) {
        // Window may already be tearing down during Activity recreation; safe to ignore.
    }
}
