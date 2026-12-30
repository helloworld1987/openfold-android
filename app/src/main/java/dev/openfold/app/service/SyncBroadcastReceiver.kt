package dev.openfold.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.openfold.app.OpenFoldApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Allows automation apps (Tasker, MacroDroid, ADB) to trigger an immediate sync:
 *   Action: dev.openfold.app.ACTION_SYNC_NOW
 *   Optional Long Extra: pair_id
 */
class SyncBroadcastReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SYNC_NOW) return
        val app = context.applicationContext as? OpenFoldApp ?: return
        val pairId = intent.getLongExtra(SyncWatcherService.EXTRA_PAIR_ID, -1L)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (pairId > 0L) {
                    app.container.syncCoordinator.syncPairById(pairId, reason = "intent")
                } else {
                    app.container.syncCoordinator.syncAllEnabled(reason = "intent")
                }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_SYNC_NOW = "dev.openfold.app.ACTION_SYNC_NOW"
    }
}
