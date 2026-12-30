package dev.openfold.app.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openfold.app.auth.AuthStatus
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncMode
import dev.openfold.app.sync.PairRuntimeStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class PermissionStatus(
    val hasAllFilesAccess: Boolean,
    val hasNotifications: Boolean,
    val isBatteryOptimizationIgnored: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    auth: AuthStatus.Authenticated,
    pairs: List<FolderPairEntity>,
    runtimeStatus: Map<Long, PairRuntimeStatus>,
    isAnySyncing: Boolean,
    permissions: PermissionStatus,
    onRequestAllFiles: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onAddPairClick: () -> Unit,
    onOpenPairDetail: (FolderPairEntity) -> Unit,
    onSyncPair: (Long) -> Unit,
    onSyncAll: () -> Unit,
    onToggleRealtime: (FolderPairEntity, Boolean) -> Unit,
    onOpenLogs: () -> Unit,
    onLogout: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("OpenFold", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = auth.tokenState.userDisplayName
                                ?: auth.config.serverUrl.removePrefix("https://"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onSyncAll, enabled = !isAnySyncing && pairs.isNotEmpty()) {
                        Icon(Icons.Outlined.Sync, contentDescription = "Alle synchronisieren")
                    }
                    IconButton(onClick = onOpenLogs) {
                        Icon(Icons.Outlined.History, contentDescription = "Aktivitäten & Konflikte")
                    }
                    IconButton(onClick = onLogout) {
                        Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = "Abmelden")
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onAddPairClick,
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                text = { Text("Ordner hinzufügen") }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!permissions.hasAllFilesAccess) {
                item(key = "perm-files") {
                    PermissionBanner(
                        icon = Icons.Outlined.FolderOpen,
                        title = "Dateisystem-Zugriff fehlt",
                        body = "Für Obsidian & andere Apps braucht OpenFold Zugriff auf alle lokalen Dateien.",
                        buttonText = "Freigeben",
                        isCritical = true,
                        onClick = onRequestAllFiles
                    )
                }
            }
            if (!permissions.hasNotifications) {
                item(key = "perm-notif") {
                    PermissionBanner(
                        icon = Icons.Outlined.NotificationsActive,
                        title = "Benachrichtigungen erlauben",
                        body = "Wird benötigt, um den Echtzeit-Hintergrunddienst sichtbar aktiv zu halten.",
                        buttonText = "Erlauben",
                        isCritical = false,
                        onClick = onRequestNotifications
                    )
                }
            }
            if (!permissions.isBatteryOptimizationIgnored) {
                item(key = "perm-battery") {
                    PermissionBanner(
                        icon = Icons.Outlined.BatteryAlert,
                        title = "Akku-Optimierung deaktivieren",
                        body = "Verhindert, dass Android den Echtzeit-Watcher im Hintergrund beendet.",
                        buttonText = "Ausnehmen",
                        isCritical = false,
                        onClick = onRequestBatteryExemption
                    )
                }
            }

            if (pairs.isEmpty()) {
                item(key = "empty") {
                    EmptyPairsCard(onAddPairClick = onAddPairClick)
                }
            } else {
                items(pairs, key = { it.id }) { pair ->
                    FolderPairCard(
                        pair = pair,
                        status = runtimeStatus[pair.id],
                        onClick = { onOpenPairDetail(pair) },
                        onSyncNow = { onSyncPair(pair.id) },
                        onToggleRealtime = { onToggleRealtime(pair, it) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionBanner(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    buttonText: String,
    isCritical: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (isCritical) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isCritical) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = containerColor),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = contentColor)
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = contentColor)
                Text(body, style = MaterialTheme.typography.bodySmall, color = contentColor)
            }
            OutlinedButton(onClick = onClick) {
                Text(buttonText, color = contentColor)
            }
        }
    }
}

@Composable
private fun EmptyPairsCard(onAddPairClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.CloudDone,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(44.dp)
            )
            Text(
                text = "Noch keine Ordner verknüpft",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Wähle einzelne Ordner aus deinen OpenCloud-Spaces (z. B. deinen Obsidian-Vault) und verknüpfe sie mit lokalen Android-Ordnern.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(onClick = onAddPairClick) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Ersten Ordner verknüpfen")
            }
        }
    }
}

@Composable
private fun FolderPairCard(
    pair: FolderPairEntity,
    status: PairRuntimeStatus?,
    onClick: () -> Unit,
    onSyncNow: () -> Unit,
    onToggleRealtime: (Boolean) -> Unit
) {
    val isSyncing = status?.isSyncing == true
    val remoteDisplay = if (pair.remotePath.isEmpty()) {
        pair.spaceName
    } else {
        "${pair.spaceName} / ${pair.remotePath}"
    }
    val localDisplay = pair.localPath.removePrefix("/storage/emulated/0")

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = pair.label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$remoteDisplay  ↔  $localDisplay",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onSyncNow, enabled = !isSyncing) {
                    Icon(
                        imageVector = Icons.Outlined.Sync,
                        contentDescription = "Jetzt synchronisieren",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (isSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = status?.progressMessage ?: "Synchronisiere…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (pair.lastError != null) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Text(
                        text = buildStatusLine(pair),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (pair.lastError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(
                        onClick = onClick,
                        label = {
                            Text(
                                when (pair.syncMode) {
                                    SyncMode.TWO_WAY -> "2-Wege"
                                    SyncMode.DOWNLOAD_ONLY -> "Nur Download"
                                    SyncMode.UPLOAD_ONLY -> "Nur Upload"
                                },
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                    if (pair.wifiOnly) {
                        AssistChip(
                            onClick = onClick,
                            leadingIcon = { Icon(Icons.Outlined.Wifi, null, modifier = Modifier.size(14.dp)) },
                            label = { Text("WLAN", style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = if (pair.realtimeEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Echtzeit",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(
                        checked = pair.realtimeEnabled,
                        onCheckedChange = onToggleRealtime
                    )
                }
            }
        }
    }
}

private val TIME_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd.MM. HH:mm").withZone(ZoneId.systemDefault())

private fun buildStatusLine(pair: FolderPairEntity): String {
    if (pair.lastError != null) return pair.lastError
    if (pair.lastSyncAtEpochMs == 0L) return pair.lastSyncSummary
    val time = TIME_FMT.format(Instant.ofEpochMilli(pair.lastSyncAtEpochMs))
    return "${pair.lastSyncSummary} · $time"
}
