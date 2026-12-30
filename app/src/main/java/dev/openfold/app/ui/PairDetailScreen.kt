package dev.openfold.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairDetailScreen(
    pair: FolderPairEntity,
    onBack: () -> Unit,
    onSave: (FolderPairEntity) -> Unit,
    onSyncNow: () -> Unit,
    onResetJournal: () -> Unit,
    onDelete: () -> Unit
) {
    var label by remember(pair.id) { mutableStateOf(pair.label) }
    var syncMode by remember(pair.id) { mutableStateOf(pair.syncMode) }
    var conflictPolicy by remember(pair.id) { mutableStateOf(pair.conflictPolicy) }
    var allowRemoteDelete by remember(pair.id) { mutableStateOf(pair.allowRemoteDelete) }
    var realtimeEnabled by remember(pair.id) { mutableStateOf(pair.realtimeEnabled) }
    var wifiOnly by remember(pair.id) { mutableStateOf(pair.wifiOnly) }
    var enabled by remember(pair.id) { mutableStateOf(pair.enabled) }
    var ignorePatterns by remember(pair.id) { mutableStateOf(pair.ignorePatterns) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(pair.label, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Zurück")
                    }
                },
                actions = {
                    IconButton(onClick = onSyncNow) {
                        Icon(Icons.Outlined.Sync, contentDescription = "Jetzt synchronisieren")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text("Anzeigename") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Remote: ${pair.spaceName} / ${pair.remotePath}\nLokal: ${pair.localPath}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SwitchRow(
                title = "Ordnerpaar aktiv",
                subtitle = "Pausiert automatischen Sync, wenn deaktiviert",
                checked = enabled,
                onCheckedChange = { enabled = it }
            )
            SwitchRow(
                title = "Echtzeiterkennung",
                subtitle = "Lokale Dateiänderungen sofort erkennen & synchronisieren",
                checked = realtimeEnabled,
                onCheckedChange = { realtimeEnabled = it }
            )
            SwitchRow(
                title = "Löschungen auf Server übernehmen",
                subtitle = "Lokal gelöschte Dateien auch in OpenCloud löschen",
                checked = allowRemoteDelete,
                onCheckedChange = { allowRemoteDelete = it }
            )
            SwitchRow(
                title = "Nur im WLAN automatisch syncen",
                subtitle = "Schont mobiles Datenvolumen",
                checked = wifiOnly,
                onCheckedChange = { wifiOnly = it }
            )

            Text("Sync-Richtung", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = syncMode == SyncMode.TWO_WAY, onClick = { syncMode = SyncMode.TWO_WAY }, label = { Text("2-Wege") })
                FilterChip(selected = syncMode == SyncMode.DOWNLOAD_ONLY, onClick = { syncMode = SyncMode.DOWNLOAD_ONLY }, label = { Text("Nur Download") })
                FilterChip(selected = syncMode == SyncMode.UPLOAD_ONLY, onClick = { syncMode = SyncMode.UPLOAD_ONLY }, label = { Text("Nur Upload") })
            }

            Text("Konfliktbehandlung", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = conflictPolicy == ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
                    onClick = { conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY },
                    label = { Text("Konflikt-Kopie") }
                )
                FilterChip(
                    selected = conflictPolicy == ConflictPolicy.REMOTE_WINS,
                    onClick = { conflictPolicy = ConflictPolicy.REMOTE_WINS },
                    label = { Text("Server") }
                )
                FilterChip(
                    selected = conflictPolicy == ConflictPolicy.LOCAL_WINS,
                    onClick = { conflictPolicy = ConflictPolicy.LOCAL_WINS },
                    label = { Text("Lokal") }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Ignorierte Dateien", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                TextButton(onClick = { ignorePatterns = FolderPairEntity.OBSIDIAN_IGNORE_PATTERNS }) {
                    Text("Obsidian-Preset")
                }
            }

            OutlinedTextField(
                value = ignorePatterns,
                onValueChange = { ignorePatterns = it },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = {
                    onSave(
                        pair.copy(
                            label = label.trim().ifEmpty { pair.label },
                            syncMode = syncMode,
                            conflictPolicy = conflictPolicy,
                            allowRemoteDelete = allowRemoteDelete,
                            realtimeEnabled = realtimeEnabled,
                            wifiOnly = wifiOnly,
                            enabled = enabled,
                            ignorePatterns = ignorePatterns
                        )
                    )
                    onBack()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text("Änderungen speichern")
            }

            OutlinedButton(
                onClick = {
                    onResetJournal()
                    onBack()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.RestartAlt, contentDescription = null)
                Text("  Sync-Journal zurücksetzen & neu abgleichen")
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedButton(
                onClick = { confirmDelete = true },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = null)
                Text("  Verknüpfung entfernen (Dateien bleiben erhalten)")
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Ordnerpaar entfernen?") },
            text = { Text("Es wird nur die Sync-Verknüpfung gelöscht. Deine lokalen Dateien und die Dateien in OpenCloud bleiben unberührt.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        onDelete()
                        onBack()
                    }
                ) {
                    Text("Entfernen", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") }
            }
        )
    }
}
