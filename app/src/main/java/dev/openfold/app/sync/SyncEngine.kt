package dev.openfold.app.sync

import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.FolderPairDao
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncEntryDao
import dev.openfold.app.data.SyncEntryEntity
import dev.openfold.app.data.SyncEventDao
import dev.openfold.app.data.SyncEventEntity
import dev.openfold.app.data.SyncEventType
import dev.openfold.app.network.DeleteResult
import dev.openfold.app.network.OpenCloudApi
import dev.openfold.app.network.OpenCloudHttpException
import dev.openfold.app.network.RemoteEntry
import dev.openfold.app.network.UploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Suppresses FileObserver feedback loops while OpenFold writes/deletes local files itself.
 */
class LocalWriteGuard {
    private val suppressedUntil = ConcurrentHashMap<String, Long>()

    fun suppress(file: File, durationMs: Long = 4_000L) {
        val until = System.currentTimeMillis() + durationMs
        suppressedUntil[file.absolutePath] = until
        file.parentFile?.let { parent ->
            suppressedUntil[parent.absolutePath] = until
        }
    }

    fun isSuppressed(absolutePath: String): Boolean {
        val now = System.currentTimeMillis()
        val until = suppressedUntil[absolutePath] ?: return false
        if (until >= now) return true
        suppressedUntil.remove(absolutePath, until)
        return false
    }

    fun cleanup() {
        val now = System.currentTimeMillis()
        suppressedUntil.entries.removeIf { it.value < now }
    }
}

data class SyncRunSummary(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val deletedLocal: Int = 0,
    val deletedRemote: Int = 0,
    val conflicts: Int = 0,
    val errors: Int = 0,
    val skippedRemoteScan: Boolean = false
) {
    val totalChanges: Int get() = uploaded + downloaded + deletedLocal + deletedRemote + conflicts

    fun toHumanReadable(): String {
        if (errors > 0) {
            return "Fehler ($errors), ↑$uploaded ↓$downloaded"
        }
        if (totalChanges == 0) {
            return "Aktuell"
        }
        val parts = buildList {
            if (uploaded > 0) add("↑$uploaded")
            if (downloaded > 0) add("↓$downloaded")
            if (deletedLocal > 0 || deletedRemote > 0) add("✕${deletedLocal + deletedRemote}")
            if (conflicts > 0) add("⚠$conflicts Konflikt${if (conflicts > 1) "e" else ""}")
        }
        return parts.joinToString(" · ")
    }
}

class SyncEngine(
    private val api: OpenCloudApi,
    private val pairDao: FolderPairDao,
    private val entryDao: SyncEntryDao,
    private val eventDao: SyncEventDao,
    private val writeGuard: LocalWriteGuard
) {

    suspend fun syncPair(
        pair: FolderPairEntity,
        onProgress: (String) -> Unit = {}
    ): SyncRunSummary = withContext(Dispatchers.IO) {
        val localRoot = File(pair.localPath)
        if (!localRoot.exists() && !localRoot.mkdirs()) {
            val msg = "Lokaler Ordner nicht beschreibbar: ${pair.localPath}"
            logEvent(pair, SyncEventType.ERROR, "", msg)
            pairDao.updateSyncResult(pair.id, pair.lastRootEtag, System.currentTimeMillis(), "Fehler", msg)
            return@withContext SyncRunSummary(errors = 1)
        }

        val ignoreMatcher = IgnoreMatcher(pair.ignorePatterns)
        val pairDavRootUrl = OpenCloudApi.buildDavUrl(pair.spaceDavUrl, pair.remotePath)

        // 1. Load 3-way journal
        val journalRows = entryDao.getAllForPair(pair.id)
        val journalMap = journalRows.associate { row ->
            row.relativePath to JournalItem(
                relativePath = row.relativePath,
                isDirectory = row.isDirectory,
                remoteFileId = row.remoteFileId,
                remoteEtag = row.remoteEtag,
                remoteMtimeMs = row.remoteMtimeMs,
                localMtimeMs = row.localMtimeMs,
                sizeBytes = row.sizeBytes,
                sha1 = row.sha1
            )
        }

        // 2. Tree-ETag fast check (1 single PROPFIND Depth: 0!)
        onProgress("Prüfe Server…")
        val rootProbe = try {
            api.propfind(pairDavRootUrl, "", depth = 0)
        } catch (e: OpenCloudHttpException) {
            if (e.code == 404) {
                val msg = "Remote-Ordner '${pair.remotePath.ifEmpty { pair.spaceName }}' existiert nicht mehr"
                logEvent(pair, SyncEventType.ERROR, pair.remotePath, msg)
                pairDao.updateSyncResult(pair.id, pair.lastRootEtag, System.currentTimeMillis(), "Remote fehlt", msg)
                return@withContext SyncRunSummary(errors = 1)
            }
            throw e
        }

        val remoteRootEtag = rootProbe.root.etag
        val remoteUnchanged = !pair.lastRootEtag.isNullOrBlank() &&
            remoteRootEtag.isNotBlank() &&
            remoteRootEtag == pair.lastRootEtag

        // 3. Scan local filesystem
        onProgress("Scanne lokalen Ordner…")
        val localMap = scanLocalFolder(localRoot, ignoreMatcher)

        // 4. Build remote snapshot (either zero extra requests from journal, or selective Tree-ETag walk!)
        val remoteMap: Map<String, RemoteItem> = if (remoteUnchanged) {
            journalMap.mapValues { (_, j) ->
                RemoteItem(
                    relativePath = j.relativePath,
                    isDirectory = j.isDirectory,
                    etag = j.remoteEtag,
                    fileId = j.remoteFileId,
                    sizeBytes = j.sizeBytes,
                    mtimeMs = j.remoteMtimeMs,
                    sha1 = j.sha1
                )
            }
        } else {
            onProgress("Lese geänderte Remote-Ordner…")
            fetchRemoteTreeSelective(
                pairDavRootUrl = pairDavRootUrl,
                journalMap = journalMap,
                ignoreMatcher = ignoreMatcher
            )
        }

        // 5. Plan 3-way actions
        val actions = SyncPlanner.plan(
            localMap = localMap,
            remoteMap = remoteMap,
            journalMap = journalMap,
            mode = pair.syncMode,
            conflictPolicy = pair.conflictPolicy,
            allowRemoteDelete = pair.allowRemoteDelete
        )

        if (actions.isEmpty()) {
            val now = System.currentTimeMillis()
            pairDao.updateSyncResult(
                pairId = pair.id,
                rootEtag = remoteRootEtag.ifBlank { pair.lastRootEtag },
                syncedAtMs = now,
                summary = "Aktuell",
                error = null
            )
            return@withContext SyncRunSummary(skippedRemoteScan = remoteUnchanged)
        }

        // 6. Execute actions safely
        var uploaded = 0
        var downloaded = 0
        var deletedLocal = 0
        var deletedRemote = 0
        var conflicts = 0
        var errors = 0
        var mutatedRemote = false

        val total = actions.size
        actions.forEachIndexed { idx, action ->
            onProgress("Sync (${idx + 1}/$total): ${action.relativePath.substringAfterLast('/')}")
            try {
                when (action) {
                    is SyncAction.CreateRemoteDir -> {
                        api.mkcol(pairDavRootUrl, action.relativePath)
                        val info = runCatching { api.propfind(pairDavRootUrl, action.relativePath, depth = 0).root }.getOrNull()
                        val localFile = File(localRoot, action.relativePath)
                        entryDao.upsert(
                            SyncEntryEntity(
                                pairId = pair.id,
                                relativePath = action.relativePath,
                                isDirectory = true,
                                remoteFileId = info?.fileId.orEmpty(),
                                remoteEtag = info?.etag.orEmpty(),
                                remoteMtimeMs = info?.lastModifiedEpochMs ?: localFile.lastModified(),
                                localMtimeMs = localFile.lastModified(),
                                sizeBytes = 0L
                            )
                        )
                        mutatedRemote = true
                        logEvent(pair, SyncEventType.MKDIR, action.relativePath, "Remote-Ordner erstellt")
                    }

                    is SyncAction.CreateLocalDir -> {
                        val dir = File(localRoot, action.relativePath)
                        writeGuard.suppress(dir)
                        if (dir.exists() && !dir.isDirectory) {
                            backupAsConflict(pair, localRoot, action.relativePath, dir)
                            conflicts++
                        }
                        dir.mkdirs()
                        entryDao.upsert(
                            SyncEntryEntity(
                                pairId = pair.id,
                                relativePath = action.relativePath,
                                isDirectory = true,
                                remoteFileId = action.remote.fileId,
                                remoteEtag = action.remote.etag,
                                remoteMtimeMs = action.remote.mtimeMs,
                                localMtimeMs = dir.lastModified(),
                                sizeBytes = 0L
                            )
                        )
                        logEvent(pair, SyncEventType.MKDIR, action.relativePath, "Lokaler Ordner erstellt")
                    }

                    is SyncAction.Upload -> {
                        val localFile = File(localRoot, action.relativePath)
                        if (!localFile.exists() || !localFile.isFile) return@forEachIndexed

                        // Check if local content actually differs from journal SHA-1 (avoids redundant upload on mtime-only touch)
                        val existingJournal = journalMap[action.relativePath]
                        val localSha1 = computeSha1(localFile)
                        if (existingJournal != null &&
                            existingJournal.sha1 != null &&
                            existingJournal.sha1 == localSha1 &&
                            existingJournal.sizeBytes == localFile.length() &&
                            !action.createOnly
                        ) {
                            entryDao.upsert(
                                SyncEntryEntity(
                                    pairId = pair.id,
                                    relativePath = action.relativePath,
                                    isDirectory = false,
                                    remoteFileId = existingJournal.remoteFileId,
                                    remoteEtag = existingJournal.remoteEtag,
                                    remoteMtimeMs = existingJournal.remoteMtimeMs,
                                    localMtimeMs = localFile.lastModified(),
                                    sizeBytes = localFile.length(),
                                    sha1 = localSha1
                                )
                            )
                            return@forEachIndexed
                        }

                        val result = api.uploadFile(
                            spaceDavBaseUrl = pairDavRootUrl,
                            relativePath = action.relativePath,
                            sourceFile = localFile,
                            expectedRemoteEtag = action.expectedRemoteEtag,
                            createOnly = action.createOnly
                        )

                        when (result) {
                            is UploadResult.Success -> {
                                val freshInfo = if (result.newEtag.isNullOrBlank()) {
                                    runCatching { api.propfind(pairDavRootUrl, action.relativePath, depth = 0).root }.getOrNull()
                                } else null
                                val finalEtag = result.newEtag?.takeIf { it.isNotBlank() } ?: freshInfo?.etag.orEmpty()
                                entryDao.upsert(
                                    SyncEntryEntity(
                                        pairId = pair.id,
                                        relativePath = action.relativePath,
                                        isDirectory = false,
                                        remoteFileId = freshInfo?.fileId ?: existingJournal?.remoteFileId.orEmpty(),
                                        remoteEtag = finalEtag,
                                        remoteMtimeMs = freshInfo?.lastModifiedEpochMs ?: localFile.lastModified(),
                                        localMtimeMs = localFile.lastModified(),
                                        sizeBytes = localFile.length(),
                                        sha1 = localSha1
                                    )
                                )
                                uploaded++
                                mutatedRemote = true
                                logEvent(pair, SyncEventType.UPLOAD, action.relativePath, "${formatSize(localFile.length())} hochgeladen")
                            }

                            UploadResult.PreconditionFailed -> {
                                // Remote changed concurrently! Never overwrite -> save conflict copy & pull remote
                                handleLiveConflict(pair, pairDavRootUrl, localRoot, action.relativePath, localFile)
                                conflicts++
                                downloaded++
                            }
                        }
                    }

                    is SyncAction.Download -> {
                        downloadAtomically(pair, pairDavRootUrl, localRoot, action.remote)
                        downloaded++
                        logEvent(pair, SyncEventType.DOWNLOAD, action.relativePath, "${formatSize(action.remote.sizeBytes)} heruntergeladen")
                    }

                    is SyncAction.DeleteRemote -> {
                        val delResult = api.deleteRemote(
                            spaceDavBaseUrl = pairDavRootUrl,
                            relativePath = action.relativePath,
                            expectedRemoteEtag = action.expectedRemoteEtag
                        )
                        when (delResult) {
                            DeleteResult.Deleted -> {
                                entryDao.deleteEntry(pair.id, action.relativePath)
                                deletedRemote++
                                mutatedRemote = true
                                logEvent(pair, SyncEventType.DELETE_REMOTE, action.relativePath, "Remote gelöscht")
                            }
                            DeleteResult.PreconditionFailed -> {
                                // Remote was updated after our last sync -> download instead of losing remote update
                                val fresh = api.propfind(pairDavRootUrl, action.relativePath, depth = 0).root
                                downloadAtomically(pair, pairDavRootUrl, localRoot, fresh.toRemoteItem(action.relativePath))
                                downloaded++
                                logEvent(pair, SyncEventType.CONFLICT, action.relativePath, "Remote geändert statt gelöscht – heruntergeladen")
                            }
                        }
                    }

                    is SyncAction.DeleteLocal -> {
                        val target = File(localRoot, action.relativePath)
                        if (target.exists()) {
                            writeGuard.suppress(target)
                            val ok = if (action.isDirectory) {
                                // Only delete directory if empty (non-empty means new local files exist inside)
                                val children = target.listFiles()
                                if (children.isNullOrEmpty()) target.delete() else false
                            } else {
                                target.delete()
                            }
                            if (ok) {
                                deletedLocal++
                                logEvent(pair, SyncEventType.DELETE_LOCAL, action.relativePath, "Lokal gelöscht")
                            }
                        }
                        if (!target.exists()) {
                            entryDao.deleteEntry(pair.id, action.relativePath)
                        }
                    }

                    is SyncAction.ResolveConflict -> {
                        val localFile = File(localRoot, action.relativePath)
                        // First check content equality via SHA-1! Identical content = no real conflict!
                        if (localFile.isFile && !action.remote.isDirectory &&
                            action.local.sizeBytes == action.remote.sizeBytes &&
                            !action.remote.sha1.isNullOrBlank()
                        ) {
                            val localSha1 = computeSha1(localFile)
                            if (localSha1 == action.remote.sha1) {
                                entryDao.upsert(
                                    SyncEntryEntity(
                                        pairId = pair.id,
                                        relativePath = action.relativePath,
                                        isDirectory = false,
                                        remoteFileId = action.remote.fileId,
                                        remoteEtag = action.remote.etag,
                                        remoteMtimeMs = action.remote.mtimeMs,
                                        localMtimeMs = localFile.lastModified(),
                                        sizeBytes = localFile.length(),
                                        sha1 = localSha1
                                    )
                                )
                                return@forEachIndexed
                            }
                        }

                        when (action.policy) {
                            ConflictPolicy.KEEP_BOTH_CONFLICT_COPY -> {
                                if (localFile.exists() && localFile.isFile) {
                                    backupAsConflict(pair, localRoot, action.relativePath, localFile)
                                }
                                if (action.remote.isDirectory) {
                                    writeGuard.suppress(localFile)
                                    localFile.mkdirs()
                                } else {
                                    downloadAtomically(pair, pairDavRootUrl, localRoot, action.remote)
                                    downloaded++
                                }
                                conflicts++
                            }

                            ConflictPolicy.REMOTE_WINS -> {
                                downloadAtomically(pair, pairDavRootUrl, localRoot, action.remote)
                                downloaded++
                                logEvent(pair, SyncEventType.CONFLICT, action.relativePath, "Konflikt: Server-Version übernommen")
                            }

                            ConflictPolicy.LOCAL_WINS -> {
                                val res = api.uploadFile(
                                    spaceDavBaseUrl = pairDavRootUrl,
                                    relativePath = action.relativePath,
                                    sourceFile = localFile,
                                    expectedRemoteEtag = null,
                                    createOnly = false
                                )
                                if (res is UploadResult.Success) {
                                    val localSha1 = computeSha1(localFile)
                                    entryDao.upsert(
                                        SyncEntryEntity(
                                            pairId = pair.id,
                                            relativePath = action.relativePath,
                                            isDirectory = false,
                                            remoteFileId = action.remote.fileId,
                                            remoteEtag = res.newEtag.orEmpty(),
                                            remoteMtimeMs = localFile.lastModified(),
                                            localMtimeMs = localFile.lastModified(),
                                            sizeBytes = localFile.length(),
                                            sha1 = localSha1
                                        )
                                    )
                                    uploaded++
                                    mutatedRemote = true
                                    logEvent(pair, SyncEventType.CONFLICT, action.relativePath, "Konflikt: Lokale Version hochgeladen")
                                }
                            }
                        }
                    }

                    is SyncAction.Adopt -> {
                        val localFile = File(localRoot, action.relativePath)
                        val sha1 = if (!action.local.isDirectory && localFile.isFile) {
                            action.remote.sha1 ?: computeSha1(localFile)
                        } else null
                        entryDao.upsert(
                            SyncEntryEntity(
                                pairId = pair.id,
                                relativePath = action.relativePath,
                                isDirectory = action.local.isDirectory,
                                remoteFileId = action.remote.fileId,
                                remoteEtag = action.remote.etag,
                                remoteMtimeMs = action.remote.mtimeMs,
                                localMtimeMs = action.local.mtimeMs,
                                sizeBytes = action.local.sizeBytes,
                                sha1 = sha1
                            )
                        )
                    }

                    is SyncAction.RemoveJournalOnly -> {
                        entryDao.deleteEntry(pair.id, action.relativePath)
                    }
                }
            } catch (e: Exception) {
                errors++
                logEvent(pair, SyncEventType.ERROR, action.relativePath, e.message ?: e.javaClass.simpleName)
            }
        }

        // 7. Refresh root Tree-ETag if we changed anything remotely (so next sync is a 1-request fast check!)
        val finalRootEtag = if (errors == 0) {
            if (mutatedRemote) {
                runCatching { api.propfind(pairDavRootUrl, "", depth = 0).root.etag }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: remoteRootEtag
            } else {
                remoteRootEtag
            }
        } else {
            // Keep old root ETag on errors so failed items get retried next run!
            pair.lastRootEtag
        }

        val summary = SyncRunSummary(
            uploaded = uploaded,
            downloaded = downloaded,
            deletedLocal = deletedLocal,
            deletedRemote = deletedRemote,
            conflicts = conflicts,
            errors = errors,
            skippedRemoteScan = remoteUnchanged
        )

        eventDao.pruneOld(500)
        pairDao.updateSyncResult(
            pairId = pair.id,
            rootEtag = finalRootEtag,
            syncedAtMs = System.currentTimeMillis(),
            summary = summary.toHumanReadable(),
            error = if (errors > 0) "$errors Fehler beim letzten Sync (siehe Aktivitäten)" else null
        )

        summary
    }

    private suspend fun downloadAtomically(
        pair: FolderPairEntity,
        pairDavRootUrl: String,
        localRoot: File,
        remote: RemoteItem
    ) {
        val targetFile = File(localRoot, remote.relativePath)
        val parentDir = targetFile.parentFile ?: localRoot
        if (!parentDir.exists()) {
            writeGuard.suppress(parentDir)
            parentDir.mkdirs()
        }

        val tempFile = File(parentDir, "${IgnoreMatcher.TEMP_PREFIX}${UUID.randomUUID()}")
        writeGuard.suppress(tempFile)
        writeGuard.suppress(targetFile)

        try {
            val responseEtag = api.downloadFile(pairDavRootUrl, remote.relativePath, tempFile)
            if (remote.mtimeMs > 0L) {
                tempFile.setLastModified(remote.mtimeMs)
            }
            if (targetFile.exists() && !targetFile.delete()) {
                // Fallback overwrite
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            } else if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            if (remote.mtimeMs > 0L) {
                targetFile.setLastModified(remote.mtimeMs)
            }
            writeGuard.suppress(targetFile)

            val sha1 = remote.sha1 ?: computeSha1(targetFile)
            entryDao.upsert(
                SyncEntryEntity(
                    pairId = pair.id,
                    relativePath = remote.relativePath,
                    isDirectory = false,
                    remoteFileId = remote.fileId,
                    remoteEtag = responseEtag?.takeIf { it.isNotBlank() } ?: remote.etag,
                    remoteMtimeMs = remote.mtimeMs,
                    localMtimeMs = targetFile.lastModified(),
                    sizeBytes = targetFile.length(),
                    sha1 = sha1
                )
            )
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }

    private suspend fun handleLiveConflict(
        pair: FolderPairEntity,
        pairDavRootUrl: String,
        localRoot: File,
        relativePath: String,
        localFile: File
    ) {
        backupAsConflict(pair, localRoot, relativePath, localFile)
        val freshRemote = api.propfind(pairDavRootUrl, relativePath, depth = 0).root
        downloadAtomically(pair, pairDavRootUrl, localRoot, freshRemote.toRemoteItem(relativePath))
    }

    private suspend fun backupAsConflict(
        pair: FolderPairEntity,
        localRoot: File,
        relativePath: String,
        localFile: File
    ) {
        val tag = CONFLICT_TIME_FMT.format(Instant.now())
        val conflictName = SyncPlanner.buildConflictFileName(localFile.name, tag)
        val conflictFile = File(localFile.parentFile ?: localRoot, conflictName)
        writeGuard.suppress(conflictFile)
        localFile.copyTo(conflictFile, overwrite = true)
        logEvent(
            pair = pair,
            type = SyncEventType.CONFLICT,
            relativePath = relativePath,
            detail = "Konflikt gesichert als $conflictName"
        )
    }

    /**
     * Tree-ETag selective traversal:
     * Only descends into remote subdirectories whose ETag differs from the journal!
     * For unchanged subdirectories, reuses journal rows directly without extra HTTP calls.
     */
    private suspend fun fetchRemoteTreeSelective(
        pairDavRootUrl: String,
        journalMap: Map<String, JournalItem>,
        ignoreMatcher: IgnoreMatcher
    ): Map<String, RemoteItem> {
        val result = LinkedHashMap<String, RemoteItem>()

        suspend fun walkDir(dirRelativePath: String) {
            val prop = api.propfind(pairDavRootUrl, dirRelativePath, depth = 1)
            for (child in prop.children) {
                val fullRel = if (dirRelativePath.isEmpty()) {
                    child.relativePath
                } else {
                    "$dirRelativePath/${child.relativePath}"
                }.trim('/')

                if (ignoreMatcher.isIgnored(fullRel, child.isDirectory)) continue

                val remoteItem = child.toRemoteItem(fullRel)
                result[fullRel] = remoteItem

                if (child.isDirectory) {
                    val knownDir = journalMap[fullRel]
                    val subtreeUnchanged = knownDir != null &&
                        knownDir.isDirectory &&
                        knownDir.remoteEtag.isNotBlank() &&
                        knownDir.remoteEtag == child.etag

                    if (subtreeUnchanged) {
                        val prefix = "$fullRel/"
                        for ((jPath, jItem) in journalMap) {
                            if (jPath.startsWith(prefix) && !ignoreMatcher.isIgnored(jPath, jItem.isDirectory)) {
                                result[jPath] = RemoteItem(
                                    relativePath = jPath,
                                    isDirectory = jItem.isDirectory,
                                    etag = jItem.remoteEtag,
                                    fileId = jItem.remoteFileId,
                                    sizeBytes = jItem.sizeBytes,
                                    mtimeMs = jItem.remoteMtimeMs,
                                    sha1 = jItem.sha1
                                )
                            }
                        }
                    } else {
                        walkDir(fullRel)
                    }
                }
            }
        }

        walkDir("")
        return result
    }

    private fun scanLocalFolder(
        rootDir: File,
        ignoreMatcher: IgnoreMatcher
    ): Map<String, LocalItem> {
        val map = LinkedHashMap<String, LocalItem>()

        fun walk(dir: File, prefix: String) {
            val children = dir.listFiles() ?: return
            for (child in children) {
                val name = child.name
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                val isDir = child.isDirectory
                if (ignoreMatcher.isIgnored(rel, isDir)) continue

                map[rel] = LocalItem(
                    relativePath = rel,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else child.length(),
                    mtimeMs = child.lastModified()
                )
                if (isDir) {
                    walk(child, rel)
                }
            }
        }

        walk(rootDir, "")
        return map
    }

    private fun RemoteEntry.toRemoteItem(fullRelativePath: String): RemoteItem = RemoteItem(
        relativePath = fullRelativePath,
        isDirectory = isDirectory,
        etag = etag,
        fileId = fileId,
        sizeBytes = contentLength,
        mtimeMs = lastModifiedEpochMs,
        sha1 = sha1Checksum
    )

    private suspend fun logEvent(
        pair: FolderPairEntity,
        type: SyncEventType,
        relativePath: String,
        detail: String
    ) {
        eventDao.insert(
            SyncEventEntity(
                pairId = pair.id,
                pairLabel = pair.label,
                type = type,
                relativePath = relativePath,
                detail = detail
            )
        )
    }

    companion object {
        private val CONFLICT_TIME_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault())

        fun computeSha1(file: File): String {
            val digest = MessageDigest.getInstance("SHA-1")
            val buffer = ByteArray(64 * 1024)
            FileInputStream(file).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun formatSize(bytes: Long): String {
            return when {
                bytes < 1024L -> "$bytes B"
                bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
                else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
            }
        }
    }
}
