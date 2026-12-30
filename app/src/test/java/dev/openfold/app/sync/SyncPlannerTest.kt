package dev.openfold.app.sync

import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.SyncMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncPlannerTest {

    @Test
    fun detectsNewLocalAndNewRemoteFiles() {
        val actions = SyncPlanner.plan(
            localMap = mapOf(
                "local-new.md" to LocalItem("local-new.md", false, 100, 10_000L)
            ),
            remoteMap = mapOf(
                "remote-new.md" to RemoteItem("remote-new.md", false, "etag-1", "id-1", 200, 20_000L)
            ),
            journalMap = emptyMap(),
            mode = SyncMode.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
            allowRemoteDelete = true
        )

        assertEquals(2, actions.size)
        val upload = actions.filterIsInstance<SyncAction.Upload>().single()
        assertEquals("local-new.md", upload.relativePath)
        assertTrue(upload.createOnly)

        val download = actions.filterIsInstance<SyncAction.Download>().single()
        assertEquals("remote-new.md", download.relativePath)
    }

    @Test
    fun detectsConflictWhenBothSidesModified() {
        val journal = mapOf(
            "note.md" to JournalItem("note.md", false, "id-1", "etag-v1", 10_000L, 10_000L, 100)
        )
        val local = mapOf(
            "note.md" to LocalItem("note.md", false, 140, 20_000L)
        )
        val remote = mapOf(
            "note.md" to RemoteItem("note.md", false, "etag-v2", "id-1", 160, 25_000L)
        )

        val actions = SyncPlanner.plan(
            localMap = local,
            remoteMap = remote,
            journalMap = journal,
            mode = SyncMode.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
            allowRemoteDelete = true
        )

        assertEquals(1, actions.size)
        assertTrue(actions.first() is SyncAction.ResolveConflict)
    }

    @Test
    fun preservesRemoteEditWhenFileDeletedLocally() {
        val journal = mapOf(
            "note.md" to JournalItem("note.md", false, "id-1", "etag-v1", 10_000L, 10_000L, 100)
        )
        val remote = mapOf(
            "note.md" to RemoteItem("note.md", false, "etag-v2", "id-1", 150, 30_000L)
        )

        val actions = SyncPlanner.plan(
            localMap = emptyMap(),
            remoteMap = remote,
            journalMap = journal,
            mode = SyncMode.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
            allowRemoteDelete = true
        )

        assertEquals(1, actions.size)
        assertTrue(actions.first() is SyncAction.Download)
    }

    @Test
    fun deletesRemoteWhenDeletedLocallyAndUnchangedRemotely() {
        val journal = mapOf(
            "old.md" to JournalItem("old.md", false, "id-1", "etag-v1", 10_000L, 10_000L, 100)
        )
        val remote = mapOf(
            "old.md" to RemoteItem("old.md", false, "etag-v1", "id-1", 100, 10_000L)
        )

        val actions = SyncPlanner.plan(
            localMap = emptyMap(),
            remoteMap = remote,
            journalMap = journal,
            mode = SyncMode.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
            allowRemoteDelete = true
        )

        val del = actions.single() as SyncAction.DeleteRemote
        assertEquals("old.md", del.relativePath)
        assertEquals("etag-v1", del.expectedRemoteEtag)
    }

    @Test
    fun ordersDirCreationShallowToDeepAndDeletionDeepToShallow() {
        val actions = SyncPlanner.plan(
            localMap = mapOf(
                "a" to LocalItem("a", true, 0, 1000L),
                "a/b" to LocalItem("a/b", true, 0, 1000L),
                "a/b/file.md" to LocalItem("a/b/file.md", false, 50, 1000L)
            ),
            remoteMap = mapOf(
                "old" to RemoteItem("old", true, "e1", "1", 0, 1000L),
                "old/sub" to RemoteItem("old/sub", true, "e2", "2", 0, 1000L),
                "old/sub/x.md" to RemoteItem("old/sub/x.md", false, "e3", "3", 10, 1000L)
            ),
            journalMap = mapOf(
                "old" to JournalItem("old", true, "1", "e1", 1000L, 1000L, 0),
                "old/sub" to JournalItem("old/sub", true, "2", "e2", 1000L, 1000L, 0),
                "old/sub/x.md" to JournalItem("old/sub/x.md", false, "3", "e3", 1000L, 1000L, 10)
            ),
            mode = SyncMode.TWO_WAY,
            conflictPolicy = ConflictPolicy.KEEP_BOTH_CONFLICT_COPY,
            allowRemoteDelete = true
        )

        val paths = actions.map { "${it.javaClass.simpleName}:${it.relativePath}" }
        assertEquals(
            listOf(
                "CreateRemoteDir:a",
                "CreateRemoteDir:a/b",
                "Upload:a/b/file.md",
                "DeleteRemote:old/sub/x.md",
                "DeleteRemote:old/sub",
                "DeleteRemote:old"
            ),
            paths
        )
    }

    @Test
    fun buildsReadableConflictFileNames() {
        assertEquals(
            "Daily Note.conflict-20261230-112045.md",
            SyncPlanner.buildConflictFileName("Daily Note.md", "20261230-112045")
        )
        assertEquals(
            "README.conflict-20261230-112045",
            SyncPlanner.buildConflictFileName("README", "20261230-112045")
        )
    }
}
