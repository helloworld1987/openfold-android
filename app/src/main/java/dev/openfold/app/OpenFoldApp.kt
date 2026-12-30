package dev.openfold.app

import android.app.Application
import dev.openfold.app.auth.OidcAuthManager
import dev.openfold.app.auth.SecureTokenStore
import dev.openfold.app.data.OpenFoldDatabase
import dev.openfold.app.network.OpenCloudApi
import dev.openfold.app.service.PeriodicSyncWorker
import dev.openfold.app.service.SyncWatcherService
import dev.openfold.app.sync.LocalWriteGuard
import dev.openfold.app.sync.SyncCoordinator
import dev.openfold.app.sync.SyncEngine
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(app: Application) {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val tokenStore = SecureTokenStore(app)
    val authManager = OidcAuthManager(tokenStore, httpClient)
    val openCloudApi = OpenCloudApi(authManager, httpClient)
    val database = OpenFoldDatabase.create(app)
    val writeGuard = LocalWriteGuard()

    val syncEngine = SyncEngine(
        api = openCloudApi,
        pairDao = database.folderPairDao(),
        entryDao = database.syncEntryDao(),
        eventDao = database.syncEventDao(),
        writeGuard = writeGuard
    )

    val syncCoordinator = SyncCoordinator(
        context = app,
        authManager = authManager,
        pairDao = database.folderPairDao(),
        eventDao = database.syncEventDao(),
        engine = syncEngine
    )
}

class OpenFoldApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        SyncWatcherService.ensureNotificationChannel(this)
        PeriodicSyncWorker.schedule(this)
    }
}
