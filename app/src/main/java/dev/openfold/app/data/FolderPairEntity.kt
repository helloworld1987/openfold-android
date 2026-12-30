package dev.openfold.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class SyncMode {
    TWO_WAY,
    DOWNLOAD_ONLY,
    UPLOAD_ONLY
}

enum class ConflictPolicy {
    KEEP_BOTH_CONFLICT_COPY,
    LOCAL_WINS,
    REMOTE_WINS
}

@Entity(tableName = "folder_pairs")
data class FolderPairEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val spaceId: String,
    val spaceName: String,
    val spaceDavUrl: String,
    val remotePath: String, // relative to space root, e.g. "Notes/Obsidian" or ""
    val localPath: String,  // e.g. "/storage/emulated/0/Documents/Obsidian"
    val syncMode: SyncMode = SyncMode.TWO_WAY,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
    val allowRemoteDelete: Boolean = true,
    val realtimeEnabled: Boolean = true,
    val wifiOnly: Boolean = false,
    val ignorePatterns: String = DEFAULT_IGNORE_PATTERNS,
    val lastRootEtag: String? = null,
    val lastSyncAtEpochMs: Long = 0L,
    val lastSyncSummary: String = "Noch nicht synchronisiert",
    val lastError: String? = null,
    val enabled: Boolean = true
) {
    companion object {
        const val DEFAULT_IGNORE_PATTERNS = ".DS_Store\nThumbs.db\n*.tmp\n*.part\n.syncthing.*"
        const val OBSIDIAN_IGNORE_PATTERNS =
            ".DS_Store\nThumbs.db\n*.tmp\n*.part\n.obsidian/workspace.json\n.obsidian/workspace-mobile.json\n.trash/"
    }
}
