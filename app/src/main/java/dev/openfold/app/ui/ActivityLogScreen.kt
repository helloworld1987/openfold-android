package dev.openfold.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openfold.app.data.SyncEventEntity
import dev.openfold.app.data.SyncEventType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class LogFilter { ALL, CONFLICTS, ERRORS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityLogScreen(
    events: List<SyncEventEntity>,
    onBack: () -> Unit,
    onClearLogs: () -> Unit
) {
    var filter by remember { mutableStateOf(LogFilter.ALL) }

    val filtered = remember(events, filter) {
        when (filter) {
            LogFilter.ALL -> events
            LogFilter.CONFLICTS -> events.filter { it.type == SyncEventType.CONFLICT }
            LogFilter.ERRORS -> events.filter { it.type == SyncEventType.ERROR }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Aktivitäten & Konflikte", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Zurück")
                    }
                },
                actions = {
                    if (events.isNotEmpty()) {
                        IconButton(onClick = onClearLogs) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = "Log leeren")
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
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(selected = filter == LogFilter.ALL, onClick = { filter = LogFilter.ALL }, label = { Text("Alle") })
                FilterChip(selected = filter == LogFilter.CONFLICTS, onClick = { filter = LogFilter.CONFLICTS }, label = { Text("Konflikte") })
                FilterChip(selected = filter == LogFilter.ERRORS, onClick = { filter = LogFilter.ERRORS }, label = { Text("Fehler") })
            }

            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Keine Einträge",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(filtered, key = { it.id }) { ev ->
                        val (icon, tint) = when (ev.type) {
                            SyncEventType.UPLOAD -> Icons.Outlined.CloudUpload to MaterialTheme.colorScheme.primary
                            SyncEventType.DOWNLOAD -> Icons.Outlined.CloudDownload to MaterialTheme.colorScheme.secondary
                            SyncEventType.DELETE_LOCAL,
                            SyncEventType.DELETE_REMOTE -> Icons.Outlined.DeleteOutline to MaterialTheme.colorScheme.onSurfaceVariant
                            SyncEventType.CONFLICT -> Icons.Outlined.WarningAmber to MaterialTheme.colorScheme.tertiary
                            SyncEventType.ERROR -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
                            SyncEventType.MKDIR -> Icons.Outlined.CreateNewFolder to MaterialTheme.colorScheme.primary
                            SyncEventType.INFO -> Icons.Outlined.Info to MaterialTheme.colorScheme.onSurfaceVariant
                        }

                        ListItem(
                            headlineContent = {
                                Text(
                                    text = ev.relativePath.ifEmpty { ev.pairLabel },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            supportingContent = {
                                Text(
                                    text = "${ev.pairLabel} · ${ev.detail}",
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            trailingContent = {
                                Text(
                                    text = LOG_TIME_FMT.format(Instant.ofEpochMilli(ev.timestampMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            leadingContent = {
                                Icon(icon, contentDescription = null, tint = tint)
                            }
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

private val LOG_TIME_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault())
