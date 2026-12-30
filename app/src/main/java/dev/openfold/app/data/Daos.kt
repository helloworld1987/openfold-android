package dev.openfold.app.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderPairDao {
    @Query("SELECT * FROM folder_pairs ORDER BY id ASC")
    fun observeAll(): Flow<List<FolderPairEntity>>

    @Query("SELECT * FROM folder_pairs ORDER BY id ASC")
    suspend fun getAll(): List<FolderPairEntity>

    @Query("SELECT * FROM folder_pairs WHERE enabled = 1 ORDER BY id ASC")
    suspend fun getEnabled(): List<FolderPairEntity>

    @Query("SELECT * FROM folder_pairs WHERE id = :id")
    suspend fun getById(id: Long): FolderPairEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(pair: FolderPairEntity): Long

    @Update
    suspend fun update(pair: FolderPairEntity)

    @Delete
    suspend fun delete(pair: FolderPairEntity)

    @Query(
        """
        UPDATE folder_pairs
        SET lastRootEtag = :rootEtag,
            lastSyncAtEpochMs = :syncedAtMs,
            lastSyncSummary = :summary,
            lastError = :error
        WHERE id = :pairId
        """
    )
    suspend fun updateSyncResult(
        pairId: Long,
        rootEtag: String?,
        syncedAtMs: Long,
        summary: String,
        error: String?
    )
}

@Dao
interface SyncEntryDao {
    @Query("SELECT * FROM sync_entries WHERE pairId = :pairId")
    suspend fun getAllForPair(pairId: Long): List<SyncEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SyncEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<SyncEntryEntity>)

    @Query("DELETE FROM sync_entries WHERE pairId = :pairId AND relativePath = :relativePath")
    suspend fun deleteEntry(pairId: Long, relativePath: String)

    @Query("DELETE FROM sync_entries WHERE pairId = :pairId")
    suspend fun deleteAllForPair(pairId: Long)
}

@Dao
interface SyncEventDao {
    @Query("SELECT * FROM sync_events ORDER BY timestampMs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 250): Flow<List<SyncEventEntity>>

    @Query("SELECT * FROM sync_events WHERE type = 'CONFLICT' ORDER BY timestampMs DESC LIMIT :limit")
    fun observeConflicts(limit: Int = 100): Flow<List<SyncEventEntity>>

    @Insert
    suspend fun insert(event: SyncEventEntity)

    @Query("DELETE FROM sync_events WHERE id NOT IN (SELECT id FROM sync_events ORDER BY timestampMs DESC, id DESC LIMIT :keep)")
    suspend fun pruneOld(keep: Int = 500)

    @Query("DELETE FROM sync_events")
    suspend fun clearAll()
}
