package dev.openfold.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.openfold.app.MainActivity
import dev.openfold.app.OpenFoldApp
import dev.openfold.app.R
import dev.openfold.app.auth.AuthStatus
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.sync.IgnoreMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service that keeps real-time recursive FileObservers alive for enabled pairs,
 * debounces local writes (ideal for Obsidian autosaves), reacts to network recovery,
 * and runs lightweight 1-request Tree-ETag remote checks while active.
 */
class SyncWatcherService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watchers = ConcurrentHashMap<Long, WatchedPair>()
    private val debounceJobs = ConcurrentHashMap<Long, Job>()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var remotePollJob: Job? = null
    private var pairObserverJob: Job? = null

    private data class WatchedPair(
        val signature: String,
        val watcher: RecursiveFolderWatcher
    )

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
        startInForeground("Echtzeit-Sync aktiv")
        registerNetworkRecovery()
        startObservingPairs()
        startLightweightRemotePoll()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as OpenFoldApp
        when (intent?.action) {
            ACTION_SYNC_ALL -> {
                serviceScope.launch {
                    updateNotification("Synchronisiere alle Ordner…")
                    app.container.syncCoordinator.syncAllEnabled(reason = "service-action")
                    refreshIdleNotification()
                }
            }
            ACTION_SYNC_PAIR -> {
                val pairId = intent.getLongExtra(EXTRA_PAIR_ID, -1L)
                if (pairId > 0L) {
                    serviceScope.launch {
                        app.container.syncCoordinator.syncPairById(pairId, reason = "service-action")
                        refreshIdleNotification()
                    }
                }
            }
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        unregisterNetworkRecovery()
        remotePollJob?.cancel()
        pairObserverJob?.cancel()
        debounceJobs.values.forEach { it.cancel() }
        debounceJobs.clear()
        watchers.values.forEach { it.watcher.stop() }
        watchers.clear()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startObservingPairs() {
        val container = (application as OpenFoldApp).container
        pairObserverJob = serviceScope.launch {
            container.database.folderPairDao().observeAll().collectLatest { pairs ->
                val isLoggedIn = container.authManager.authStatus.value is AuthStatus.Authenticated
                val realtimePairs = if (isLoggedIn) {
                    pairs.filter { it.enabled && it.realtimeEnabled }
                } else {
                    emptyList()
                }

                reconcileWatchers(realtimePairs)

                if (realtimePairs.isEmpty()) {
                    stopSelf()
                } else {
                    refreshIdleNotification(realtimePairs.size)
                }
            }
        }
    }

    private fun reconcileWatchers(activePairs: List<FolderPairEntity>) {
        val container = (application as OpenFoldApp).container
        val activeIds = activePairs.map { it.id }.toSet()

        // Stop watchers for removed/disabled pairs
        val toRemove = watchers.keys.filter { it !in activeIds }
        for (id in toRemove) {
            watchers.remove(id)?.watcher?.stop()
            debounceJobs.remove(id)?.cancel()
        }

        // Start or update watchers for active pairs
        for (pair in activePairs) {
            val sig = "${pair.localPath}|${pair.ignorePatterns}"
            val existing = watchers[pair.id]
            if (existing != null && existing.signature == sig) continue

            existing?.watcher?.stop()

            val watcher = RecursiveFolderWatcher(
                rootDir = File(pair.localPath),
                ignoreMatcher = IgnoreMatcher(pair.ignorePatterns),
                writeGuard = container.writeGuard,
                onChangeDetected = { scheduleDebouncedSync(pair.id) }
            )
            watcher.start()
            watchers[pair.id] = WatchedPair(sig, watcher)
        }
    }

    private fun scheduleDebouncedSync(pairId: Long) {
        val container = (application as OpenFoldApp).container
        debounceJobs[pairId]?.cancel()
        debounceJobs[pairId] = serviceScope.launch {
            // Wait 2s for editor / Obsidian write bursts to settle
            delay(LOCAL_DEBOUNCE_MS)
            updateNotification("Änderung erkannt – synchronisiere…")
            container.syncCoordinator.syncPairById(pairId, reason = "realtime-local")
            refreshIdleNotification()
        }
    }

    private fun startLightweightRemotePoll() {
        val container = (application as OpenFoldApp).container
        remotePollJob = serviceScope.launch {
            // Initial short settle delay after startup
            delay(10_000L)
            while (isActive) {
                if (container.authManager.authStatus.value is AuthStatus.Authenticated && watchers.isNotEmpty()) {
                    container.writeGuard.cleanup()
                    val ids = watchers.keys.toList()
                    for (pairId in ids) {
                        container.syncCoordinator.syncPairById(pairId, reason = "remote-poll")
                    }
                    refreshIdleNotification()
                }
                delay(REMOTE_ETAG_POLL_INTERVAL_MS)
            }
        }
    }

    private fun registerNetworkRecovery() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val container = (application as OpenFoldApp).container
        var hadLostNetwork = false

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                hadLostNetwork = true
            }

            override fun onAvailable(network: Network) {
                if (hadLostNetwork) {
                    hadLostNetwork = false
                    serviceScope.launch {
                        delay(2_000L)
                        container.syncCoordinator.syncAllEnabled(reason = "network-recovered")
                        refreshIdleNotification()
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun unregisterNetworkRecovery() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        networkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        networkCallback = null
    }

    private fun startInForeground(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun refreshIdleNotification(countOverride: Int? = null) {
        val count = countOverride ?: watchers.size
        val text = if (count == 1) {
            "1 Ordner in Echtzeit überwacht"
        } else {
            "$count Ordner in Echtzeit überwacht"
        }
        updateNotification(text)
    }

    private fun updateNotification(contentText: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val syncNowIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SyncWatcherService::class.java).setAction(ACTION_SYNC_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sync_tile)
            .setContentTitle("OpenFold")
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(R.drawable.ic_sync_tile, "Jetzt syncen", syncNowIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "openfold_sync_watcher"
        private const val NOTIFICATION_ID = 1001
        private const val LOCAL_DEBOUNCE_MS = 2_000L
        private const val REMOTE_ETAG_POLL_INTERVAL_MS = 90_000L

        const val ACTION_START = "dev.openfold.app.service.START"
        const val ACTION_SYNC_ALL = "dev.openfold.app.service.SYNC_ALL"
        const val ACTION_SYNC_PAIR = "dev.openfold.app.service.SYNC_PAIR"
        const val ACTION_STOP = "dev.openfold.app.service.STOP"
        const val EXTRA_PAIR_ID = "pair_id"

        fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "OpenFold Echtzeit-Sync",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Hält die Echtzeit-Ordnerüberwachung für OpenCloud aktiv"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        fun start(context: Context, action: String = ACTION_START, pairId: Long = -1L) {
            val intent = Intent(context, SyncWatcherService::class.java).apply {
                this.action = action
                if (pairId > 0L) putExtra(EXTRA_PAIR_ID, pairId)
            }
            runCatching {
                context.startForegroundService(intent)
            }
        }
    }
}
