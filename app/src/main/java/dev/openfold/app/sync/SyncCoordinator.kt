package dev.openfold.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.openfold.app.auth.AuthStatus
import dev.openfold.app.auth.OidcAuthManager
import dev.openfold.app.data.FolderPairDao
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncEventDao
import dev.openfold.app.data.SyncEventEntity
import dev.openfold.app.data.SyncEventType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

data class PairRuntimeStatus(
    val isSyncing: Boolean = false,
    val progressMessage: String? = null
)

class SyncCoordinator(
    private val context: Context,
    private val authManager: OidcAuthManager,
    private val pairDao: FolderPairDao,
    private val eventDao: SyncEventDao,
    private val engine: SyncEngine
) {
    private val pairMutexes = ConcurrentHashMap<Long, Mutex>()

    private val _pairStatus = MutableStateFlow<Map<Long, PairRuntimeStatus>>(emptyMap())
    val pairStatus: StateFlow<Map<Long, PairRuntimeStatus>> = _pairStatus.asStateFlow()

    private val _isAnySyncing = MutableStateFlow(false)
    val isAnySyncing: StateFlow<Boolean> = _isAnySyncing.asStateFlow()

    suspend fun syncAllEnabled(reason: String = "manual"): Map<Long, SyncRunSummary> {
        if (authManager.authStatus.value !is AuthStatus.Authenticated) return emptyMap()
        val pairs = pairDao.getEnabled()
        val results = LinkedHashMap<Long, SyncRunSummary>()
        for (pair in pairs) {
            results[pair.id] = syncPairById(pair.id, reason = reason)
        }
        return results
    }

    suspend fun syncPairById(pairId: Long, reason: String = "manual"): SyncRunSummary {
        if (authManager.authStatus.value !is AuthStatus.Authenticated) {
            return SyncRunSummary(errors = 1)
        }
        val pair = pairDao.getById(pairId) ?: return SyncRunSummary()
        if (!pair.enabled && reason != "manual") return SyncRunSummary()

        if (!hasNetwork()) {
            return SyncRunSummary()
        }
        if (pair.wifiOnly && !isOnWifi() && reason != "manual") {
            return SyncRunSummary()
        }

        val mutex = pairMutexes.computeIfAbsent(pairId) { Mutex() }
        // If already syncing this pair, coalesce by waiting for lock and re-running with fresh state
        return mutex.withLock {
            val freshPair = pairDao.getById(pairId) ?: return@withLock SyncRunSummary()
            setRunning(pairId, "Starte Sync…")
            try {
                engine.syncPair(freshPair) { progress ->
                    setRunning(pairId, progress)
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                eventDao.insert(
                    SyncEventEntity(
                        pairId = freshPair.id,
                        pairLabel = freshPair.label,
                        type = SyncEventType.ERROR,
                        relativePath = "",
                        detail = msg
                    )
                )
                pairDao.updateSyncResult(
                    pairId = freshPair.id,
                    rootEtag = freshPair.lastRootEtag,
                    syncedAtMs = System.currentTimeMillis(),
                    summary = "Fehler",
                    error = msg
                )
                SyncRunSummary(errors = 1)
            } finally {
                clearRunning(pairId)
            }
        }
    }

    private fun setRunning(pairId: Long, message: String) {
        _pairStatus.update { map ->
            map + (pairId to PairRuntimeStatus(isSyncing = true, progressMessage = message))
        }
        _isAnySyncing.value = _pairStatus.value.values.any { it.isSyncing }
    }

    private fun clearRunning(pairId: Long) {
        _pairStatus.update { map ->
            map - pairId
        }
        _isAnySyncing.value = _pairStatus.value.values.any { it.isSyncing }
    }

    private fun hasNetwork(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isOnWifi(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
