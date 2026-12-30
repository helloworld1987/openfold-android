package dev.openfold.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import dev.openfold.app.auth.AuthStatus
import dev.openfold.app.ui.ActivityLogScreen
import dev.openfold.app.ui.AddPairWizardScreen
import dev.openfold.app.ui.DashboardScreen
import dev.openfold.app.ui.LoginScreen
import dev.openfold.app.ui.OpenFoldViewModel
import dev.openfold.app.ui.PairDetailScreen
import dev.openfold.app.ui.PermissionStatus
import dev.openfold.app.ui.theme.OpenFoldTheme

private sealed interface Screen {
    data object Dashboard : Screen
    data object AddPair : Screen
    data class PairDetail(val pairId: Long) : Screen
    data object Logs : Screen
}

class MainActivity : ComponentActivity() {

    private val viewModel: OpenFoldViewModel by viewModels()
    private val permissionState = mutableStateOf(
        PermissionStatus(
            hasAllFilesAccess = false,
            hasNotifications = true,
            isBatteryOptimizationIgnored = true
        )
    )

    private val notificationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissions()
        }

    private val legacyStoragePermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshPermissions()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refreshPermissions()
        handleIncomingOidcIntent(intent)

        setContent {
            OpenFoldTheme {
                val authStatus by viewModel.authStatus.collectAsState()
                val loginState by viewModel.loginState.collectAsState()
                val pairs by viewModel.folderPairs.collectAsState()
                val runtimeStatus by viewModel.pairRuntimeStatus.collectAsState()
                val isAnySyncing by viewModel.isAnySyncing.collectAsState()
                val events by viewModel.recentEvents.collectAsState()
                val remoteBrowser by viewModel.remoteBrowser.collectAsState()
                val localBrowser by viewModel.localBrowser.collectAsState()
                val permissions by permissionState

                var screen by remember { mutableStateOf<Screen>(Screen.Dashboard) }

                LaunchedEffect(loginState.pendingLaunchUri) {
                    val uri = loginState.pendingLaunchUri
                    if (uri != null) {
                        viewModel.consumePendingLaunchUri()
                        launchCustomTab(uri)
                    }
                }

                when (val auth = authStatus) {
                    AuthStatus.LoggedOut -> {
                        LoginScreen(
                            state = loginState,
                            onUpdateFields = { server, client, redirect, scopes ->
                                viewModel.updateLoginFields(server, client, redirect, scopes)
                            },
                            onLoginClick = { viewModel.beginOidcLogin() }
                        )
                    }

                    is AuthStatus.Authenticated -> {
                        when (val current = screen) {
                            Screen.Dashboard -> {
                                DashboardScreen(
                                    auth = auth,
                                    pairs = pairs,
                                    runtimeStatus = runtimeStatus,
                                    isAnySyncing = isAnySyncing,
                                    permissions = permissions,
                                    onRequestAllFiles = { requestAllFilesPermission() },
                                    onRequestNotifications = { requestNotificationPermission() },
                                    onRequestBatteryExemption = { requestBatteryOptimizationExemption() },
                                    onAddPairClick = { screen = Screen.AddPair },
                                    onOpenPairDetail = { screen = Screen.PairDetail(it.id) },
                                    onSyncPair = { viewModel.syncPairNow(it) },
                                    onSyncAll = { viewModel.syncAllNow() },
                                    onToggleRealtime = { pair, enabled -> viewModel.toggleRealtime(pair, enabled) },
                                    onOpenLogs = { screen = Screen.Logs },
                                    onLogout = {
                                        screen = Screen.Dashboard
                                        viewModel.logout()
                                    }
                                )
                            }

                            Screen.AddPair -> {
                                AddPairWizardScreen(
                                    remoteState = remoteBrowser,
                                    localState = localBrowser,
                                    onLoadSpaces = { viewModel.loadSpaces() },
                                    onSelectSpace = { viewModel.selectSpace(it) },
                                    onOpenRemoteSubdir = { viewModel.openRemoteSubdir(it) },
                                    onNavigateRemoteUp = { viewModel.navigateRemoteUp() },
                                    onCreateRemoteFolder = { viewModel.createRemoteFolder(it) },
                                    onBrowseLocal = { viewModel.browseLocalDir(it) },
                                    onNavigateLocalUp = { viewModel.navigateLocalUp() },
                                    onCreateLocalFolder = { viewModel.createLocalFolder(it) },
                                    onCancel = { screen = Screen.Dashboard },
                                    onConfirm = { label, space, remotePath, localPath, mode, conflict, allowDel, realtime, wifi, ignores ->
                                        viewModel.addFolderPair(
                                            label = label,
                                            space = space,
                                            remotePath = remotePath,
                                            localPath = localPath,
                                            syncMode = mode,
                                            conflictPolicy = conflict,
                                            allowRemoteDelete = allowDel,
                                            realtimeEnabled = realtime,
                                            wifiOnly = wifi,
                                            ignorePatterns = ignores
                                        )
                                        screen = Screen.Dashboard
                                    }
                                )
                            }

                            is Screen.PairDetail -> {
                                val pair = pairs.firstOrNull { it.id == current.pairId }
                                if (pair == null) {
                                    screen = Screen.Dashboard
                                } else {
                                    PairDetailScreen(
                                        pair = pair,
                                        onBack = { screen = Screen.Dashboard },
                                        onSave = { viewModel.updateFolderPair(it) },
                                        onSyncNow = { viewModel.syncPairNow(pair.id) },
                                        onResetJournal = { viewModel.resetPairJournalAndResync(pair) },
                                        onDelete = { viewModel.deleteFolderPair(pair) }
                                    )
                                }
                            }

                            Screen.Logs -> {
                                ActivityLogScreen(
                                    events = events,
                                    onBack = { screen = Screen.Dashboard },
                                    onClearLogs = { viewModel.clearLogs() }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        viewModel.ensureWatcherRunningIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingOidcIntent(intent)
    }

    private fun handleIncomingOidcIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme == "openfold" || uri.scheme == "dev.openfold.app") {
            viewModel.handleOidcCallback(uri)
            intent.data = null
        }
    }

    private fun launchCustomTab(uri: Uri) {
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .build()
        runCatching {
            customTabsIntent.launchUrl(this, uri)
        }.onFailure {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        }
    }

    private fun refreshPermissions() {
        val hasAllFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

        val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val pm = getSystemService(PowerManager::class.java)
        val batteryIgnored = pm?.isIgnoringBatteryOptimizations(packageName) ?: true

        permissionState.value = PermissionStatus(
            hasAllFilesAccess = hasAllFiles,
            hasNotifications = hasNotif,
            isBatteryOptimizationIgnored = batteryIgnored
        )
    }

    private fun requestAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            runCatching { startActivity(intent) }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyStoragePermLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            )
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryOptimizationExemption() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        runCatching { startActivity(intent) }
    }
}
