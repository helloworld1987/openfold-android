package dev.openfold.app.ui

import android.app.Application
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.openfold.app.OpenFoldApp
import dev.openfold.app.auth.AuthConfig
import dev.openfold.app.auth.AuthStatus
import dev.openfold.app.auth.OidcAuthManager
import dev.openfold.app.data.ConflictPolicy
import dev.openfold.app.data.FolderPairEntity
import dev.openfold.app.data.SyncEventEntity
import dev.openfold.app.data.SyncMode
import dev.openfold.app.network.RemoteEntry
import dev.openfold.app.network.SpaceDrive
import dev.openfold.app.service.SyncWatcherService
import dev.openfold.app.sync.PairRuntimeStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class LoginUiState(
    val serverUrl: String = "",
    val clientId: String = AuthConfig.DEFAULT_CLIENT_ID,
    val redirectUri: String = AuthConfig.DEFAULT_REDIRECT_URI,
    val scopes: String = AuthConfig.DEFAULT_SCOPES,
    val isBusy: Boolean = false,
    val errorMessage: String? = null,
    val pendingLaunchUri: Uri? = null
)

data class RemoteBrowserState(
    val spaces: List<SpaceDrive> = emptyList(),
    val selectedSpace: SpaceDrive? = null,
    val currentPath: String = "",
    val subdirectories: List<RemoteEntry> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

data class LocalBrowserState(
    val currentDirPath: String = defaultDocumentsPath(),
    val subdirectories: List<File> = emptyList(),
    val errorMessage: String? = null
) {
    companion object {
        fun defaultDocumentsPath(): String {
            val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            return if (docs != null && (docs.exists() || docs.mkdirs())) {
                docs.absolutePath
            } else {
                Environment.getExternalStorageDirectory().absolutePath
            }
        }
    }
}

class OpenFoldViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as OpenFoldApp
    private val container = app.container

    val authStatus: StateFlow<AuthStatus> = container.authManager.authStatus

    val folderPairs: StateFlow<List<FolderPairEntity>> = container.database.folderPairDao()
        .observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pairRuntimeStatus: StateFlow<Map<Long, PairRuntimeStatus>> = container.syncCoordinator.pairStatus
    val isAnySyncing: StateFlow<Boolean> = container.syncCoordinator.isAnySyncing

    val recentEvents: StateFlow<List<SyncEventEntity>> = container.database.syncEventDao()
        .observeRecent(250)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _loginState = MutableStateFlow(buildInitialLoginState())
    val loginState: StateFlow<LoginUiState> = _loginState.asStateFlow()

    private val _remoteBrowser = MutableStateFlow(RemoteBrowserState())
    val remoteBrowser: StateFlow<RemoteBrowserState> = _remoteBrowser.asStateFlow()

    private val _localBrowser = MutableStateFlow(LocalBrowserState())
    val localBrowser: StateFlow<LocalBrowserState> = _localBrowser.asStateFlow()

    init {
        // Ensure foreground watcher service runs if user already has realtime pairs
        viewModelScope.launch {
            if (authStatus.value is AuthStatus.Authenticated) {
                ensureWatcherRunningIfNeeded()
            }
        }
    }

    private fun buildInitialLoginState(): LoginUiState {
        val stored = container.authManager.getStoredConfig()
        return if (stored != null) {
            LoginUiState(
                serverUrl = stored.serverUrl,
                clientId = stored.clientId,
                redirectUri = stored.redirectUri,
                scopes = stored.scopes
            )
        } else {
            LoginUiState()
        }
    }

    fun updateLoginFields(
        serverUrl: String = _loginState.value.serverUrl,
        clientId: String = _loginState.value.clientId,
        redirectUri: String = _loginState.value.redirectUri,
        scopes: String = _loginState.value.scopes
    ) {
        _loginState.update {
            it.copy(
                serverUrl = serverUrl,
                clientId = clientId,
                redirectUri = redirectUri,
                scopes = scopes,
                errorMessage = null
            )
        }
    }

    fun beginOidcLogin() {
        val s = _loginState.value
        if (s.serverUrl.isBlank() || s.clientId.isBlank() || s.redirectUri.isBlank()) {
            _loginState.update { it.copy(errorMessage = "Server-URL, Client-ID und Redirect-URI ausfüllen") }
            return
        }

        viewModelScope.launch {
            _loginState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                val normalized = OidcAuthManager.normalizeServerUrl(s.serverUrl)
                val discovery = container.authManager.discover(normalized)
                val config = AuthConfig(
                    serverUrl = normalized,
                    clientId = s.clientId.trim(),
                    redirectUri = s.redirectUri.trim(),
                    scopes = s.scopes.trim(),
                    discovery = discovery
                )
                val authUri = container.authManager.startAuthorization(config)
                _loginState.update { it.copy(isBusy = false, pendingLaunchUri = authUri) }
            } catch (e: Exception) {
                _loginState.update {
                    it.copy(isBusy = false, errorMessage = e.message ?: "Verbindung fehlgeschlagen")
                }
            }
        }
    }

    fun consumePendingLaunchUri() {
        _loginState.update { it.copy(pendingLaunchUri = null) }
    }

    fun handleOidcCallback(uri: Uri) {
        viewModelScope.launch {
            _loginState.update { it.copy(isBusy = true, errorMessage = null) }
            try {
                container.authManager.handleCallback(uri)
                _loginState.update { it.copy(isBusy = false, errorMessage = null) }
                ensureWatcherRunningIfNeeded()
            } catch (e: Exception) {
                _loginState.update {
                    it.copy(isBusy = false, errorMessage = e.message ?: "Anmeldung fehlgeschlagen")
                }
            }
        }
    }

    fun logout() {
        SyncWatcherService.start(app, SyncWatcherService.ACTION_STOP)
        container.authManager.logout()
    }

    // --- Remote Space & Folder Browser ---

    fun loadSpaces() {
        viewModelScope.launch {
            _remoteBrowser.update {
                it.copy(isLoading = true, errorMessage = null, selectedSpace = null, currentPath = "", subdirectories = emptyList())
            }
            try {
                val spaces = container.openCloudApi.listSpaces()
                _remoteBrowser.update { it.copy(spaces = spaces, isLoading = false) }
            } catch (e: Exception) {
                _remoteBrowser.update {
                    it.copy(isLoading = false, errorMessage = e.message ?: "Spaces konnten nicht geladen werden")
                }
            }
        }
    }

    fun selectSpace(space: SpaceDrive) {
        _remoteBrowser.update { it.copy(selectedSpace = space, currentPath = "") }
        loadRemoteSubdirs(space, "")
    }

    fun openRemoteSubdir(relativePath: String) {
        val space = _remoteBrowser.value.selectedSpace ?: return
        loadRemoteSubdirs(space, relativePath)
    }

    fun navigateRemoteUp() {
        val state = _remoteBrowser.value
        val space = state.selectedSpace ?: return
        if (state.currentPath.isEmpty()) {
            _remoteBrowser.update { it.copy(selectedSpace = null, subdirectories = emptyList(), errorMessage = null) }
        } else {
            val parent = state.currentPath.substringBeforeLast('/', "")
            loadRemoteSubdirs(space, parent)
        }
    }

    fun createRemoteFolder(folderName: String) {
        val state = _remoteBrowser.value
        val space = state.selectedSpace ?: return
        val clean = folderName.trim().trim('/')
        if (clean.isEmpty()) return
        val newRel = if (state.currentPath.isEmpty()) clean else "${state.currentPath}/$clean"

        viewModelScope.launch {
            _remoteBrowser.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                container.openCloudApi.mkcol(space.webDavUrl, newRel)
                loadRemoteSubdirs(space, state.currentPath)
            } catch (e: Exception) {
                _remoteBrowser.update {
                    it.copy(isLoading = false, errorMessage = e.message ?: "Ordner erstellen fehlgeschlagen")
                }
            }
        }
    }

    private fun loadRemoteSubdirs(space: SpaceDrive, path: String) {
        viewModelScope.launch {
            _remoteBrowser.update { it.copy(isLoading = true, errorMessage = null, currentPath = path) }
            try {
                val subdirs = container.openCloudApi.listSubdirectories(space.webDavUrl, path)
                val resolved = subdirs.map { entry ->
                    val fullRel = if (path.isEmpty()) entry.relativePath else "$path/${entry.relativePath}"
                    entry.copy(relativePath = fullRel.trim('/'))
                }
                _remoteBrowser.update { it.copy(subdirectories = resolved, isLoading = false) }
            } catch (e: Exception) {
                _remoteBrowser.update {
                    it.copy(isLoading = false, errorMessage = e.message ?: "Ordner konnte nicht geladen werden")
                }
            }
        }
    }

    // --- Local Folder Browser ---

    fun browseLocalDir(path: String = LocalBrowserState.defaultDocumentsPath()) {
        viewModelScope.launch {
            val (dirs, error) = withContext(Dispatchers.IO) {
                val dir = File(path)
                if (!dir.exists()) dir.mkdirs()
                val list = dir.listFiles()
                    ?.filter { it.isDirectory && !it.name.startsWith(".") }
                    ?.sortedBy { it.name.lowercase() }
                if (list == null) {
                    emptyList<File>() to "Kein Lesezugriff auf $path – bitte 'Alle Dateien verwalten' erteilen"
                } else {
                    list to null
                }
            }
            _localBrowser.value = LocalBrowserState(
                currentDirPath = path,
                subdirectories = dirs,
                errorMessage = error
            )
        }
    }

    fun navigateLocalUp() {
        val current = File(_localBrowser.value.currentDirPath)
        val storageRoot = Environment.getExternalStorageDirectory().absolutePath
        val parent = current.parentFile
        if (parent != null && parent.absolutePath.startsWith(storageRoot)) {
            browseLocalDir(parent.absolutePath)
        }
    }

    fun createLocalFolder(name: String) {
        val clean = name.trim().replace("/", "")
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val target = File(_localBrowser.value.currentDirPath, clean)
            val created = withContext(Dispatchers.IO) { target.exists() || target.mkdirs() }
            if (created) {
                browseLocalDir(target.absolutePath)
            } else {
                _localBrowser.update { it.copy(errorMessage = "Ordner '$clean' konnte nicht erstellt werden") }
            }
        }
    }

    // --- Folder Pair CRUD & Sync triggers ---

    fun addFolderPair(
        label: String,
        space: SpaceDrive,
        remotePath: String,
        localPath: String,
        syncMode: SyncMode,
        conflictPolicy: ConflictPolicy,
        allowRemoteDelete: Boolean,
        realtimeEnabled: Boolean,
        wifiOnly: Boolean,
        ignorePatterns: String,
        syncImmediately: Boolean = true
    ) {
        viewModelScope.launch {
            val pair = FolderPairEntity(
                label = label.trim().ifEmpty { remotePath.substringAfterLast('/').ifEmpty { space.name } },
                spaceId = space.id,
                spaceName = space.name,
                spaceDavUrl = space.webDavUrl,
                remotePath = remotePath.trim('/'),
                localPath = localPath.trimEnd('/'),
                syncMode = syncMode,
                conflictPolicy = conflictPolicy,
                allowRemoteDelete = allowRemoteDelete,
                realtimeEnabled = realtimeEnabled,
                wifiOnly = wifiOnly,
                ignorePatterns = ignorePatterns
            )
            val newId = container.database.folderPairDao().insert(pair)
            if (realtimeEnabled) {
                SyncWatcherService.start(app)
            }
            if (syncImmediately) {
                container.syncCoordinator.syncPairById(newId, reason = "manual")
            }
        }
    }

    fun updateFolderPair(pair: FolderPairEntity) {
        viewModelScope.launch {
            container.database.folderPairDao().update(pair)
            ensureWatcherRunningIfNeeded()
        }
    }

    fun toggleRealtime(pair: FolderPairEntity, enabled: Boolean) {
        viewModelScope.launch {
            container.database.folderPairDao().update(pair.copy(realtimeEnabled = enabled))
            ensureWatcherRunningIfNeeded()
        }
    }

    fun deleteFolderPair(pair: FolderPairEntity) {
        viewModelScope.launch {
            container.database.folderPairDao().delete(pair)
            ensureWatcherRunningIfNeeded()
        }
    }

    fun resetPairJournalAndResync(pair: FolderPairEntity) {
        viewModelScope.launch {
            container.database.syncEntryDao().deleteAllForPair(pair.id)
            container.database.folderPairDao().update(pair.copy(lastRootEtag = null, lastError = null))
            container.syncCoordinator.syncPairById(pair.id, reason = "manual")
        }
    }

    fun syncPairNow(pairId: Long) {
        viewModelScope.launch {
            container.syncCoordinator.syncPairById(pairId, reason = "manual")
        }
    }

    fun syncAllNow() {
        viewModelScope.launch {
            container.syncCoordinator.syncAllEnabled(reason = "manual")
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            container.database.syncEventDao().clearAll()
        }
    }

    fun ensureWatcherRunningIfNeeded() {
        viewModelScope.launch {
            val hasRealtime = container.database.folderPairDao()
                .getEnabled()
                .any { it.realtimeEnabled }
            if (hasRealtime && authStatus.value is AuthStatus.Authenticated) {
                SyncWatcherService.start(app)
            }
        }
    }
}
