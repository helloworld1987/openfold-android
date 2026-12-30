package dev.openfold.app.service

import android.os.FileObserver
import dev.openfold.app.sync.IgnoreMatcher
import dev.openfold.app.sync.LocalWriteGuard
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Recursive directory watcher built on Android FileObserver (API 29+).
 * Automatically attaches watchers to newly created subdirectories, ignores suppressed self-writes
 * and ignored globs, and notifies [onChangeDetected] on relevant filesystem events.
 */
class RecursiveFolderWatcher(
    private val rootDir: File,
    private val ignoreMatcher: IgnoreMatcher,
    private val writeGuard: LocalWriteGuard,
    private val onChangeDetected: (relativePath: String) -> Unit
) {
    private val observers = ConcurrentHashMap<String, SingleDirObserver>()

    @Volatile
    private var started = false

    fun start() {
        if (started) return
        started = true
        if (!rootDir.exists() || !rootDir.isDirectory) return
        attachRecursive(rootDir)
    }

    fun stop() {
        started = false
        for ((_, observer) in observers) {
            runCatching { observer.stopWatching() }
        }
        observers.clear()
    }

    private fun attachRecursive(dir: File) {
        if (!started || observers.size >= MAX_WATCHED_DIRS) return
        val rel = toRelativePath(dir)
        if (rel.isNotEmpty() && ignoreMatcher.isIgnored(rel, isDirectory = true)) return

        val key = dir.absolutePath
        if (observers.containsKey(key)) return

        val observer = SingleDirObserver(dir)
        observers[key] = observer
        runCatching { observer.startWatching() }

        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                attachRecursive(child)
            }
        }
    }

    private fun detachSubtree(dirPath: String) {
        val prefix = "$dirPath/"
        val keysToRemove = observers.keys.filter { it == dirPath || it.startsWith(prefix) }
        for (k in keysToRemove) {
            observers.remove(k)?.let { runCatching { it.stopWatching() } }
        }
    }

    private fun toRelativePath(file: File): String {
        val rootPath = rootDir.absolutePath.trimEnd('/')
        val fullPath = file.absolutePath.trimEnd('/')
        return if (fullPath == rootPath) {
            ""
        } else {
            fullPath.removePrefix("$rootPath/").trim('/')
        }
    }

    private inner class SingleDirObserver(private val dir: File) : FileObserver(dir, WATCH_MASK) {
        override fun onEvent(event: Int, path: String?) {
            if (!started) return
            val masked = event and ALL_EVENTS
            if (masked == 0 || path.isNullOrBlank()) return

            val target = File(dir, path)
            val isDirEvent = (event and ISDIR) != 0 || target.isDirectory
            val rel = toRelativePath(target)
            if (rel.isEmpty()) return

            if (ignoreMatcher.isIgnored(rel, isDirectory = isDirEvent)) return
            if (writeGuard.isSuppressed(target.absolutePath)) return

            // Maintain dynamic subtree watchers when subdirectories appear or vanish
            if (isDirEvent) {
                if ((masked and (CREATE or MOVED_TO)) != 0 && target.exists()) {
                    attachRecursive(target)
                } else if ((masked and (DELETE or MOVED_FROM)) != 0) {
                    detachSubtree(target.absolutePath)
                }
            }

            onChangeDetected(rel)
        }
    }

    companion object {
        private const val MAX_WATCHED_DIRS = 512
        private const val ISDIR = 0x40000000
        private const val WATCH_MASK =
            FileObserver.CLOSE_WRITE or
                FileObserver.CREATE or
                FileObserver.DELETE or
                FileObserver.MOVED_FROM or
                FileObserver.MOVED_TO
    }
}
