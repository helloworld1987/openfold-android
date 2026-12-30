package dev.openfold.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncMode
import dev.openfold.app.network.SpaceDrive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddPairWizardScreen(
    remoteState: RemoteBrowserState,
    localState: LocalBrowserState,
    onLoadSpaces: () -> Unit,
    onSelectSpace: (SpaceDrive) -> Unit,
    onOpenRemoteSubdir: (String) -> Unit,
    onNavigateRemoteUp: () -> Unit,
    onCreateRemoteFolder: (String) -> Unit,
    onBrowseLocal: (String) -> Unit,
    onNavigateLocalUp: () -> Unit,
    onCreateLocalFolder: (String) -> Unit,
    onCancel: () -> Unit,
    onConfirm: (
        label: String,
        space: SpaceDrive,
        remotePath: String,
        localPath: String,
        syncMode: SyncMode,
        conflictPolicy: ConflictPolicy,
        allowRemoteDelete: Boolean,
        realtimeEnabled: Boolean,
        wifiOnly: Boolean,
        ignorePatterns: String
    ) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    var chosenSpace by remember { mutableStateOf<SpaceDrive?>(null) }
    var chosenRemotePath by remember { mutableStateOf("") }
    var chosenLocalPath by remember { mutableStateOf(localState.currentDirPath) }

    var label by remember { mutableStateOf("") }
    var syncMode by remember { mutableStateOf(SyncMode.TWO_WAY) }
    var conflictPolicy by remember { mutableStateOf(ConflictPolicy.KEEP_BOTH_CONFLICT_COPY) }
    var allowRemoteDelete by remember { mutableStateOf(true) }
    var realtimeEnabled by remember { mutableStateOf(true) }
    var wifiOnly by remember { mutableStateOf(false) }
    var ignorePatterns by remember { mutableStateOf(FolderPairEntity.DEFAULT_IGNORE_PATTERNS) }

    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        onLoadSpaces()
        onBrowseLocal(LocalBrowserState.defaultDocumentsPath())
    }

    val title = when (step) {
        0 -> "1/3 · OpenCloud-Ordner wählen"
        1 -> "2/3 · Lokalen Ordner wählen"
        else -> "3/3 · Sync-Optionen"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(
                        onClick = {
                            when {
                                step == 0 && remoteState.selectedSpace != null -> onNavigateRemoteUp()
                                step > 0 -> step--
                                else -> onCancel()
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Zurück")
                    }
                },
                actions = {
                    if (step == 0 && remoteState.selectedSpace != null) {
                        IconButton(onClick = {
                            newFolderName = ""
                            showNewFolderDialog = true
                        }) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = "Remote-Ordner erstellen")
                        }
                    } else if (step == 0) {
                        IconButton(onClick = onLoadSpaces) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Neu laden")
                        }
                    } else if (step == 1) {
                        IconButton(onClick = {
                            newFolderName = ""
                            showNewFolderDialog = true
                        }) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = "Lokalen Ordner erstellen")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (step) {
                0 -> {
                    // Step 1: Remote Space & Folder browser
                    val space = remoteState.selectedSpace
                    if (space != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = space.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = "/${remoteState.currentPath}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                                Button(
                                    onClick = {
                                        chosenSpace = space
                                        chosenRemotePath = remoteState.currentPath
                                        if (label.isBlank()) {
                                            label = remoteState.currentPath.substringAfterLast('/').ifEmpty { space.name }
                                        }
                                        step = 1
                                    }
                                ) {
                                    Text("Diesen wählen")
                                }
                            }
                        }
                    }

                    if (remoteState.errorMessage != null) {
                        Text(
                            text = remoteState.errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp)
                        )
                    }

                    if (remoteState.isLoading) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    } else if (space == null) {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(remoteState.spaces, key = { it.id }) { s ->
                                ListItem(
                                    headlineContent = { Text(s.name, fontWeight = FontWeight.Medium) },
                                    supportingContent = {
                                        Text(
                                            when (s.driveType) {
                                                "personal" -> "Persönlicher Space"
                                                "project" -> "Projekt-Space"
                                                else -> s.driveType
                                            }
                                        )
                                    },
                                    leadingContent = {
                                        Icon(Icons.Outlined.CloudQueue, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    },
                                    modifier = Modifier.clickable { onSelectSpace(s) }
                                )
                                HorizontalDivider()
                            }
                        }
                    } else {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            item(key = "up") {
                                ListItem(
                                    headlineContent = { Text(".. (eine Ebene hoch)") },
                                    leadingContent = { Icon(Icons.Outlined.FolderCopy, contentDescription = null) },
                                    modifier = Modifier.clickable { onNavigateRemoteUp() }
                                )
                                HorizontalDivider()
                            }
                            if (remoteState.subdirectories.isEmpty()) {
                                item(key = "no-subdirs") {
                                    Text(
                                        text = "Keine weiteren Unterordner. Tippe oben auf „Diesen wählen“.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(20.dp)
                                    )
                                }
                            } else {
                                items(remoteState.subdirectories, key = { it.relativePath }) { dir ->
                                    ListItem(
                                        headlineContent = { Text(dir.name) },
                                        leadingContent = {
                                            Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        },
                                        modifier = Modifier.clickable { onOpenRemoteSubdir(dir.relativePath) }
                                    )
                                    HorizontalDivider()
                                }
                            }
                        }
                    }
                }

                1 -> {
                    // Step 2: Local Android folder picker
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Lokaler Zielordner",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                Text(
                                    text = localState.currentDirPath.removePrefix("/storage/emulated/0").ifEmpty { "/" },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                            Button(
                                onClick = {
                                    chosenLocalPath = localState.currentDirPath
                                    step = 2
                                }
                            ) {
                                Text("Hierhin syncen")
                            }
                        }
                    }

                    if (localState.errorMessage != null) {
                        Text(
                            text = localState.errorMessage,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        item(key = "local-up") {
                            ListItem(
                                headlineContent = { Text(".. (eine Ebene hoch)") },
                                leadingContent = { Icon(Icons.Outlined.FolderCopy, contentDescription = null) },
                                modifier = Modifier.clickable { onNavigateLocalUp() }
                            )
                            HorizontalDivider()
                        }
                        items(localState.subdirectories, key = { it.absolutePath }) { dir ->
                            ListItem(
                                headlineContent = { Text(dir.name) },
                                leadingContent = {
                                    Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                },
                                modifier = Modifier.clickable { onBrowseLocal(dir.absolutePath) }
                            )
                            HorizontalDivider()
                        }
                    }
                }

                else -> {
                    // Step 3: Options & Obsidian preset
                    val space = chosenSpace
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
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

                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Remote: ${space?.name} / $chosenRemotePath", style = MaterialTheme.typography.bodySmall)
                                Text("Lokal: ${chosenLocalPath.removePrefix("/storage/emulated/0")}", style = MaterialTheme.typography.bodySmall)
                            }
                        }

                        Text("Sync-Richtung", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = syncMode == SyncMode.TWO_WAY,
                                onClick = { syncMode = SyncMode.TWO_WAY },
                                label = { Text("2-Wege") }
                            )
                            FilterChip(
                                selected = syncMode == SyncMode.DOWNLOAD_ONLY,
                                onClick = { syncMode = SyncMode.DOWNLOAD_ONLY },
                                label = { Text("Nur Download") }
                            )
                            FilterChip(
                                selected = syncMode == SyncMode.UPLOAD_ONLY,
                                onClick = { syncMode = SyncMode.UPLOAD_ONLY },
                                label = { Text("Nur Upload") }
                            )
                        }

                        Text("Bei Konflikten", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = conflictPolicy == ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
                                onClick = { conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY },
                                label = { Text("Konflikt-Kopie") }
                            )
                            FilterChip(
                                selected = conflictPolicy == ConflictPolicy.REMOTE_WINS,
                                onClick = { conflictPolicy = ConflictPolicy.REMOTE_WINS },
                                label = { Text("Server gewinnt") }
                            )
                            FilterChip(
                                selected = conflictPolicy == ConflictPolicy.LOCAL_WINS,
                                onClick = { conflictPolicy = ConflictPolicy.LOCAL_WINS },
                                label = { Text("Lokal gewinnt") }
                            )
                        }

                        SwitchRow(
                            title = "Echtzeiterkennung (FileObserver)",
                            subtitle = "Lokale Änderungen automatisch nach 2 Sek. hochladen",
                            checked = realtimeEnabled,
                            onCheckedChange = { realtimeEnabled = it }
                        )
                        SwitchRow(
                            title = "Löschungen auf Server übernehmen",
                            subtitle = "OpenCloud behält gelöschte Dateien im Papierkorb",
                            checked = allowRemoteDelete,
                            onCheckedChange = { allowRemoteDelete = it }
                        )
                        SwitchRow(
                            title = "Nur im WLAN automatisch syncen",
                            subtitle = "Manueller Sync funktioniert weiterhin mobil",
                            checked = wifiOnly,
                            onCheckedChange = { wifiOnly = it }
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Ignorierte Dateien", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
                            OutlinedButton(
                                onClick = { ignorePatterns = FolderPairEntity.OBSIDIAN_IGNORE_PATTERNS }
                            ) {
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

                        Spacer(modifier = Modifier.height(6.dp))

                        Button(
                            onClick = {
                                if (space != null) {
                                    onConfirm(
                                        label,
                                        space,
                                        chosenRemotePath,
                                        chosenLocalPath,
                                        syncMode,
                                        conflictPolicy,
                                        allowRemoteDelete,
                                        realtimeEnabled,
                                        wifiOnly,
                                        ignorePatterns
                                    )
                                }
                            },
                            enabled = space != null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(52.dp)
                        ) {
                            Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Speichern & ersten Sync starten")
                        }
                    }
                }
            }
        }
    }

    if (showNewFolderDialog) {
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text(if (step == 0) "Neuer OpenCloud-Ordner" else "Neuer lokaler Ordner") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Ordnername") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (step == 0) onCreateRemoteFolder(newFolderName) else onCreateLocalFolder(newFolderName)
                        showNewFolderDialog = false
                    }
                ) {
                    Text("Erstellen")
                }
            },
            dismissButton = {
                TextButton(onClick = { showNewFolderDialog = false }) { Text("Abbrechen") }
            }
        )
    }
}

@Composable
internal fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
