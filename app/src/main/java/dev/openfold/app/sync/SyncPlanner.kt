package dev.openfold.app.sync

import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.SyncMode
import kotlin.math.abs

data class LocalItem(
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mtimeMs: Long
)

data class RemoteItem(
    val relativePath: String,
    val isDirectory: Boolean,
    val etag: String,
    val fileId: String,
    val sizeBytes: Long,
    val mtimeMs: Long,
    val sha1: String? = null
)

data class JournalItem(
    val relativePath: String,
    val isDirectory: Boolean,
    val remoteFileId: String,
    val remoteEtag: String,
    val remoteMtimeMs: Long,
    val localMtimeMs: Long,
    val sizeBytes: Long,
    val sha1: String? = null
)

sealed interface SyncAction {
    val relativePath: String

    data class CreateRemoteDir(override val relativePath: String) : SyncAction
    data class CreateLocalDir(override val relativePath: String, val remote: RemoteItem) : SyncAction
    data class Upload(
        override val relativePath: String,
        val expectedRemoteEtag: String?,
        val createOnly: Boolean
    ) : SyncAction

    data class Download(
        override val relativePath: String,
        val remote: RemoteItem
    ) : SyncAction

    data class DeleteRemote(
        override val relativePath: String,
        val expectedRemoteEtag: String?,
        val isDirectory: Boolean
    ) : SyncAction

    data class DeleteLocal(
        override val relativePath: String,
        val isDirectory: Boolean
    ) : SyncAction

    data class ResolveConflict(
        override val relativePath: String,
        val local: LocalItem,
        val remote: RemoteItem,
        val policy: ConflictPolicy
    ) : SyncAction

    data class Adopt(
        override val relativePath: String,
        val local: LocalItem,
        val remote: RemoteItem
    ) : SyncAction

    data class RemoveJournalOnly(override val relativePath: String) : SyncAction
}

/**
 * Pure 3-way synchronization planner (Local vs. Journal vs. Remote).
 * Produces an ordered list of actions safe to execute without parent-missing or child-blocking errors.
 */
object SyncPlanner {

    const val MTIME_TOLERANCE_MS = 2_000L

    fun plan(
        localMap: Map<String, LocalItem>,
        remoteMap: Map<String, RemoteItem>,
        journalMap: Map<String, JournalItem>,
        mode: SyncMode,
        conflictPolicy: ConflictPolicy,
        allowRemoteDelete: Boolean
    ): List<SyncAction> {
        val allPaths = LinkedHashSet<String>().apply {
            addAll(localMap.keys)
            addAll(remoteMap.keys)
            addAll(journalMap.keys)
        }

        val dirCreates = mutableListOf<SyncAction>()
        val fileOps = mutableListOf<SyncAction>()
        val deletes = mutableListOf<SyncAction>()
        val journalCleanups = mutableListOf<SyncAction>()

        for (path in allPaths) {
            val local = localMap[path]
            val remote = remoteMap[path]
            val journal = journalMap[path]

            val action = decideForPath(
                path = path,
                local = local,
                remote = remote,
                journal = journal,
                mode = mode,
                conflictPolicy = conflictPolicy,
                allowRemoteDelete = allowRemoteDelete
            ) ?: continue

            when (action) {
                is SyncAction.CreateLocalDir,
                is SyncAction.CreateRemoteDir -> dirCreates += action
                is SyncAction.DeleteLocal,
                is SyncAction.DeleteRemote -> deletes += action
                is SyncAction.RemoveJournalOnly -> journalCleanups += action
                else -> fileOps += action
            }
        }

        // Order:
        // 1) Create directories shallow -> deep
        // 2) Files (downloads, uploads, conflicts, adopts)
        // 3) Delete files first, then directories deep -> shallow
        // 4) Cleanup stale journal rows
        val ordered = mutableListOf<SyncAction>()
        ordered += dirCreates.sortedBy { depthOf(it.relativePath) }
        ordered += fileOps.sortedBy { it.relativePath }
        ordered += deletes.sortedWith(
            compareBy<SyncAction> { isDirDelete(it) } // files (false) before dirs (true)
                .thenByDescending { depthOf(it.relativePath) }
        )
        ordered += journalCleanups
        return ordered
    }

    private fun decideForPath(
        path: String,
        local: LocalItem?,
        remote: RemoteItem?,
        journal: JournalItem?,
        mode: SyncMode,
        conflictPolicy: ConflictPolicy,
        allowRemoteDelete: Boolean
    ): SyncAction? {
        // Case 1: Both gone -> clean up journal
        if (local == null && remote == null) {
            return if (journal != null) SyncAction.RemoveJournalOnly(path) else null
        }

        // Case 2: Type mismatch (file on one side, directory on the other)
        if (local != null && remote != null && local.isDirectory != remote.isDirectory) {
            return when (mode) {
                SyncMode.DOWNLOAD_ONLY -> if (remote.isDirectory) {
                    SyncAction.CreateLocalDir(path, remote)
                } else {
                    SyncAction.Download(path, remote)
                }
                SyncMode.UPLOAD_ONLY -> if (local.isDirectory) {
                    SyncAction.CreateRemoteDir(path)
                } else {
                    SyncAction.Upload(path, expectedRemoteEtag = null, createOnly = false)
                }
                SyncMode.TWO_WAY -> SyncAction.ResolveConflict(path, local, remote, conflictPolicy)
            }
        }

        // Case 3: Directories
        val isDir = local?.isDirectory ?: remote?.isDirectory ?: journal?.isDirectory ?: false
        if (isDir) {
            return decideDirectory(path, local, remote, journal, mode, allowRemoteDelete)
        }

        // Case 4: Regular files
        return decideFile(path, local, remote, journal, mode, conflictPolicy, allowRemoteDelete)
    }

    private fun decideDirectory(
        path: String,
        local: LocalItem?,
        remote: RemoteItem?,
        journal: JournalItem?,
        mode: SyncMode,
        allowRemoteDelete: Boolean
    ): SyncAction? {
        return when {
            local != null && remote != null -> {
                if (journal == null || journal.remoteEtag != remote.etag) {
                    SyncAction.Adopt(path, local, remote)
                } else {
                    null
                }
            }

            local != null && remote == null -> {
                if (journal == null) {
                    // Created locally
                    if (mode == SyncMode.DOWNLOAD_ONLY) null else SyncAction.CreateRemoteDir(path)
                } else {
                    // Deleted remotely
                    when (mode) {
                        SyncMode.UPLOAD_ONLY -> SyncAction.CreateRemoteDir(path)
                        SyncMode.TWO_WAY, SyncMode.DOWNLOAD_ONLY -> SyncAction.DeleteLocal(path, isDirectory = true)
                    }
                }
            }

            local == null && remote != null -> {
                if (journal == null) {
                    // Created remotely
                    if (mode == SyncMode.UPLOAD_ONLY) null else SyncAction.CreateLocalDir(path, remote)
                } else {
                    // Deleted locally
                    when (mode) {
                        SyncMode.DOWNLOAD_ONLY -> SyncAction.CreateLocalDir(path, remote)
                        SyncMode.TWO_WAY, SyncMode.UPLOAD_ONLY -> {
                            if (allowRemoteDelete) {
                                SyncAction.DeleteRemote(path, expectedRemoteEtag = null, isDirectory = true)
                            } else {
                                SyncAction.CreateLocalDir(path, remote)
                            }
                        }
                    }
                }
            }

            else -> null
        }
    }

    private fun decideFile(
        path: String,
        local: LocalItem?,
        remote: RemoteItem?,
        journal: JournalItem?,
        mode: SyncMode,
        conflictPolicy: ConflictPolicy,
        allowRemoteDelete: Boolean
    ): SyncAction? {
        return when {
            // Only exists locally
            local != null && remote == null -> {
                if (journal == null) {
                    // Brand new local file
                    if (mode == SyncMode.DOWNLOAD_ONLY) null
                    else SyncAction.Upload(path, expectedRemoteEtag = null, createOnly = true)
                } else {
                    // Existed before, now gone remotely
                    val localModified = isLocalModified(local, journal)
                    when (mode) {
                        SyncMode.UPLOAD_ONLY -> SyncAction.Upload(path, expectedRemoteEtag = null, createOnly = false)
                        SyncMode.DOWNLOAD_ONLY -> SyncAction.DeleteLocal(path, isDirectory = false)
                        SyncMode.TWO_WAY -> {
                            if (localModified) {
                                // Remote deleted, but user edited locally -> preserve user's edit by re-uploading
                                SyncAction.Upload(path, expectedRemoteEtag = null, createOnly = true)
                            } else {
                                SyncAction.DeleteLocal(path, isDirectory = false)
                            }
                        }
                    }
                }
            }

            // Only exists remotely
            local == null && remote != null -> {
                if (journal == null) {
                    // Brand new remote file
                    if (mode == SyncMode.UPLOAD_ONLY) null
                    else SyncAction.Download(path, remote)
                } else {
                    // Existed before, now gone locally
                    val remoteModified = isRemoteModified(remote, journal)
                    when (mode) {
                        SyncMode.DOWNLOAD_ONLY -> SyncAction.Download(path, remote)
                        SyncMode.UPLOAD_ONLY -> {
                            if (allowRemoteDelete) {
                                SyncAction.DeleteRemote(path, expectedRemoteEtag = remote.etag, isDirectory = false)
                            } else {
                                null
                            }
                        }
                        SyncMode.TWO_WAY -> {
                            if (remoteModified) {
                                // Locally deleted, but remote got updated -> download remote to avoid losing new remote edits
                                SyncAction.Download(path, remote)
                            } else if (allowRemoteDelete) {
                                SyncAction.DeleteRemote(path, expectedRemoteEtag = journal.remoteEtag, isDirectory = false)
                            } else {
                                SyncAction.Download(path, remote)
                            }
                        }
                    }
                }
            }

            // Exists on both sides
            local != null && remote != null -> {
                if (journal == null) {
                    // Initial sync where file already exists on both sides
                    when (mode) {
                        SyncMode.DOWNLOAD_ONLY -> SyncAction.Download(path, remote)
                        SyncMode.UPLOAD_ONLY -> SyncAction.Upload(path, expectedRemoteEtag = remote.etag, createOnly = false)
                        SyncMode.TWO_WAY -> {
                            // If size & timestamp match closely, adopt directly; otherwise ResolveConflict
                            // (SyncEngine will also check SHA-1 equality before actually creating a conflict copy)
                            if (local.sizeBytes == remote.sizeBytes &&
                                abs(local.mtimeMs - remote.mtimeMs) <= MTIME_TOLERANCE_MS
                            ) {
                                SyncAction.Adopt(path, local, remote)
                            } else {
                                SyncAction.ResolveConflict(path, local, remote, conflictPolicy)
                            }
                        }
                    }
                } else {
                    val localModified = isLocalModified(local, journal)
                    val remoteModified = isRemoteModified(remote, journal)

                    when {
                        !localModified && !remoteModified -> null

                        localModified && !remoteModified -> {
                            if (mode == SyncMode.DOWNLOAD_ONLY) null
                            else SyncAction.Upload(
                                relativePath = path,
                                expectedRemoteEtag = journal.remoteEtag,
                                createOnly = false
                            )
                        }

                        !localModified && remoteModified -> {
                            if (mode == SyncMode.UPLOAD_ONLY) null
                            else SyncAction.Download(path, remote)
                        }

                        else -> {
                            // Both modified!
                            when (mode) {
                                SyncMode.DOWNLOAD_ONLY -> SyncAction.Download(path, remote)
                                SyncMode.UPLOAD_ONLY -> SyncAction.Upload(
                                    relativePath = path,
                                    expectedRemoteEtag = remote.etag,
                                    createOnly = false
                                )
                                SyncMode.TWO_WAY -> SyncAction.ResolveConflict(path, local, remote, conflictPolicy)
                            }
                        }
                    }
                }
            }

            else -> null
        }
    }

    private fun isLocalModified(local: LocalItem, journal: JournalItem): Boolean {
        if (local.sizeBytes != journal.sizeBytes) return true
        return abs(local.mtimeMs - journal.localMtimeMs) > MTIME_TOLERANCE_MS
    }

    private fun isRemoteModified(remote: RemoteItem, journal: JournalItem): Boolean {
        if (remote.etag.isNotBlank() && journal.remoteEtag.isNotBlank()) {
            return remote.etag != journal.remoteEtag
        }
        return remote.sizeBytes != journal.sizeBytes ||
            abs(remote.mtimeMs - journal.remoteMtimeMs) > MTIME_TOLERANCE_MS
    }

    private fun depthOf(path: String): Int = path.count { it == '/' }

    private fun isDirDelete(action: SyncAction): Boolean = when (action) {
        is SyncAction.DeleteLocal -> action.isDirectory
        is SyncAction.DeleteRemote -> action.isDirectory
        else -> false
    }

    fun buildConflictFileName(fileName: String, timestampTag: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) {
            val stem = fileName.substring(0, dot)
            val ext = fileName.substring(dot)
            "$stem.conflict-$timestampTag$ext"
        } else {
            "$fileName.conflict-$timestampTag"
        }
    }
}
