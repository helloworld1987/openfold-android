package dev.openfold.app.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "sync_entries",
    primaryKeys = ["pairId", "relativePath"],
    foreignKeys = [
        ForeignKey(
            entity = FolderPairEntity::class,
            parentColumns = ["id"],
            childColumns = ["pairId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("pairId")]
)
data class SyncEntryEntity(
    val pairId: Long,
    val relativePath: String,
    val isDirectory: Boolean,
    val remoteFileId: String,
    val remoteEtag: String,
    val remoteMtimeMs: Long,
    val localMtimeMs: Long,
    val sizeBytes: Long,
    val sha1: String? = null
)
