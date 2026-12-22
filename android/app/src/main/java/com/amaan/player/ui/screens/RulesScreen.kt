package com.amaan.player.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.amaan.player.core.Override
import com.amaan.player.core.UNKNOWN_LANGUAGE
import com.amaan.player.data.AutoPlaylistRuleEntity
import com.amaan.player.data.toModel
import com.amaan.player.ui.AppViewModel
import com.amaan.player.ui.components.InfoCard
import com.amaan.player.ui.components.SectionHeader
import com.amaan.player.ui.components.TagBadge
import com.amaan.player.ui.describeRule
import com.amaan.player.ui.dimensionLabel
import com.amaan.player.ui.theme.VioletLight

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(
    viewModel: AppViewModel,
    bottomBar: @Composable () -> Unit,
    onOpenAutoPlaylist: (String) -> Unit,
) {
    val rules by viewModel.rules.collectAsStateWithLifecycle()
    val members by viewModel.autoMembers.collectAsStateWithLifecycle()
    val overrides by viewModel.overrides.collectAsStateWithLifecycle()
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val combinedEnabled by viewModel.combinedEnabled.collectAsStateWithLifecycle()
    val warnings by viewModel.warnings.collectAsStateWithLifecycle()

    val trackIds = remember(tracks) { tracks.map { it.id }.toSet() }
    val memberCounts = remember(members, trackIds) {
        members.filter { it.trackId in trackIds }.groupingBy { it.playlistId }.eachCount()
    }
    val rulesById = remember(rules) { rules.associateBy { it.id } }
    val tracksById = remember(tracks) { tracks.associateBy { it.id } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Rules", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = bottomBar,
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                InfoCard(
                    text = "Rules classify every track by duration and language and are the single source of truth for auto playlists. " +
                        "Duration buckets are half-open ranges: a track exactly 10:00 long counts as Medium, 30:00 as Long. " +
                        "Live streams and tracks without a valid duration are excluded from duration and combined rules. " +
                        "Disable any rule to hide its playlist; pinned tracks override rule membership.",
                    icon = Icons.Rounded.PushPin,
                )
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Combined playlists (duration × language)",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Generates one playlist for each duration bucket and language present in your library. " +
                                    "All rules count toward the 50 auto-playlist cap; rules beyond the cap are skipped with a warning.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = combinedEnabled,
                            onCheckedChange = { viewModel.setCombinedEnabled(it) },
                        )
                    }
                }
            }

            if (warnings.isNotEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
                            Icon(
                                imageVector = Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto playlist limit (50) reached",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Spacer(Modifier.height(2.dp))
                                warnings.forEach { warning ->
                                    Text(
                                        text = warning,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                SectionHeader(title = "Auto playlist rules", trailing = "${rules.size} / 50")
            }

            items(rules, key = { it.id }) { rule ->
                RuleCard(
                    rule = rule,
                    memberCount = memberCounts[rule.id] ?: 0,
                    onToggle = { enabled -> viewModel.setRuleEnabled(rule.id, enabled) },
                    onClick = { onOpenAutoPlaylist(rule.id) },
                )
            }

            item {
                Spacer(Modifier.height(4.dp))
                SectionHeader(title = "Pinned overrides", trailing = "${overrides.size}")
            }

            if (overrides.isEmpty()) {
                item {
                    InfoCard(
                        text = "No pinned tracks. Open an auto playlist and use \"Pin tracks\" to add tracks that don't match its rule, " +
                            "or pin a matching track out. Removing a pin returns the track to rule-driven membership.",
                    )
                }
            } else {
                items(overrides, key = { "${it.playlistId}|${it.trackId}" }) { override ->
                    val playlistName = rulesById[override.playlistId]?.name ?: override.playlistId
                    val trackTitle = tracksById[override.trackId]?.title ?: override.trackId
                    val isInclude = override.mode == Override.MODE_INCLUDE
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = null,
                                tint = if (isInclude) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = trackTitle,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TagBadge(
                                        text = if (isInclude) "Pinned in" else "Pinned out",
                                        containerColor = if (isInclude) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        contentColor = if (isInclude) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = playlistName,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(onClick = { viewModel.removeOverride(override.playlistId, override.trackId) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove pin on $trackTitle",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleCard(
    rule: AutoPlaylistRuleEntity,
    memberCount: Int,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val model = remember(rule.id, rule.name, rule.conditionJson, rule.dimension, rule.language, rule.durationBucketId) {
        rule.toModel()
    }
    val description = remember(model) { describeRule(model) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onClick)
                    .padding(vertical = 2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = rule.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (rule.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (rule.builtin) {
                        TagBadge(text = "Built-in")
                    }
                    if (rule.autoGenerated) {
                        TagBadge(
                            text = "Auto",
                            containerColor = Color(0x338B5CF6),
                            contentColor = VioletLight,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(7.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TagBadge(text = dimensionLabel(rule.dimension))
                    TagBadge(text = "$memberCount track${if (memberCount == 1) "" else "s"}")
                    if (!rule.enabled) {
                        TagBadge(
                            text = "Disabled",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            Switch(checked = rule.enabled, onCheckedChange = onToggle)
        }
    }
}
