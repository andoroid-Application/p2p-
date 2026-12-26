package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.MainTab
import com.example.ui.P2pViewModel
import com.example.ui.components.AppPickerSheet
import com.example.ui.components.SettingsSheet
import com.example.ui.screens.LinkShareScreen
import com.example.ui.screens.ProtocolLogScreen
import com.example.ui.screens.QueuePeersScreen
import com.example.ui.screens.ShareScreen
import com.example.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
    private val viewModel: P2pViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                P2pShareApp(viewModel = viewModel)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun P2pShareApp(viewModel: P2pViewModel) {
    val context = LocalContext.current
    val state by viewModel.serviceState.collectAsStateWithLifecycle()
    val linkState by viewModel.linkState.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val selectedTarget by viewModel.selectedTarget.collectAsStateWithLifecycle()
    val composerText by viewModel.composerText.collectAsStateWithLifecycle()
    val logFilter by viewModel.selectedLogFilter.collectAsStateWithLifecycle()
    val isSettingsOpen by viewModel.isSettingsOpen.collectAsStateWithLifecycle()
    val isAppPickerOpen by viewModel.isAppPickerOpen.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val isLoadingApps by viewModel.isLoadingApps.collectAsStateWithLifecycle()
    val includeSystemApps by viewModel.includeSystemApps.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Service is already running without waiting for user confirmation.
    }

    // For P2P feed single-file / photo sending
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.sendPickedFile(it) }
    }

    val pickPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.sendPickedFile(it) }
    }

    // For browser-accessible URL Link Sharing (zero broad storage permissions)
    val openMultipleFilesForLinkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.createLinksFromFiles(uris)
    }

    val openFolderForLinkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        treeUri?.let { viewModel.createLinkFromFolder(it) }
    }

    val pickMultipleMediaForLinkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.createLinksFromFiles(uris)
    }

    LaunchedEffect(Unit) {
        // Start probing/checking the host immediately without waiting for any dialog confirmation.
        viewModel.startServiceIfNeeded()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.autoCheckHostSilent()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.snackbarEvents.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (selectedTab != MainTab.SHARE) {
        BackHandler { viewModel.selectTab(MainTab.SHARE) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = viewModel::openSettings,
                            modifier = Modifier.testTag("open_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = "接続・共有設定"
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        MainTab.entries.forEach { tab ->
                            val selected = tab == selectedTab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}"),
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        queueCount = state.queueSnapshot.size,
                                        linkCount = linkState.links.size
                                    )
                                },
                                label = { Text(tab.labelJa) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        MainTab.entries.forEach { tab ->
                            val selected = tab == selectedTab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.selectTab(tab) },
                                modifier = Modifier.testTag("rail_tab_${tab.name.lowercase()}"),
                                icon = {
                                    TabIconWithBadge(
                                        tab = tab,
                                        selected = selected,
                                        queueCount = state.queueSnapshot.size,
                                        linkCount = linkState.links.size
                                    )
                                },
                                label = { Text(tab.labelJa) }
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .imePadding(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 840.dp)

                    when (selectedTab) {
                        MainTab.SHARE -> ShareScreen(
                            state = state,
                            selectedTarget = selectedTarget,
                            composerText = composerText,
                            onSelectTarget = viewModel::selectTarget,
                            onComposerTextChange = viewModel::updateComposerText,
                            onSendText = viewModel::sendComposerText,
                            onPickFile = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            onPickPhoto = {
                                pickPhotoLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onCheckNow = viewModel::checkNow,
                            onOpenQueueTab = { viewModel.selectTab(MainTab.QUEUE) },
                            onCopyText = { viewModel.copyTextToClipboard(it) },
                            onShareText = viewModel::shareText,
                            onSaveText = viewModel::saveTextEntryToDownloads,
                            onOpenFile = viewModel::openSavedFile,
                            onCreateLink = viewModel::createLinkFromSharedEntry,
                            modifier = contentModifier
                        )

                        MainTab.LINKS -> LinkShareScreen(
                            linkState = linkState,
                            onToggleServer = viewModel::toggleLinkServer,
                            onRefreshAddresses = viewModel::refreshLinkAddresses,
                            onSelectHost = viewModel::selectLinkHost,
                            onSelectExpiry = viewModel::selectLinkExpiry,
                            onPickFiles = { openMultipleFilesForLinkLauncher.launch(arrayOf("*/*")) },
                            onPickFolder = { openFolderForLinkLauncher.launch(null) },
                            onPickMedia = {
                                pickMultipleMediaForLinkLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                )
                            },
                            onOpenAppPicker = viewModel::openAppPicker,
                            onCopyUrl = { viewModel.copyTextToClipboard(it, "URLをコピーしました") },
                            onShareUrl = viewModel::shareText,
                            onSendUrlToP2p = viewModel::sendUrlToP2pFeed,
                            onOpenUrlInBrowser = viewModel::openUrlInBrowser,
                            onRevokeLink = viewModel::revokeLink,
                            onClearAllLinks = viewModel::clearAllLinks,
                            modifier = contentModifier
                        )

                        MainTab.QUEUE -> QueuePeersScreen(
                            state = state,
                            onToggleService = viewModel::toggleService,
                            onReconnect = viewModel::reconnectService,
                            onPing = viewModel::pingHost,
                            onCheckNow = viewModel::checkNow,
                            onClearQueue = viewModel::clearQueue,
                            modifier = contentModifier
                        )

                        MainTab.LOG -> ProtocolLogScreen(
                            logs = state.logs,
                            selectedFilter = logFilter,
                            onSelectFilter = viewModel::selectLogFilter,
                            onClearLogs = viewModel::clearLogs,
                            modifier = contentModifier
                        )
                    }
                }
            }
        }
    }

    if (isSettingsOpen) {
        SettingsSheet(
            currentConfig = state.config,
            onDismiss = viewModel::closeSettings,
            onSave = viewModel::saveSettings,
            onClearHistory = {
                viewModel.clearHistory()
                viewModel.closeSettings()
            }
        )
    }

    if (isAppPickerOpen) {
        AppPickerSheet(
            apps = installedApps,
            isLoading = isLoadingApps,
            includeSystemApps = includeSystemApps,
            onToggleSystemApps = viewModel::toggleIncludeSystemApps,
            onCreateApkLink = viewModel::createLinkFromApp,
            onSharePlayStoreUrl = { app ->
                viewModel.shareText("${app.label}\n${app.playStoreUrl}")
            },
            onDismiss = viewModel::closeAppPicker
        )
    }
}

@Composable
private fun TabIconWithBadge(
    tab: MainTab,
    selected: Boolean,
    queueCount: Int,
    linkCount: Int
) {
    val icon: ImageVector = when (tab) {
        MainTab.SHARE -> if (selected) Icons.Rounded.Forum else Icons.Outlined.Forum
        MainTab.LINKS -> if (selected) Icons.Rounded.Link else Icons.Outlined.Link
        MainTab.QUEUE -> if (selected) Icons.Rounded.Layers else Icons.Outlined.Layers
        MainTab.LOG -> if (selected) Icons.Rounded.Terminal else Icons.Outlined.Terminal
    }
    val badgeCount = when (tab) {
        MainTab.QUEUE -> queueCount
        MainTab.LINKS -> linkCount
        else -> 0
    }
    if (badgeCount > 0) {
        BadgedBox(badge = { Badge { Text("$badgeCount") } }) {
            Icon(imageVector = icon, contentDescription = tab.labelJa)
        }
    } else {
        Icon(imageVector = icon, contentDescription = tab.labelJa)
    }
}
