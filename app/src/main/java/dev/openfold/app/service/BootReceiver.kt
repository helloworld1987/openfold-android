package dev.openfold.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.openfold.app.OpenFoldApp
import dev.openfold.app.auth.AuthStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val app = context.applicationContext as? OpenFoldApp ?: return
        PeriodicSyncWorker.schedule(context)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (app.container.authManager.authStatus.value is AuthStatus.Authenticated) {
                    val realtimePairs = app.container.database.folderPairDao()
                        .getEnabled()
                        .filter { it.realtimeEnabled }
                    if (realtimePairs.isNotEmpty()) {
                        SyncWatcherService.start(context)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
