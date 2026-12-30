package dev.openfold.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters

class Converters {
    @TypeConverter fun fromSyncMode(v: SyncMode): String = v.name
    @TypeConverter fun toSyncMode(v: String): SyncMode = SyncMode.valueOf(v)

    @TypeConverter fun fromConflictPolicy(v: ConflictPolicy): String = v.name
    @TypeConverter fun toConflictPolicy(v: String): ConflictPolicy = ConflictPolicy.valueOf(v)

    @TypeConverter fun fromSyncEventType(v: SyncEventType): String = v.name
    @TypeConverter fun toSyncEventType(v: String): SyncEventType = SyncEventType.valueOf(v)
}

@Database(
    entities = [
        FolderPairEntity::class,
        SyncEntryEntity::class,
        SyncEventEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class OpenFoldDatabase : RoomDatabase() {
    abstract fun folderPairDao(): FolderPairDao
    abstract fun syncEntryDao(): SyncEntryDao
    abstract fun syncEventDao(): SyncEventDao

    companion object {
        fun create(context: Context): OpenFoldDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                OpenFoldDatabase::class.java,
                "openfold.db"
            ).build()
        }
    }
}
