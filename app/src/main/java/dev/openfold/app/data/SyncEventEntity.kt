package dev.openfold.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class SyncEventType {
    UPLOAD,
    DOWNLOAD,
    DELETE_LOCAL,
    DELETE_REMOTE,
    CONFLICT,
    MKDIR,
    ERROR,
    INFO
}

@Entity(
    tableName = "sync_events",
    indices = [Index("timestampMs"), Index("pairId")]
)
data class SyncEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pairId: Long,
    val pairLabel: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val type: SyncEventType,
    val relativePath: String,
    val detail: String
)
