package com.amaan.player.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amaan.player.core.Override
import com.amaan.player.core.RuleEngine
import com.amaan.player.data.TrackEntity
import com.amaan.player.data.toCoreTrack
import com.amaan.player.data.toModel
import com.amaan.player.ui.AppViewModel
import com.amaan.player.ui.components.ConfirmDialog
import com.amaan.player.ui.components.EmptyState
import com.amaan.player.ui.components.InfoCard
import com.amaan.player.ui.components.NamePromptDialog
import com.amaan.player.ui.components.TagBadge
import com.amaan.player.ui.components.TrackPickerDialog
import com.amaan.player.ui.components.TrackRow
import com.amaan.player.ui.describeRule
import com.amaan.player.ui.formatTime

// ------------------------------------------------------------------------------------------------
// Manual playlist detail
// ------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ManualPlaylistDetailScreen(
    viewModel: AppViewModel,
    playlistId: String,
    onBack: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val ready by viewModel.ready.collectAsStateWithLifecycle()
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val entries by viewModel.playlistEntries.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()

    val playlist = playlists.firstOrNull { it.id == playlistId }

    if (ready && playlist == null) {
        LaunchedEffect(playlistId) { onBack() }
    }

    var showAddPicker by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = playlist?.name ?: "Playlist",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (playlist != null) {
                        IconButton(onClick = { showRename = true }) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Rename playlist")
                        }
                        IconButton(onClick = { showDelete = true }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Delete playlist")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = bottomBar,
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (playlist == null) {
            Box(Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }

        val byId = remember(tracks) { tracks.associateBy { it.id } }
        val playlistTracks = remember(entries, playlistId, byId) {
            entries.filter { it.playlistId == playlistId }
                .sortedBy { it.position }
                .mapNotNull { byId[it.trackId] }
        }
        val existingIds = remember(playlistTracks) { playlistTracks.map { it.id }.toSet() }
        val candidates = remember(tracks, existingIds) { tracks.filter { it.id !in existingIds } }
        val totalMs = remember(playlistTracks) { playlistTracks.sumOf { it.durationMs ?: 0L } }

        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { if (playlistTracks.isNotEmpty()) viewModel.playQueue(playlistTracks, 0, false) },
                        enabled = playlistTracks.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play")
                    }
                    FilledTonalButton(
                        onClick = { if (playlistTracks.isNotEmpty()) viewModel.playQueue(playlistTracks, 0, true) },
                        enabled = playlistTracks.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Shuffle")
                    }
                    OutlinedButton(
                        onClick = { showAddPicker = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add tracks")
                    }
                }
            }
            item {
                Text(
                    text = "${playlistTracks.size} track${if (playlistTracks.size == 1) "" else "s"}" +
                        if (totalMs > 0) " · ${formatTime(totalMs)}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (playlistTracks.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                        title = "No tracks yet",
                        message = "Add tracks from your library to build this playlist. Use the arrows on each row to reorder them.",
                        action = {
                            FilledTonalButton(onClick = { showAddPicker = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add tracks")
                            }
                        },
                    )
                }
            } else {
                itemsIndexed(playlistTracks, key = { _, track -> track.id }) { index, track ->
                    TrackRow(
                        track = track,
                        onClick = { viewModel.playQueue(playlistTracks, index, false) },
                        onToggleFavorite = { viewModel.toggleFavorite(track.id) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CompactIconButton(
                                    icon = Icons.Rounded.KeyboardArrowUp,
                                    contentDescription = "Move ${track.title} up",
                                    enabled = index > 0,
                                ) { viewModel.moveTrackInPlaylist(playlistId, track.id, -1) }
                                CompactIconButton(
                                    icon = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Move ${track.title} down",
                                    enabled = index < playlistTracks.lastIndex,
                                ) { viewModel.moveTrackInPlaylist(playlistId, track.id, 1) }
                                CompactIconButton(
                                    icon = Icons.Rounded.Close,
                                    contentDescription = "Remove ${track.title} from playlist",
                                ) { viewModel.removeTrackFromPlaylist(playlistId, track.id) }
                            }
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 80.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                }
            }
        }

        if (showAddPicker) {
            TrackPickerDialog(
                title = "Add tracks",
                confirmLabel = "Add",
                tracks = candidates,
                alreadyIncludedIds = existingIds,
                emptyMessage = if (tracks.isEmpty()) {
                    "Your library is empty. Add files from the Library tab first."
                } else {
                    "Every track in your library is already in this playlist."
                },
                onDismiss = { showAddPicker = false },
                onConfirm = { ids ->
                    viewModel.addTracksToPlaylist(playlistId, ids)
                    showAddPicker = false
                },
            )
        }
    }

    playlist?.let { current ->
        if (showRename) {
            NamePromptDialog(
                title = "Rename playlist",
                confirmLabel = "Save",
                initial = current.name,
                onDismiss = { showRename = false },
                onConfirm = { name ->
                    viewModel.renamePlaylist(current.id, name)
                    showRename = false
                },
            )
        }
        if (showDelete) {
            ConfirmDialog(
                title = "Delete playlist?",
                message = "\"${current.name}\" will be deleted. Tracks stay in your library.",
                confirmLabel = "Delete",
                destructive = true,
                onDismiss = { showDelete = false },
                onConfirm = {
                    viewModel.deletePlaylist(current.id)
                    showDelete = false
                    onBack()
                },
            )
        }
    }
}

// ------------------------------------------------------------------------------------------------
// Auto playlist detail
// ------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutoPlaylistDetailScreen(
    viewModel: AppViewModel,
    playlistId: String,
    onBack: () -> Unit,
    onOpenRules: () -> Unit,
    bottomBar: @Composable () -> Unit,
) {
    val ready by viewModel.ready.collectAsStateWithLifecycle()
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val members by viewModel.autoMembers.collectAsStateWithLifecycle()
    val overrides by viewModel.overrides.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()

    val ruleEntity = rules.firstOrNull { it.id == playlistId }

    if (ready && ruleEntity == null) {
        LaunchedEffect(playlistId) { onBack() }
    }

    var showPinPicker by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = ruleEntity?.name ?: "Auto playlist",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenRules) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = "Open rules")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = bottomBar,
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        if (ruleEntity == null) {
            Box(Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }

        val model = remember(ruleEntity.id, ruleEntity.conditionJson, ruleEntity.name) { ruleEntity.toModel() }
        val byId = remember(tracks) { tracks.associateBy { it.id } }
        val memberTracks = remember(members, playlistId, byId) {
            members.filter { it.playlistId == playlistId }
                .sortedBy { it.position }
                .mapNotNull { byId[it.trackId] }
        }
        val memberIds = remember(memberTracks) { memberTracks.map { it.id }.toSet() }
        val overrideMap = remember(overrides, playlistId) {
            overrides.filter { it.playlistId == playlistId }.associate { it.trackId to it.mode }
        }
        val ruleMatchedIds = remember(tracks, model) {
            tracks.filter { RuleEngine.evaluateCondition(model.condition, it.toCoreTrack()) }.map { it.id }.toSet()
        }
        val candidates = remember(tracks, memberIds) { tracks.filter { it.id !in memberIds } }

        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item {
                InfoCard(
                    text = "Auto-generated playlist — membership is managed by rules. Pin tracks to override.",
                    icon = Icons.Rounded.AutoAwesome,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (!ruleEntity.enabled) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        InfoCard(
                            text = "This rule is disabled, so no rule matches are materialized. Enable it in Rules to restore rule-driven membership.",
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        )
                        TextButton(onClick = onOpenRules, modifier = Modifier.padding(start = 4.dp)) {
                            Text("Open rules")
                        }
                    }
                }
            }
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { if (memberTracks.isNotEmpty()) viewModel.playQueue(memberTracks, 0, false) },
                        enabled = memberTracks.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Play")
                    }
                    FilledTonalButton(
                        onClick = { if (memberTracks.isNotEmpty()) viewModel.playQueue(memberTracks, 0, true) },
                        enabled = memberTracks.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Shuffle")
                    }
                    OutlinedButton(
                        onClick = { showPinPicker = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Pin tracks")
                    }
                }
            }
            item {
                Text(
                    text = "${describeRule(model)} · ${memberTracks.size} track${if (memberTracks.size == 1) "" else "s"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            if (memberTracks.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "No tracks here yet",
                        message = if (ruleEntity.enabled) {
                            "Tracks appear automatically when they match this rule. You can also pin any track into the playlist."
                        } else {
                            "This rule is disabled. Pin tracks to add them manually, or enable the rule in Rules."
                        },
                        action = {
                            FilledTonalButton(onClick = { showPinPicker = true }) {
                                Icon(Icons.Rounded.PushPin, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pin tracks")
                            }
                        },
                    )
                }
            } else {
                itemsIndexed(memberTracks, key = { _, track -> track.id }) { index, track ->
                    val pinnedIn = overrideMap[track.id] == Override.MODE_INCLUDE
                    val ruleMatched = track.id in ruleMatchedIds
                    TrackRow(
                        track = track,
                        onClick = { viewModel.playQueue(memberTracks, index, false) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (pinnedIn) {
                                    TagBadge(
                                        text = "Pinned",
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                    Spacer(Modifier.width(2.dp))
                                    IconButton(
                                        onClick = { viewModel.removeOverride(playlistId, track.id) },
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.PushPin,
                                            contentDescription = "Remove pin from ${track.title}",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (ruleMatched) {
                                    IconButton(
                                        onClick = { viewModel.pinTrack(playlistId, track.id, Override.MODE_EXCLUDE) },
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Block,
                                            contentDescription = "Pin ${track.title} out of playlist",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                if (!pinnedIn && !ruleMatched) {
                                    IconButton(
                                        onClick = { viewModel.removeOverride(playlistId, track.id) },
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Remove ${track.title} from playlist",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        },
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 80.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                    )
                }
            }
        }

        if (showPinPicker) {
            TrackPickerDialog(
                title = "Pin tracks into ${ruleEntity.name}",
                confirmLabel = "Pin in",
                tracks = candidates,
                emptyMessage = if (tracks.isEmpty()) {
                    "Your library is empty. Add files from the Library tab first."
                } else {
                    "Every track in your library is already in this playlist."
                },
                onDismiss = { showPinPicker = false },
                onConfirm = { ids ->
                    viewModel.pinTracks(playlistId, ids, Override.MODE_INCLUDE)
                    showPinPicker = false
                },
            )
        }
    }
}

@Composable
private fun CompactIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(36.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(20.dp),
        )
    }
}
